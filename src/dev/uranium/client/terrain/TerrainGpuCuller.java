package dev.uranium.client.terrain;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.Uranium;
import dev.uranium.client.vulkan.ComputePipeline;
import dev.uranium.client.vulkan.ComputeTimer;
import dev.uranium.client.vulkan.HiZPyramid;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.DrawIndirect;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.GpuMultiDrawIndexedIndirect;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer;

public final class TerrainGpuCuller implements AutoCloseable {
   private static final int RING_SLOTS = 4;
   private static final int MAX_GROUPS = 32;
   private static final int FRAME_BYTES = 192;
   private static final int DRAW_CMD_BYTES = 20;
   private static final int GROUP_META_INTS = 8;
   private static final int GROUP_META_BYTES = 32;
   private static final int COUNTS_BYTES = 1024;
   private static final String COMMON_GLSL = "struct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tivec4 camBlockAndFlags;   // xyz = cameraBlockPos, w = flags (bit0=usePrev, bit1=hiding)\n\tvec4 camOffsetAndMoveX;   // xyz = cameraOffset, w = camMove.x\n\tvec4 camMoveYZAndHiZ;     // x = camMove.y, y = camMove.z, z = uintBitsToFloat(currW | (currH << 16)), w = uintBitsToFloat(prevW | (prevH << 16))\n\tivec4 mipsAndPad;         // x = currMips, y = prevMips, z = 0, w = 0\n};\n\nlayout(std430, binding = 1) readonly buffer SectionRaw {\n\tint sectionRaw[];\n};\n\nlayout(std430, binding = 2) readonly buffer SrcCommands {\n\tDrawCmd srcCommands[];\n};\n\nlayout(std430, binding = 3) buffer OutCommands {\n\tDrawCmd outCommands[];\n};\n\nlayout(std430, binding = 4) buffer RetestCommands {\n\tDrawCmd retestCommands[];\n};\n\nlayout(std430, binding = 5) buffer GroupCounts {\n\tuint groupCounts[];\n};\n\nlayout(push_constant) uniform Push {\n\tuint srcFirstCmd;\n\tuint drawCount;\n\tuint dstBaseCmd;\n\tuint sectionBaseInt;\n\tuint groupIndex;\n};\n\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n";
   private static final String PHASE1_GLSL = "#version 460\nlayout(local_size_x = 64) in;\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tivec4 camBlockAndFlags;   // xyz = cameraBlockPos, w = flags (bit0=usePrev, bit1=hiding)\n\tvec4 camOffsetAndMoveX;   // xyz = cameraOffset, w = camMove.x\n\tvec4 camMoveYZAndHiZ;     // x = camMove.y, y = camMove.z, z = uintBitsToFloat(currW | (currH << 16)), w = uintBitsToFloat(prevW | (prevH << 16))\n\tivec4 mipsAndPad;         // x = currMips, y = prevMips, z = 0, w = 0\n};\n\nlayout(std430, binding = 1) readonly buffer SectionRaw {\n\tint sectionRaw[];\n};\n\nlayout(std430, binding = 2) readonly buffer SrcCommands {\n\tDrawCmd srcCommands[];\n};\n\nlayout(std430, binding = 3) buffer OutCommands {\n\tDrawCmd outCommands[];\n};\n\nlayout(std430, binding = 4) buffer RetestCommands {\n\tDrawCmd retestCommands[];\n};\n\nlayout(std430, binding = 5) buffer GroupCounts {\n\tuint groupCounts[];\n};\n\nlayout(push_constant) uniform Push {\n\tuint srcFirstCmd;\n\tuint drawCount;\n\tuint dstBaseCmd;\n\tuint sectionBaseInt;\n\tuint groupIndex;\n};\n\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\nlayout(set = 0, binding = 6) uniform sampler2D prevHiZ;\n\nvoid main() {\n\tuint tid = gl_GlobalInvocationID.x;\n\tif (tid >= drawCount) {\n\t\treturn;\n\t}\n\n\tDrawCmd cmd = srcCommands[srcFirstCmd + tid];\n\tuint metaBase = groupIndex * 8u;\n\tint flags = camBlockAndFlags.w;\n\tif ((flags & 3) == 3) {\n\t\tuint sBase = sectionBaseInt + cmd.firstInstance * 6u;\n\t\tivec3 origin = ivec3(sectionRaw[sBase], sectionRaw[sBase + 1u], sectionRaw[sBase + 2u]);\n\t\tvec3 basePos = vec3(origin - camBlockAndFlags.xyz) + camOffsetAndMoveX.xyz;\n\t\t// Match terrain.vsh unpackPosition range [-0.47, 16.53] with conservative margin.\n\t\tvec3 bMin = basePos - vec3(0.5);\n\t\tvec3 bMax = basePos + vec3(16.5);\n\t\tbool nearCam = all(lessThanEqual(bMin, vec3(1.5))) && all(greaterThanEqual(bMax, vec3(-1.5)));\n\t\tif (!nearCam) {\n\t\t\tuint packedPrev = floatBitsToUint(camMoveYZAndHiZ.w);\n\t\t\tint prevW = int(packedPrev & 0xFFFFu);\n\t\t\tint prevH = int(packedPrev >> 16u);\n\t\t\tvec3 camMove = vec3(camOffsetAndMoveX.w, camMoveYZAndHiZ.x, camMoveYZAndHiZ.y);\n\t\t\tif (isOccludedByHiZ(bMin, bMax, prevViewProj, camMove, prevHiZ, prevW, prevH, mipsAndPad.y, true)) {\n\t\t\t\tuint rSlot = atomicAdd(groupCounts[metaBase + 1u], 1u);\n\t\t\t\tif (rSlot < drawCount) {\n\t\t\t\t\tretestCommands[dstBaseCmd + rSlot] = cmd;\n\t\t\t\t\treturn;\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n\n\tuint slot = atomicAdd(groupCounts[metaBase], 1u);\n\tif (slot < drawCount) {\n\t\toutCommands[dstBaseCmd + slot] = cmd;\n\t}\n}\n";
   private static final String PREPARE_GLSL = "#version 460\nlayout(local_size_x = 32) in;\nlayout(std430, binding = 0) buffer GroupCounts {\n\tuint groupCounts[];\n};\nlayout(push_constant) uniform Push {\n\tuint groupCount;\n};\n\nvoid main() {\n\tuint g = gl_GlobalInvocationID.x;\n\tif (g >= groupCount) {\n\t\treturn;\n\t}\n\tuint metaBase = g * 8u;\n\tuint r = groupCounts[metaBase + 1u];\n\tgroupCounts[metaBase + 3u] = (r + 63u) >> 6u;\n\tgroupCounts[metaBase + 4u] = 1u;\n\tgroupCounts[metaBase + 5u] = 1u;\n}\n";
   private static final String PHASE2_GLSL = "#version 460\nlayout(local_size_x = 64) in;\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tivec4 camBlockAndFlags;   // xyz = cameraBlockPos, w = flags (bit0=usePrev, bit1=hiding)\n\tvec4 camOffsetAndMoveX;   // xyz = cameraOffset, w = camMove.x\n\tvec4 camMoveYZAndHiZ;     // x = camMove.y, y = camMove.z, z = uintBitsToFloat(currW | (currH << 16)), w = uintBitsToFloat(prevW | (prevH << 16))\n\tivec4 mipsAndPad;         // x = currMips, y = prevMips, z = 0, w = 0\n};\n\nlayout(std430, binding = 1) readonly buffer SectionRaw {\n\tint sectionRaw[];\n};\n\nlayout(std430, binding = 2) readonly buffer SrcCommands {\n\tDrawCmd srcCommands[];\n};\n\nlayout(std430, binding = 3) buffer OutCommands {\n\tDrawCmd outCommands[];\n};\n\nlayout(std430, binding = 4) buffer RetestCommands {\n\tDrawCmd retestCommands[];\n};\n\nlayout(std430, binding = 5) buffer GroupCounts {\n\tuint groupCounts[];\n};\n\nlayout(push_constant) uniform Push {\n\tuint srcFirstCmd;\n\tuint drawCount;\n\tuint dstBaseCmd;\n\tuint sectionBaseInt;\n\tuint groupIndex;\n};\n\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\nlayout(set = 0, binding = 6) uniform sampler2D currentHiZ;\n\nvoid main() {\n\tuint metaBase = groupIndex * 8u;\n\tuint total = min(groupCounts[metaBase + 1u], drawCount);\n\tuint tid = gl_GlobalInvocationID.x;\n\tif (tid >= total) {\n\t\treturn;\n\t}\n\n\tDrawCmd cmd = retestCommands[dstBaseCmd + tid];\n\tuint sBase = sectionBaseInt + cmd.firstInstance * 6u;\n\tivec3 origin = ivec3(sectionRaw[sBase], sectionRaw[sBase + 1u], sectionRaw[sBase + 2u]);\n\tvec3 basePos = vec3(origin - camBlockAndFlags.xyz) + camOffsetAndMoveX.xyz;\n\tvec3 bMin = basePos - vec3(0.5);\n\tvec3 bMax = basePos + vec3(16.5);\n\n\tuint packedCurr = floatBitsToUint(camMoveYZAndHiZ.z);\n\tint currW = int(packedCurr & 0xFFFFu);\n\tint currH = int(packedCurr >> 16u);\n\tif (isOccludedByHiZ(bMin, bMax, viewProj, vec3(0.0), currentHiZ, currW, currH, mipsAndPad.x, false)) {\n\t\treturn;\n\t}\n\n\tuint slot = atomicAdd(groupCounts[metaBase + 2u], 1u);\n\tif (slot < drawCount) {\n\t\toutCommands[dstBaseCmd + slot] = cmd;\n\t}\n}\n";
   private static final boolean OPT_IN = Boolean.getBoolean("uranium.vulkan.terrain_cull");
   private static @Nullable TerrainGpuCuller instance;
   private static boolean failed;
   private final VulkanDevice device;
   private final HiZPyramid.Pipelines hizPipelines;
   private final ComputePipeline phase1Pipeline;
   private final ComputePipeline preparePipeline;
   private final ComputePipeline phase2Pipeline;
   private final ComputeTimer timer;
   private final StorageBuffer frameBuffer;
   private final StorageBuffer countsBuffer;
   private final StorageBuffer statsBuffer;
   private @Nullable StorageBuffer phase1Commands;
   private @Nullable StorageBuffer phase2Commands;
   private @Nullable StorageBuffer retestCommands;
   private int commandCapacity;
   private @Nullable HiZPyramid hiZA;
   private @Nullable HiZPyramid hiZB;
   private boolean aIsPrev;
   private final Matrix4f currViewProj = new Matrix4f();
   private final Matrix4f prevViewProj = new Matrix4f();
   private Vec3 currCamPos = Vec3.ZERO;
   private Vec3 prevCamPos = Vec3.ZERO;
   private boolean hasPrevFrame;
   private boolean phase1UsedPrev;
   private long frameIndex = -1L;
   private @Nullable DrawIndirect preparedTarget;
   private TerrainGpuCuller.PreparedGroup[] preparedGroups = new TerrainGpuCuller.PreparedGroup[32];
   private int preparedGroupCount;
   private long preparedSectionBuffer;
   private int preparedSectionBaseInt;
   private boolean closed;
   private final int[] lastStats = new int[256];
   private int lastGroupCount;
   private boolean hasStats;

   private TerrainGpuCuller(VulkanDevice device) {
      this.device = device;
      this.hizPipelines = new HiZPyramid.Pipelines(device);
      ComputePipeline.Binding[] cullBindings = new ComputePipeline.Binding[]{
         new ComputePipeline.Binding(0, 7),
         new ComputePipeline.Binding(1, 7),
         new ComputePipeline.Binding(2, 7),
         new ComputePipeline.Binding(3, 7),
         new ComputePipeline.Binding(4, 7),
         new ComputePipeline.Binding(5, 7),
         new ComputePipeline.Binding(6, 1)
      };
      this.phase1Pipeline = new ComputePipeline(
         device,
         "uranium_terrain_cull_p1.comp",
         "#version 460\nlayout(local_size_x = 64) in;\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tivec4 camBlockAndFlags;   // xyz = cameraBlockPos, w = flags (bit0=usePrev, bit1=hiding)\n\tvec4 camOffsetAndMoveX;   // xyz = cameraOffset, w = camMove.x\n\tvec4 camMoveYZAndHiZ;     // x = camMove.y, y = camMove.z, z = uintBitsToFloat(currW | (currH << 16)), w = uintBitsToFloat(prevW | (prevH << 16))\n\tivec4 mipsAndPad;         // x = currMips, y = prevMips, z = 0, w = 0\n};\n\nlayout(std430, binding = 1) readonly buffer SectionRaw {\n\tint sectionRaw[];\n};\n\nlayout(std430, binding = 2) readonly buffer SrcCommands {\n\tDrawCmd srcCommands[];\n};\n\nlayout(std430, binding = 3) buffer OutCommands {\n\tDrawCmd outCommands[];\n};\n\nlayout(std430, binding = 4) buffer RetestCommands {\n\tDrawCmd retestCommands[];\n};\n\nlayout(std430, binding = 5) buffer GroupCounts {\n\tuint groupCounts[];\n};\n\nlayout(push_constant) uniform Push {\n\tuint srcFirstCmd;\n\tuint drawCount;\n\tuint dstBaseCmd;\n\tuint sectionBaseInt;\n\tuint groupIndex;\n};\n\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\nlayout(set = 0, binding = 6) uniform sampler2D prevHiZ;\n\nvoid main() {\n\tuint tid = gl_GlobalInvocationID.x;\n\tif (tid >= drawCount) {\n\t\treturn;\n\t}\n\n\tDrawCmd cmd = srcCommands[srcFirstCmd + tid];\n\tuint metaBase = groupIndex * 8u;\n\tint flags = camBlockAndFlags.w;\n\tif ((flags & 3) == 3) {\n\t\tuint sBase = sectionBaseInt + cmd.firstInstance * 6u;\n\t\tivec3 origin = ivec3(sectionRaw[sBase], sectionRaw[sBase + 1u], sectionRaw[sBase + 2u]);\n\t\tvec3 basePos = vec3(origin - camBlockAndFlags.xyz) + camOffsetAndMoveX.xyz;\n\t\t// Match terrain.vsh unpackPosition range [-0.47, 16.53] with conservative margin.\n\t\tvec3 bMin = basePos - vec3(0.5);\n\t\tvec3 bMax = basePos + vec3(16.5);\n\t\tbool nearCam = all(lessThanEqual(bMin, vec3(1.5))) && all(greaterThanEqual(bMax, vec3(-1.5)));\n\t\tif (!nearCam) {\n\t\t\tuint packedPrev = floatBitsToUint(camMoveYZAndHiZ.w);\n\t\t\tint prevW = int(packedPrev & 0xFFFFu);\n\t\t\tint prevH = int(packedPrev >> 16u);\n\t\t\tvec3 camMove = vec3(camOffsetAndMoveX.w, camMoveYZAndHiZ.x, camMoveYZAndHiZ.y);\n\t\t\tif (isOccludedByHiZ(bMin, bMax, prevViewProj, camMove, prevHiZ, prevW, prevH, mipsAndPad.y, true)) {\n\t\t\t\tuint rSlot = atomicAdd(groupCounts[metaBase + 1u], 1u);\n\t\t\t\tif (rSlot < drawCount) {\n\t\t\t\t\tretestCommands[dstBaseCmd + rSlot] = cmd;\n\t\t\t\t\treturn;\n\t\t\t\t}\n\t\t\t}\n\t\t}\n\t}\n\n\tuint slot = atomicAdd(groupCounts[metaBase], 1u);\n\tif (slot < drawCount) {\n\t\toutCommands[dstBaseCmd + slot] = cmd;\n\t}\n}\n",
         cullBindings,
         20,
         32
      );
      this.preparePipeline = new ComputePipeline(
         device,
         "uranium_terrain_prepare.comp",
         "#version 460\nlayout(local_size_x = 32) in;\nlayout(std430, binding = 0) buffer GroupCounts {\n\tuint groupCounts[];\n};\nlayout(push_constant) uniform Push {\n\tuint groupCount;\n};\n\nvoid main() {\n\tuint g = gl_GlobalInvocationID.x;\n\tif (g >= groupCount) {\n\t\treturn;\n\t}\n\tuint metaBase = g * 8u;\n\tuint r = groupCounts[metaBase + 1u];\n\tgroupCounts[metaBase + 3u] = (r + 63u) >> 6u;\n\tgroupCounts[metaBase + 4u] = 1u;\n\tgroupCounts[metaBase + 5u] = 1u;\n}\n",
         new ComputePipeline.Binding[]{new ComputePipeline.Binding(0, 7)},
         4,
         2
      );
      this.phase2Pipeline = new ComputePipeline(
         device,
         "uranium_terrain_cull_p2.comp",
         "#version 460\nlayout(local_size_x = 64) in;\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tivec4 camBlockAndFlags;   // xyz = cameraBlockPos, w = flags (bit0=usePrev, bit1=hiding)\n\tvec4 camOffsetAndMoveX;   // xyz = cameraOffset, w = camMove.x\n\tvec4 camMoveYZAndHiZ;     // x = camMove.y, y = camMove.z, z = uintBitsToFloat(currW | (currH << 16)), w = uintBitsToFloat(prevW | (prevH << 16))\n\tivec4 mipsAndPad;         // x = currMips, y = prevMips, z = 0, w = 0\n};\n\nlayout(std430, binding = 1) readonly buffer SectionRaw {\n\tint sectionRaw[];\n};\n\nlayout(std430, binding = 2) readonly buffer SrcCommands {\n\tDrawCmd srcCommands[];\n};\n\nlayout(std430, binding = 3) buffer OutCommands {\n\tDrawCmd outCommands[];\n};\n\nlayout(std430, binding = 4) buffer RetestCommands {\n\tDrawCmd retestCommands[];\n};\n\nlayout(std430, binding = 5) buffer GroupCounts {\n\tuint groupCounts[];\n};\n\nlayout(push_constant) uniform Push {\n\tuint srcFirstCmd;\n\tuint drawCount;\n\tuint dstBaseCmd;\n\tuint sectionBaseInt;\n\tuint groupIndex;\n};\n\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\nlayout(set = 0, binding = 6) uniform sampler2D currentHiZ;\n\nvoid main() {\n\tuint metaBase = groupIndex * 8u;\n\tuint total = min(groupCounts[metaBase + 1u], drawCount);\n\tuint tid = gl_GlobalInvocationID.x;\n\tif (tid >= total) {\n\t\treturn;\n\t}\n\n\tDrawCmd cmd = retestCommands[dstBaseCmd + tid];\n\tuint sBase = sectionBaseInt + cmd.firstInstance * 6u;\n\tivec3 origin = ivec3(sectionRaw[sBase], sectionRaw[sBase + 1u], sectionRaw[sBase + 2u]);\n\tvec3 basePos = vec3(origin - camBlockAndFlags.xyz) + camOffsetAndMoveX.xyz;\n\tvec3 bMin = basePos - vec3(0.5);\n\tvec3 bMax = basePos + vec3(16.5);\n\n\tuint packedCurr = floatBitsToUint(camMoveYZAndHiZ.z);\n\tint currW = int(packedCurr & 0xFFFFu);\n\tint currH = int(packedCurr >> 16u);\n\tif (isOccludedByHiZ(bMin, bMax, viewProj, vec3(0.0), currentHiZ, currW, currH, mipsAndPad.x, false)) {\n\t\treturn;\n\t}\n\n\tuint slot = atomicAdd(groupCounts[metaBase + 2u], 1u);\n\tif (slot < drawCount) {\n\t\toutCommands[dstBaseCmd + slot] = cmd;\n\t}\n}\n",
         cullBindings,
         20,
         32
      );
      this.timer = new ComputeTimer(device, 3);
      this.frameBuffer = StorageBuffer.hostVisible(device, 768L, "Uranium Terrain Cull FrameData");
      this.countsBuffer = StorageBuffer.deviceLocal(device, 1024L, "Uranium Terrain Cull Counts");
      this.statsBuffer = StorageBuffer.hostReadback(device, 4096L, "Uranium Terrain Cull Stats");
      Uranium.LOGGER.info("Vulkan GPU Hi-Z occlusion culling enabled for normal chunks");
   }

   private static @Nullable TerrainGpuCuller get() {
      if (!OPT_IN || failed || !VulkanAccess.supportsIndirectCount()) {
         return null;
      }

      if (instance == null) {
         VulkanDevice dev = VulkanAccess.device();
         if (dev == null) {
            return null;
         }

         try {
            instance = new TerrainGpuCuller(dev);
         } catch (RuntimeException e) {
            failed = true;
            Uranium.LOGGER.warn("Could not initialize Vulkan GPU culling for normal chunks, falling back to vanilla", e);
            return null;
         }
      }

      return instance;
   }

   public static void prepare(@Nullable ChunkSectionsToRender chunks, CameraRenderState camera, @Nullable ClientLevel level) {
      TerrainGpuCuller culler = get();
      if (culler != null) {
         culler.prepareFrame(chunks, camera, level);
      }
   }

   public static void forget() {
      if (instance != null) {
         instance.close();
         instance = null;
      }
   }

   public static boolean renderOpaque(
      DrawIndirect chunks,
      RenderPass pass,
      GpuSampler sampler,
      GpuTextureView atlas,
      GpuTextureView lightmap,
      @Nullable ImprovedFogTextures improvedFogTextures,
      boolean hasWaterMask
   ) {
      TerrainGpuCuller culler = instance;
      return culler != null && culler.preparedTarget == chunks
         ? culler.executeOpaque(chunks, pass, sampler, atlas, lightmap, improvedFogTextures, hasWaterMask)
         : false;
   }

   public static String report() {
      TerrainGpuCuller culler = instance;
      if (culler != null && culler.hasStats) {
         int p1 = 0;
         int retested = 0;
         int p2 = 0;

         for (int g = 0; g < culler.lastGroupCount; g++) {
            int base = g * 8;
            p1 += culler.lastStats[base];
            retested += culler.lastStats[base + 1];
            p2 += culler.lastStats[base + 2];
         }

         return String.format(
            Locale.ROOT,
            "Terrain GPU Hi-Z: %d P1 + %d P2 draws (%d hiz-culled), %.0f+%.0f+%.0f us compute",
            p1,
            p2,
            retested,
            culler.timer.micros(0),
            culler.timer.micros(1),
            culler.timer.micros(2)
         );
      } else {
         return "terrain GPU Hi-Z inactive";
      }
   }

   private void prepareFrame(@Nullable ChunkSectionsToRender chunks, CameraRenderState camera, @Nullable ClientLevel level) {
      this.preparedTarget = null;
      this.preparedGroupCount = 0;
      if (chunks instanceof DrawIndirect indirect && level != null) {
         int totalDraws = 0;
         int groupCount = 0;

         for (ChunkSectionLayer layer : ChunkSectionLayerGroup.OPAQUE.layers()) {
            List<GpuMultiDrawIndexedIndirect> list = indirect.drawGroupsPerLayer.get(layer);
            if (list != null) {
               for (GpuMultiDrawIndexedIndirect draw : list) {
                  if (draw.drawCount() > 0) {
                     if (groupCount >= 32) {
                        return;
                     }

                     this.preparedGroups[groupCount] = new TerrainGpuCuller.PreparedGroup(layer, draw, totalDraws, draw.drawCount(), groupCount);
                     totalDraws += draw.drawCount();
                     groupCount++;
                  }
               }
            }
         }

         if (totalDraws != 0 && indirect.chunkSectionInfos.length() != 0L) {
            this.frameIndex++;
            int slot = Math.floorMod(this.frameIndex, 4);
            if (this.frameIndex >= 4L) {
               long statAddr = this.statsBuffer.address() + slot * 1024L;

               for (int i = 0; i < this.lastStats.length; i++) {
                  this.lastStats[i] = MemoryUtil.memGetInt(statAddr + i * 4L);
               }

               this.hasStats = true;
            }

            this.ensureCommandBuffers(totalDraws);
            Minecraft minecraft = Minecraft.getInstance();
            RenderTarget mainTarget = minecraft.gameRenderer.mainRenderTarget();
            int targetW = Math.max(1, mainTarget != null ? mainTarget.width : minecraft.getWindow().getWidth());
            int targetH = Math.max(1, mainTarget != null ? mainTarget.height : minecraft.getWindow().getHeight());
            this.ensurePyramids(targetW, targetH);
            HiZPyramid currHiZ = this.aIsPrev ? this.hiZB : this.hiZA;
            HiZPyramid prevHiZ = this.aIsPrev ? this.hiZA : this.hiZB;
            Matrix4f proj = VulkanAccess.levelProjection(camera.projectionMatrix, new Matrix4f());
            Matrix4f mv = RenderSystem.getModelViewMatrixCopy();
            this.currViewProj.set(proj).mul(mv);
            this.currCamPos = camera.pos;
            double moveX = this.hasPrevFrame ? this.currCamPos.x - this.prevCamPos.x : 0.0;
            double moveY = this.hasPrevFrame ? this.currCamPos.y - this.prevCamPos.y : 0.0;
            double moveZ = this.hasPrevFrame ? this.currCamPos.z - this.prevCamPos.z : 0.0;
            if (this.hasPrevFrame && moveX * moveX + moveY * moveY + moveZ * moveZ > 1024.0) {
               this.invalidateHistory();
            }

            boolean usePrev = this.hasPrevFrame && prevHiZ.isValid();
            this.phase1UsedPrev = usePrev;
            int camBx = (int)Math.floor(camera.pos.x);
            int camBy = (int)Math.floor(camera.pos.y);
            int camBz = (int)Math.floor(camera.pos.z);
            float offX = (float)(camBx - camera.pos.x);
            float offY = (float)(camBy - camera.pos.y);
            float offZ = (float)(camBz - camera.pos.z);
            boolean hiding = !level.getBlockState(BlockPos.containing(camera.pos)).isSolidRender();
            int flags = (usePrev ? 1 : 0) | (hiding ? 2 : 0);
            long frameOffset = slot * 192L;
            ByteBuffer fb = MemoryUtil.memByteBuffer(this.frameBuffer.address() + frameOffset, 192).order(ByteOrder.nativeOrder());
            this.currViewProj.get(0, fb);
            this.prevViewProj.get(64, fb);
            fb.putInt(128, camBx).putInt(132, camBy).putInt(136, camBz).putInt(140, flags);
            fb.putFloat(144, offX).putFloat(148, offY).putFloat(152, offZ).putFloat(156, (float)moveX);
            fb.putFloat(160, (float)moveY).putFloat(164, (float)moveZ);
            fb.putInt(168, currHiZ.width() & 65535 | (currHiZ.height() & 65535) << 16);
            fb.putInt(172, prevHiZ.width() & 65535 | (prevHiZ.height() & 65535) << 16);
            fb.putInt(176, currHiZ.mipLevels()).putInt(180, prevHiZ.mipLevels()).putInt(184, 0).putInt(188, 0);
            this.timer.nextFrame();
            this.hizPipelines.beginFrame(this.frameIndex);
            this.phase1Pipeline.beginFrame(this.frameIndex);
            this.preparePipeline.beginFrame(this.frameIndex);
            this.phase2Pipeline.beginFrame(this.frameIndex);
            this.preparedSectionBuffer = VulkanAccess.vkBuffer(indirect.chunkSectionInfos.buffer());
            this.preparedSectionBaseInt = (int)(indirect.chunkSectionInfos.offset() / 4L);
            long p1CmdBuf = this.phase1Commands.vkBuffer();
            long retCmdBuf = this.retestCommands.vkBuffer();
            long cntBuf = this.countsBuffer.vkBuffer();
            long prevView = prevHiZ.fullView();
            int finalGroupCount = groupCount;
            VulkanAccess.submitCompute(this.device, "Terrain: what is in view", cmd -> {
               prevHiZ.ensureLayout(cmd);
               MemoryStack stack = MemoryStack.stackPush();

               try {
                  VK12.vkCmdFillBuffer(cmd, cntBuf, 0L, finalGroupCount * 32L, 0);
                  VulkanAccess.barrier(cmd, stack, 4096L, 4096L, 2048L, 25769803776L);
                  this.timer.begin(cmd, 0);
                  ByteBuffer push = stack.malloc(20);

                  for (int g = 0; g < finalGroupCount; g++) {
                     TerrainGpuCuller.PreparedGroup pg = this.preparedGroups[g];
                     GpuBufferSlice srcSlice = pg.draw.indirectCommandBuffer();
                     long srcBuf = VulkanAccess.vkBuffer(srcSlice.buffer());
                     int srcFirst = (int)(srcSlice.offset() / 20L);
                     long set = this.phase1Pipeline.allocateDescriptorSet(stack);
                     Buffer writes = VkWriteDescriptorSet.calloc(7, stack);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(0), stack, set, 0, this.frameBuffer.vkBuffer(), frameOffset, 192L);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(1), stack, set, 1, this.preparedSectionBuffer, 0L, -1L);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(2), stack, set, 2, srcBuf, 0L, -1L);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(3), stack, set, 3, p1CmdBuf, 0L, -1L);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(4), stack, set, 4, retCmdBuf, 0L, -1L);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(5), stack, set, 5, cntBuf, 0L, 1024L);
                     ComputePipeline.writeCombinedImageSampler((VkWriteDescriptorSet)writes.get(6), stack, set, 6, this.hizPipelines.sampler(), prevView);
                     this.phase1Pipeline.updateDescriptorSets(writes);
                     this.phase1Pipeline.bind(cmd, stack, set);
                     push.putInt(0, srcFirst).putInt(4, pg.drawCount).putInt(8, pg.dstBaseCmd).putInt(12, this.preparedSectionBaseInt).putInt(16, g);
                     this.phase1Pipeline.pushConstants(cmd, push);
                     ComputePipeline.dispatch1D(cmd, pg.drawCount, 64);
                  }

                  this.timer.end(cmd, 0);
                  if (usePrev) {
                     VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 2048L, 25769803776L);
                     long prepSet = this.preparePipeline.allocateDescriptorSet(stack);
                     Buffer pWrites = VkWriteDescriptorSet.calloc(1, stack);
                     ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)pWrites.get(0), stack, prepSet, 0, cntBuf, 0L, 1024L);
                     this.preparePipeline.updateDescriptorSets(pWrites);
                     this.preparePipeline.bind(cmd, stack, prepSet);
                     ByteBuffer pPush = stack.malloc(4);
                     pPush.putInt(0, finalGroupCount);
                     this.preparePipeline.pushConstants(cmd, pPush);
                     VK12.vkCmdDispatch(cmd, 1, 1, 1);
                  }

                  VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 2050L, 8589934593L);
               } catch (Throwable t$) {
                  if (stack != null) {
                     try {
                        stack.close();
                     } catch (Throwable x2) {
                        t$.addSuppressed(x2);
                     }
                  }

                  throw t$;
               }

               if (stack != null) {
                  stack.close();
               }
            });
            this.preparedTarget = indirect;
            this.preparedGroupCount = groupCount;
         }
      }
   }

   private boolean executeOpaque(
      DrawIndirect chunks,
      RenderPass pass,
      GpuSampler sampler,
      GpuTextureView atlas,
      GpuTextureView lightmap,
      @Nullable ImprovedFogTextures improvedFogTextures,
      boolean hasWaterMask
   ) {
      if (!(pass instanceof IndirectCountPass vkPass)) {
         return false;
      } else {
         GpuTextureView depthView = vkPass.uranium$depthAttachment();
         if (depthView == null) {
            return false;
         }

         int depthW = depthView.getWidth(0);
         int depthH = depthView.getHeight(0);
         HiZPyramid currHiZ = this.aIsPrev ? this.hiZB : this.hiZA;
         if (currHiZ != null && currHiZ.matches(depthW, depthH)) {
            AutoStorageIndexBuffer autoIndices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            GpuBuffer defaultIndexBuffer = chunks.maxIndicesRequired == 0 ? null : autoIndices.getBuffer();
            IndexType defaultIndexType = chunks.maxIndicesRequired == 0 ? null : autoIndices.type();
            GpuSampler nearestSampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            boolean improvedFog = improvedFogTextures != null;
            boolean cloudsInFog = improvedFog && improvedFogTextures.cloudsView() != null;
            this.bindCommonUniforms(chunks, pass, sampler, atlas, lightmap, improvedFogTextures, nearestSampler, improvedFog, cloudsInFog);
            long p1CmdBuf = this.phase1Commands.vkBuffer();
            long p2CmdBuf = this.phase2Commands.vkBuffer();
            long retCmdBuf = this.retestCommands.vkBuffer();
            long cntBuf = this.countsBuffer.vkBuffer();
            this.drawGroups(chunks, pass, vkPass, defaultIndexBuffer, defaultIndexType, improvedFog, cloudsInFog, hasWaterMask, p1CmdBuf, 0);
            int slot = Math.floorMod(this.frameIndex, 4);
            long frameOffset = slot * 192L;
            long depthImageView = VulkanAccess.vkImageView(depthView);
            boolean usePrev = this.phase1UsedPrev;
            int finalGroupCount = this.preparedGroupCount;
            vkPass.uranium$suspendForCompute(
               cmd -> {
                  MemoryStack stack = MemoryStack.stackPush();

                  try {
                     this.timer.begin(cmd, 1);
                     currHiZ.build(cmd, this.hizPipelines, depthImageView, depthW, depthH);
                     this.timer.end(cmd, 1);
                     if (usePrev) {
                        this.timer.begin(cmd, 2);
                        ByteBuffer push = stack.malloc(20);

                        for (int g = 0; g < finalGroupCount; g++) {
                           TerrainGpuCuller.PreparedGroup pg = this.preparedGroups[g];
                           long set = this.phase2Pipeline.allocateDescriptorSet(stack);
                           Buffer writes = VkWriteDescriptorSet.calloc(7, stack);
                           ComputePipeline.writeStorageBuffer(
                              (VkWriteDescriptorSet)writes.get(0), stack, set, 0, this.frameBuffer.vkBuffer(), frameOffset, 192L
                           );
                           ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(1), stack, set, 1, this.preparedSectionBuffer, 0L, -1L);
                           ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(2), stack, set, 2, p1CmdBuf, 0L, -1L);
                           ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(3), stack, set, 3, p2CmdBuf, 0L, -1L);
                           ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(4), stack, set, 4, retCmdBuf, 0L, -1L);
                           ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)writes.get(5), stack, set, 5, cntBuf, 0L, 1024L);
                           ComputePipeline.writeCombinedImageSampler(
                              (VkWriteDescriptorSet)writes.get(6), stack, set, 6, this.hizPipelines.sampler(), currHiZ.fullView()
                           );
                           this.phase2Pipeline.updateDescriptorSets(writes);
                           this.phase2Pipeline.bind(cmd, stack, set);
                           push.putInt(0, 0).putInt(4, pg.drawCount).putInt(8, pg.dstBaseCmd).putInt(12, this.preparedSectionBaseInt).putInt(16, g);
                           this.phase2Pipeline.pushConstants(cmd, push);
                           VK12.vkCmdDispatchIndirect(cmd, cntBuf, g * 32L + 12L);
                        }

                        this.timer.end(cmd, 2);
                        VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 4096L, 2048L);
                     }

                     org.lwjgl.vulkan.VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack)
                        .srcOffset(0L)
                        .dstOffset(slot * 1024L)
                        .size(finalGroupCount * 32L);
                     VK12.vkCmdCopyBuffer(cmd, cntBuf, this.statsBuffer.vkBuffer(), copy);
                  } catch (Throwable t$) {
                     if (stack != null) {
                        try {
                           stack.close();
                        } catch (Throwable x2) {
                           t$.addSuppressed(x2);
                        }
                     }

                     throw t$;
                  }

                  if (stack != null) {
                     stack.close();
                  }
               }
            );
            if (usePrev) {
               this.bindCommonUniforms(chunks, pass, sampler, atlas, lightmap, improvedFogTextures, nearestSampler, improvedFog, cloudsInFog);
               this.drawGroups(chunks, pass, vkPass, defaultIndexBuffer, defaultIndexType, improvedFog, cloudsInFog, hasWaterMask, p2CmdBuf, 2);
            }

            this.lastGroupCount = finalGroupCount;
            this.aIsPrev = !this.aIsPrev;
            this.prevViewProj.set(this.currViewProj);
            this.prevCamPos = this.currCamPos;
            this.hasPrevFrame = true;
            this.preparedTarget = null;
            return true;
         } else {
            this.invalidateHistory();
            this.preparedTarget = null;
            return false;
         }
      }
   }

   private void bindCommonUniforms(
      DrawIndirect chunks,
      RenderPass pass,
      GpuSampler sampler,
      GpuTextureView atlas,
      GpuTextureView lightmap,
      @Nullable ImprovedFogTextures improvedFogTextures,
      GpuSampler nearestSampler,
      boolean improvedFog,
      boolean cloudsInFog
   ) {
      pass.setUniform("TerrainUniform", chunks.terrainTransformUBO);
      pass.setUniform("Sampler0", atlas, sampler);
      pass.setUniform("Sampler2", lightmap, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
      if (improvedFog) {
         pass.setUniform("SkySampler", improvedFogTextures.skyView(), nearestSampler);
         if (cloudsInFog) {
            pass.setUniform("CloudsSampler", improvedFogTextures.cloudsView(), nearestSampler);
            pass.setUniform("CloudsDepthSampler", improvedFogTextures.cloudsDepthView(), nearestSampler);
         }
      }
   }

   private void drawGroups(
      DrawIndirect chunks,
      RenderPass pass,
      IndirectCountPass vkPass,
      @Nullable GpuBuffer defaultIndexBuffer,
      @Nullable IndexType defaultIndexType,
      boolean improvedFog,
      boolean cloudsInFog,
      boolean hasWaterMask,
      long cmdBuffer,
      int countFieldOffsetInts
   ) {
      ChunkSectionLayer currentLayer = null;
      long cntBuf = this.countsBuffer.vkBuffer();

      for (int g = 0; g < this.preparedGroupCount; g++) {
         TerrainGpuCuller.PreparedGroup pg = this.preparedGroups[g];
         if (pg.layer != currentLayer) {
            currentLayer = pg.layer;
            pass.setPipeline(
               RenderSystem.getCompiledPipeline(currentLayer.pipeline(true, improvedFog, cloudsInFog, false, null, hasWaterMask), pass.activeSubpass())
            );
            pass.setVertexBuffer(0, chunks.chunkSectionInfos);
         }

         GpuMultiDrawIndexedIndirect draw = pg.draw;
         pass.setUniform("TerrainVertexBuffer", draw.vertexBuffer());
         IndexType indexType = draw.indexType() == null ? defaultIndexType : draw.indexType();
         pass.setIndexBuffer(draw.indexBuffer() == null ? defaultIndexBuffer : draw.indexBuffer().buffer(), indexType);
         vkPass.uranium$drawIndexedIndirectCount(cmdBuffer, pg.dstBaseCmd * 20L, cntBuf, g * 32L + countFieldOffsetInts * 4L, pg.drawCount);
      }
   }

   private void ensureCommandBuffers(int totalDraws) {
      if (totalDraws > this.commandCapacity || this.phase1Commands == null) {
         int cap = Math.max(2048, totalDraws + totalDraws / 2);
         this.commandCapacity = cap;
         if (this.phase1Commands != null) {
            this.phase1Commands.close();
         }

         if (this.phase2Commands != null) {
            this.phase2Commands.close();
         }

         if (this.retestCommands != null) {
            this.retestCommands.close();
         }

         long bytes = cap * 20L;
         this.phase1Commands = StorageBuffer.deviceLocal(this.device, bytes, "Uranium Terrain Cull P1");
         this.phase2Commands = StorageBuffer.deviceLocal(this.device, bytes, "Uranium Terrain Cull P2");
         this.retestCommands = StorageBuffer.deviceLocal(this.device, bytes, "Uranium Terrain Cull Retest");
      }
   }

   private void ensurePyramids(int width, int height) {
      if (this.hiZA == null || !this.hiZA.matches(width, height)) {
         if (this.hiZA != null) {
            this.hiZA.close();
         }

         if (this.hiZB != null) {
            this.hiZB.close();
         }

         this.hiZA = new HiZPyramid(this.device, width, height, "Uranium Terrain HiZ A");
         this.hiZB = new HiZPyramid(this.device, width, height, "Uranium Terrain HiZ B");
         this.hasPrevFrame = false;
      }
   }

   private void invalidateHistory() {
      this.hasPrevFrame = false;
      if (this.hiZA != null) {
         this.hiZA.invalidate();
      }

      if (this.hiZB != null) {
         this.hiZB.invalidate();
      }
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         this.hizPipelines.close();
         this.phase1Pipeline.close();
         this.preparePipeline.close();
         this.phase2Pipeline.close();
         this.timer.close();
         this.frameBuffer.close();
         this.countsBuffer.close();
         this.statsBuffer.close();
         if (this.phase1Commands != null) {
            this.phase1Commands.close();
         }

         if (this.phase2Commands != null) {
            this.phase2Commands.close();
         }

         if (this.retestCommands != null) {
            this.retestCommands.close();
         }

         if (this.hiZA != null) {
            this.hiZA.close();
         }

         if (this.hiZB != null) {
            this.hiZB.close();
         }
      }
   }

   private record PreparedGroup(ChunkSectionLayer layer, GpuMultiDrawIndexedIndirect draw, int dstBaseCmd, int drawCount, int groupIndex) {
   }
}
