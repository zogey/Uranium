package dev.uranium.client.distant;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.Uranium;
import dev.uranium.client.developer.Overlay;
import dev.uranium.client.vulkan.ComputePipeline;
import dev.uranium.client.vulkan.ComputeTimer;
import dev.uranium.client.vulkan.HiZPyramid;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.Marks;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer;

final class DistantGpuCuller implements AutoCloseable {
   private static final int RING_SLOTS = 4;
   private static final int FRAME_STRIDE = 512;
   private static final int REAL_BYTES = 65536;
   private static final int PIECE_BYTES = 80;
   private static final int DRAW_CMD_BYTES = 20;
   private static final int BUCKET_COUNT = 16;
   private static final int COUNTS_INTS = 25;
   private static final int COUNTS_BYTES = 112;
   private static final int STATS_STRIDE = 128;
   private static final int PLAIN1_BASE = 0;
   private static final int PLAIN1_BANDS = 4;
   private static final int BUCKET_HOLE1 = 4;
   private static final int FAR1_BASE = 5;
   private static final int FAR1_BANDS = 6;
   private static final int BUCKET_WATER = 11;
   private static final int BUCKET_WATER_HOLE = 12;
   private static final int BUCKET_PLAIN2 = 13;
   private static final int BUCKET_HOLE2 = 14;
   private static final int BUCKET_FAR2 = 15;
   // Everything that draws, compute and copies. Naming the steps for tessellation, which is off, is an error.
   private static final long EARLIER = 0x8000L | 0x800L | 0x1000L;
   private static final int PROBE_COOLDOWN_FRAMES = 300;
   private static final double PROBE_MOVE_DIST_SQ = 576.0;
   private static final int HIZ_MIN_CULL_PERCENT = 6;
   private static final String COMMON_GLSL = "struct PieceData {\n\tvec4 minPosAndFirst;\n\tvec4 maxPosAndMeta;\n\tivec4 tileAndStarts0;\n\tivec4 startsA;\n\tivec4 startsB;\n};\n\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tvec4 planes[6];\n\tvec4 cameraDelta;\n\tvec4 camMoveAndPlain;\n\tvec4 aheadAndFlags;\n\tivec4 realInfo;\n\tivec4 hizInfo;\n\tivec4 prevHizInfo;\n\tuvec4 bucketBase[4];\n\tuvec4 bucketCap[4];\n};\n\nlayout(std430, binding = 1) readonly buffer Pieces {\n\tPieceData pieces[];\n};\n\nlayout(std430, binding = 2) readonly buffer RealDrawn {\n\tuint realDrawn[];\n};\n\nlayout(std430, binding = 3) buffer Commands {\n\tDrawCmd commands[];\n};\n\nlayout(std430, binding = 4) buffer Counts {\n\tuint counts[];\n};\n\nlayout(std430, binding = 5) buffer RetestList {\n\tuint retestIndices[];\n};\n\nuint getBucketBase(uint b) {\n\treturn bucketBase[b >> 2u][b & 3u];\n}\n\nuint getBucketCap(uint b) {\n\treturn bucketCap[b >> 2u][b & 3u];\n}\n\nvoid emitDraw(uint bucket, uint firstQuad, uint quadCount) {\n\tuint slot = atomicAdd(counts[bucket], 1u);\n\tif ((floatBitsToUint(aheadAndFlags.w) & 8u) != 0u) {\n\t\tatomicAdd(counts[24], quadCount);\n\t}\n\tuint cap = getBucketCap(bucket);\n\tif (slot < cap) {\n\t\tuint idx = getBucketBase(bucket) + slot;\n\t\tcommands[idx].indexCount = quadCount * 6u;\n\t\tcommands[idx].instanceCount = 1u;\n\t\tcommands[idx].firstIndex = 0u;\n\t\tcommands[idx].vertexOffset = int(firstQuad * 4u);\n\t\tcommands[idx].firstInstance = 0u;\n\t}\n}\n\nint realCovers(int tileX, int tileZ, int level, int around) {\n\tint size = 2 << level;\n\tint fromX = tileX * size - around;\n\tint fromZ = tileZ * size - around;\n\tint toX = (tileX + 1) * size + around;\n\tint toZ = (tileZ + 1) * size + around;\n\tint cx = realInfo.x;\n\tint cz = realInfo.y;\n\tint reach = realInfo.z;\n\tint minX = max(fromX, cx - reach);\n\tint maxX = min(toX, cx + reach + 1);\n\tint minZ = max(fromZ, cz - reach);\n\tint maxZ = min(toZ, cz + reach + 1);\n\tif (minX >= maxX || minZ >= maxZ) {\n\t\treturn 0;\n\t}\n\tbool inside = (fromX >= cx - reach) && (fromZ >= cz - reach) && (toX <= cx + reach + 1) && (toZ <= cz + reach + 1);\n\tbool some = false;\n\tbool all = inside;\n\tfor (int z = minZ; z < maxZ; z++) {\n\t\tint row = (z & 127) * 128;\n\t\tfor (int x = minX; x < maxX; x++) {\n\t\t\tuint here = realDrawn[row + (x & 127)];\n\t\t\tsome = some || (here != 0u);\n\t\t\tall = all && (here == 0xFFFFFFFFu);\n\t\t\tif (some && !all) {\n\t\t\t\treturn 1;\n\t\t\t}\n\t\t}\n\t}\n\treturn some ? (all ? 2 : 1) : 0;\n}\n\n// Conservative anisotropic Reversed-Z Hi-Z test: avoids square-mip sky leakage on wide/flat horizon tiles.\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n\nvoid emitPiece(PieceData piece, vec3 bMin, vec3 bMax, float nearXZ, int covers, bool isFar, bool banded) {\n\tuint firstQuad = floatBitsToUint(piece.minPosAndFirst.w);\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tbool hasSeams = (meta & 32u) != 0u;\n\tbool seamNeeded = (covers == 1) || (!isFar && hasSeams && realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 1) > 0);\n\n\tuint opaqueBucket;\n\tif (covers != 0 || (meta & 128u) != 0u || (meta & 256u) != 0u || (meta & 64u) != 0u && nearXZ < 0.15 * camMoveAndPlain.w) {\n\t\topaqueBucket = banded ? 4u : 14u;\n\t} else {\n\t\tbool useFar = false;\n\t\tif (isFar) {\n\t\t\tvec3 ahead = aheadAndFlags.xyz;\n\t\t\tfloat depth = min(ahead.x * bMin.x, ahead.x * bMax.x) + min(ahead.y * bMin.y, ahead.y * bMax.y) + min(ahead.z * bMin.z, ahead.z * bMax.z);\n\t\t\tuseFar = depth > camMoveAndPlain.w;\n\t\t}\n\t\tif (!banded) {\n\t\t\topaqueBucket = useFar ? 15u : 13u;\n\t\t} else if (useFar) {\n\t\t\tfloat ratio = max(nearXZ / max(camMoveAndPlain.w, 1.0), 1.0);\n\t\t\tuint farBand = clamp(uint(floor(log2(ratio) * 2.0)), 0u, 5u);\n\t\t\topaqueBucket = 5u + farBand;\n\t\t} else {\n\t\t\tuint plainBand = clamp(uint(floor(4.0 * nearXZ / max(camMoveAndPlain.w, 1.0))), 0u, 3u);\n\t\t\topaqueBucket = plainBand;\n\t\t}\n\t}\n\n\tint starts[9];\n\tstarts[0] = piece.tileAndStarts0.z;\n\tstarts[1] = piece.tileAndStarts0.w;\n\tstarts[2] = piece.startsA.x;\n\tstarts[3] = piece.startsA.y;\n\tstarts[4] = piece.startsA.z;\n\tstarts[5] = piece.startsA.w;\n\tstarts[6] = piece.startsB.x;\n\tstarts[7] = piece.startsB.y;\n\tstarts[8] = piece.startsB.z;\n\n\tint runStart = -1;\n\tfor (int dir = 0; dir <= 7; dir++) {\n\t\tbool seen = false;\n\t\tif (dir == 0) seen = bMax.z > 0.0;\n\t\telse if (dir == 1) seen = bMax.x > 0.0;\n\t\telse if (dir == 2) seen = bMin.y < 0.0;\n\t\telse if (dir == 3) seen = bMin.x < 0.0;\n\t\telse if (dir == 4) seen = bMin.z < 0.0;\n\t\telse if (dir == 5) seen = bMax.y > 0.0;\n\t\telse if (dir == 6) seen = seamNeeded;\n\t\tif (seen && runStart < 0) {\n\t\t\trunStart = starts[dir];\n\t\t} else if (!seen && runStart >= 0) {\n\t\t\tint qCount = starts[dir] - runStart;\n\t\t\tif (qCount > 0) {\n\t\t\t\temitDraw(opaqueBucket, firstQuad + uint(runStart), uint(qCount));\n\t\t\t}\n\t\t\trunStart = -1;\n\t\t}\n\t}\n\n\tif (bMin.y < 0.0) {\n\t\tint wCount = starts[8] - starts[7];\n\t\tif (wCount > 0) {\n\t\t\temitDraw(covers == 0 && (meta & 128u) == 0u ? 11u : 12u, firstQuad + uint(starts[7]), uint(wCount));\n\t\t}\n\t}\n}\n";
   private static final String PHASE1_GLSL = "#version 460\nlayout(local_size_x = 64) in;\nstruct PieceData {\n\tvec4 minPosAndFirst;\n\tvec4 maxPosAndMeta;\n\tivec4 tileAndStarts0;\n\tivec4 startsA;\n\tivec4 startsB;\n};\n\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tvec4 planes[6];\n\tvec4 cameraDelta;\n\tvec4 camMoveAndPlain;\n\tvec4 aheadAndFlags;\n\tivec4 realInfo;\n\tivec4 hizInfo;\n\tivec4 prevHizInfo;\n\tuvec4 bucketBase[4];\n\tuvec4 bucketCap[4];\n};\n\nlayout(std430, binding = 1) readonly buffer Pieces {\n\tPieceData pieces[];\n};\n\nlayout(std430, binding = 2) readonly buffer RealDrawn {\n\tuint realDrawn[];\n};\n\nlayout(std430, binding = 3) buffer Commands {\n\tDrawCmd commands[];\n};\n\nlayout(std430, binding = 4) buffer Counts {\n\tuint counts[];\n};\n\nlayout(std430, binding = 5) buffer RetestList {\n\tuint retestIndices[];\n};\n\nuint getBucketBase(uint b) {\n\treturn bucketBase[b >> 2u][b & 3u];\n}\n\nuint getBucketCap(uint b) {\n\treturn bucketCap[b >> 2u][b & 3u];\n}\n\nvoid emitDraw(uint bucket, uint firstQuad, uint quadCount) {\n\tuint slot = atomicAdd(counts[bucket], 1u);\n\tif ((floatBitsToUint(aheadAndFlags.w) & 8u) != 0u) {\n\t\tatomicAdd(counts[24], quadCount);\n\t}\n\tuint cap = getBucketCap(bucket);\n\tif (slot < cap) {\n\t\tuint idx = getBucketBase(bucket) + slot;\n\t\tcommands[idx].indexCount = quadCount * 6u;\n\t\tcommands[idx].instanceCount = 1u;\n\t\tcommands[idx].firstIndex = 0u;\n\t\tcommands[idx].vertexOffset = int(firstQuad * 4u);\n\t\tcommands[idx].firstInstance = 0u;\n\t}\n}\n\nint realCovers(int tileX, int tileZ, int level, int around) {\n\tint size = 2 << level;\n\tint fromX = tileX * size - around;\n\tint fromZ = tileZ * size - around;\n\tint toX = (tileX + 1) * size + around;\n\tint toZ = (tileZ + 1) * size + around;\n\tint cx = realInfo.x;\n\tint cz = realInfo.y;\n\tint reach = realInfo.z;\n\tint minX = max(fromX, cx - reach);\n\tint maxX = min(toX, cx + reach + 1);\n\tint minZ = max(fromZ, cz - reach);\n\tint maxZ = min(toZ, cz + reach + 1);\n\tif (minX >= maxX || minZ >= maxZ) {\n\t\treturn 0;\n\t}\n\tbool inside = (fromX >= cx - reach) && (fromZ >= cz - reach) && (toX <= cx + reach + 1) && (toZ <= cz + reach + 1);\n\tbool some = false;\n\tbool all = inside;\n\tfor (int z = minZ; z < maxZ; z++) {\n\t\tint row = (z & 127) * 128;\n\t\tfor (int x = minX; x < maxX; x++) {\n\t\t\tuint here = realDrawn[row + (x & 127)];\n\t\t\tsome = some || (here != 0u);\n\t\t\tall = all && (here == 0xFFFFFFFFu);\n\t\t\tif (some && !all) {\n\t\t\t\treturn 1;\n\t\t\t}\n\t\t}\n\t}\n\treturn some ? (all ? 2 : 1) : 0;\n}\n\n// Conservative anisotropic Reversed-Z Hi-Z test: avoids square-mip sky leakage on wide/flat horizon tiles.\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n\nvoid emitPiece(PieceData piece, vec3 bMin, vec3 bMax, float nearXZ, int covers, bool isFar, bool banded) {\n\tuint firstQuad = floatBitsToUint(piece.minPosAndFirst.w);\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tbool hasSeams = (meta & 32u) != 0u;\n\tbool seamNeeded = (covers == 1) || (!isFar && hasSeams && realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 1) > 0);\n\n\tuint opaqueBucket;\n\tif (covers != 0 || (meta & 128u) != 0u || (meta & 256u) != 0u || (meta & 64u) != 0u && nearXZ < 0.15 * camMoveAndPlain.w) {\n\t\topaqueBucket = banded ? 4u : 14u;\n\t} else {\n\t\tbool useFar = false;\n\t\tif (isFar) {\n\t\t\tvec3 ahead = aheadAndFlags.xyz;\n\t\t\tfloat depth = min(ahead.x * bMin.x, ahead.x * bMax.x) + min(ahead.y * bMin.y, ahead.y * bMax.y) + min(ahead.z * bMin.z, ahead.z * bMax.z);\n\t\t\tuseFar = depth > camMoveAndPlain.w;\n\t\t}\n\t\tif (!banded) {\n\t\t\topaqueBucket = useFar ? 15u : 13u;\n\t\t} else if (useFar) {\n\t\t\tfloat ratio = max(nearXZ / max(camMoveAndPlain.w, 1.0), 1.0);\n\t\t\tuint farBand = clamp(uint(floor(log2(ratio) * 2.0)), 0u, 5u);\n\t\t\topaqueBucket = 5u + farBand;\n\t\t} else {\n\t\t\tuint plainBand = clamp(uint(floor(4.0 * nearXZ / max(camMoveAndPlain.w, 1.0))), 0u, 3u);\n\t\t\topaqueBucket = plainBand;\n\t\t}\n\t}\n\n\tint starts[9];\n\tstarts[0] = piece.tileAndStarts0.z;\n\tstarts[1] = piece.tileAndStarts0.w;\n\tstarts[2] = piece.startsA.x;\n\tstarts[3] = piece.startsA.y;\n\tstarts[4] = piece.startsA.z;\n\tstarts[5] = piece.startsA.w;\n\tstarts[6] = piece.startsB.x;\n\tstarts[7] = piece.startsB.y;\n\tstarts[8] = piece.startsB.z;\n\n\tint runStart = -1;\n\tfor (int dir = 0; dir <= 7; dir++) {\n\t\tbool seen = false;\n\t\tif (dir == 0) seen = bMax.z > 0.0;\n\t\telse if (dir == 1) seen = bMax.x > 0.0;\n\t\telse if (dir == 2) seen = bMin.y < 0.0;\n\t\telse if (dir == 3) seen = bMin.x < 0.0;\n\t\telse if (dir == 4) seen = bMin.z < 0.0;\n\t\telse if (dir == 5) seen = bMax.y > 0.0;\n\t\telse if (dir == 6) seen = seamNeeded;\n\t\tif (seen && runStart < 0) {\n\t\t\trunStart = starts[dir];\n\t\t} else if (!seen && runStart >= 0) {\n\t\t\tint qCount = starts[dir] - runStart;\n\t\t\tif (qCount > 0) {\n\t\t\t\temitDraw(opaqueBucket, firstQuad + uint(runStart), uint(qCount));\n\t\t\t}\n\t\t\trunStart = -1;\n\t\t}\n\t}\n\n\tif (bMin.y < 0.0) {\n\t\tint wCount = starts[8] - starts[7];\n\t\tif (wCount > 0) {\n\t\t\temitDraw(covers == 0 && (meta & 128u) == 0u ? 11u : 12u, firstQuad + uint(starts[7]), uint(wCount));\n\t\t}\n\t}\n}\nlayout(set = 0, binding = 6) uniform sampler2D prevHiZ;\n\nvoid main() {\n\tuint idx = gl_GlobalInvocationID.x;\n\tif (idx >= uint(realInfo.w)) {\n\t\treturn;\n\t}\n\n\tPieceData piece = pieces[idx];\n\tif (piece.startsB.z <= 0) {\n\t\treturn;\n\t}\n\n\tvec3 bMin = piece.minPosAndFirst.xyz - cameraDelta.xyz;\n\tvec3 bMax = piece.maxPosAndMeta.xyz - cameraDelta.xyz;\n\n\t// 1. Conservative 6-plane frustum test\n\tvec3 center = 0.5 * (bMin + bMax);\n\tfloat eps = 0.5 + 1.0e-5 * length(center);\n\tfor (int i = 0; i < 6; i++) {\n\t\tvec4 p = planes[i];\n\t\tvec3 pv = vec3(p.x > 0.0 ? bMax.x : bMin.x, p.y > 0.0 ? bMax.y : bMin.y, p.z > 0.0 ? bMax.z : bMin.z);\n\t\tif (dot(p.xyz, pv) + p.w < -eps) {\n\t\t\tatomicAdd(counts[20], 1u);\n\t\t\treturn;\n\t\t}\n\t}\n\n\t// 2. Real chunk coverage (exact match to RealChunks.covers)\n\tfloat nearXZ = length(vec2(max(0.0, max(bMin.x, -bMax.x)), max(0.0, max(bMin.z, -bMax.z))));\n\tbool isFar = nearXZ > cameraDelta.w;\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tint covers = isFar ? 0 : realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 0);\n\tif (covers == 2) {\n\t\tatomicAdd(counts[21], 1u);\n\t\treturn;\n\t}\n\n\t// 3. Previous-frame full-depth Hi-Z occlusion test (when active).\n\tuint flags = floatBitsToUint(aheadAndFlags.w);\n\tif ((flags & 3u) == 3u) {\n\t\tif (isOccludedByHiZ(bMin, bMax, prevViewProj, camMoveAndPlain.xyz, prevHiZ, hizInfo.w, prevHizInfo.x, prevHizInfo.y, true)) {\n\t\t\tuint rSlot = atomicAdd(counts[16], 1u);\n\t\t\tif (rSlot < uint(prevHizInfo.z)) {\n\t\t\t\tretestIndices[rSlot] = idx;\n\t\t\t\treturn;\n\t\t\t}\n\t\t}\n\t}\n\n\tatomicAdd(counts[22], 1u);\n\temitPiece(piece, bMin, bMax, nearXZ, covers, isFar, true);\n}\n";
   private static final String PREPARE_RETEST_GLSL = "#version 460\nlayout(local_size_x = 1) in;\nlayout(std430, binding = 0) buffer Counts {\n\tuint counts[];\n};\nlayout(push_constant) uniform Push {\n\tuint maxRetest;\n};\n\nvoid main() {\n\tuint r = min(counts[16], maxRetest);\n\tcounts[17] = (r + 63u) >> 6u;\n\tcounts[18] = 1u;\n\tcounts[19] = 1u;\n}\n";
   private static final String PHASE2_GLSL = "#version 460\nlayout(local_size_x = 64) in;\nstruct PieceData {\n\tvec4 minPosAndFirst;\n\tvec4 maxPosAndMeta;\n\tivec4 tileAndStarts0;\n\tivec4 startsA;\n\tivec4 startsB;\n};\n\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tvec4 planes[6];\n\tvec4 cameraDelta;\n\tvec4 camMoveAndPlain;\n\tvec4 aheadAndFlags;\n\tivec4 realInfo;\n\tivec4 hizInfo;\n\tivec4 prevHizInfo;\n\tuvec4 bucketBase[4];\n\tuvec4 bucketCap[4];\n};\n\nlayout(std430, binding = 1) readonly buffer Pieces {\n\tPieceData pieces[];\n};\n\nlayout(std430, binding = 2) readonly buffer RealDrawn {\n\tuint realDrawn[];\n};\n\nlayout(std430, binding = 3) buffer Commands {\n\tDrawCmd commands[];\n};\n\nlayout(std430, binding = 4) buffer Counts {\n\tuint counts[];\n};\n\nlayout(std430, binding = 5) buffer RetestList {\n\tuint retestIndices[];\n};\n\nuint getBucketBase(uint b) {\n\treturn bucketBase[b >> 2u][b & 3u];\n}\n\nuint getBucketCap(uint b) {\n\treturn bucketCap[b >> 2u][b & 3u];\n}\n\nvoid emitDraw(uint bucket, uint firstQuad, uint quadCount) {\n\tuint slot = atomicAdd(counts[bucket], 1u);\n\tif ((floatBitsToUint(aheadAndFlags.w) & 8u) != 0u) {\n\t\tatomicAdd(counts[24], quadCount);\n\t}\n\tuint cap = getBucketCap(bucket);\n\tif (slot < cap) {\n\t\tuint idx = getBucketBase(bucket) + slot;\n\t\tcommands[idx].indexCount = quadCount * 6u;\n\t\tcommands[idx].instanceCount = 1u;\n\t\tcommands[idx].firstIndex = 0u;\n\t\tcommands[idx].vertexOffset = int(firstQuad * 4u);\n\t\tcommands[idx].firstInstance = 0u;\n\t}\n}\n\nint realCovers(int tileX, int tileZ, int level, int around) {\n\tint size = 2 << level;\n\tint fromX = tileX * size - around;\n\tint fromZ = tileZ * size - around;\n\tint toX = (tileX + 1) * size + around;\n\tint toZ = (tileZ + 1) * size + around;\n\tint cx = realInfo.x;\n\tint cz = realInfo.y;\n\tint reach = realInfo.z;\n\tint minX = max(fromX, cx - reach);\n\tint maxX = min(toX, cx + reach + 1);\n\tint minZ = max(fromZ, cz - reach);\n\tint maxZ = min(toZ, cz + reach + 1);\n\tif (minX >= maxX || minZ >= maxZ) {\n\t\treturn 0;\n\t}\n\tbool inside = (fromX >= cx - reach) && (fromZ >= cz - reach) && (toX <= cx + reach + 1) && (toZ <= cz + reach + 1);\n\tbool some = false;\n\tbool all = inside;\n\tfor (int z = minZ; z < maxZ; z++) {\n\t\tint row = (z & 127) * 128;\n\t\tfor (int x = minX; x < maxX; x++) {\n\t\t\tuint here = realDrawn[row + (x & 127)];\n\t\t\tsome = some || (here != 0u);\n\t\t\tall = all && (here == 0xFFFFFFFFu);\n\t\t\tif (some && !all) {\n\t\t\t\treturn 1;\n\t\t\t}\n\t\t}\n\t}\n\treturn some ? (all ? 2 : 1) : 0;\n}\n\n// Conservative anisotropic Reversed-Z Hi-Z test: avoids square-mip sky leakage on wide/flat horizon tiles.\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n\nvoid emitPiece(PieceData piece, vec3 bMin, vec3 bMax, float nearXZ, int covers, bool isFar, bool banded) {\n\tuint firstQuad = floatBitsToUint(piece.minPosAndFirst.w);\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tbool hasSeams = (meta & 32u) != 0u;\n\tbool seamNeeded = (covers == 1) || (!isFar && hasSeams && realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 1) > 0);\n\n\tuint opaqueBucket;\n\tif (covers != 0 || (meta & 128u) != 0u || (meta & 256u) != 0u || (meta & 64u) != 0u && nearXZ < 0.15 * camMoveAndPlain.w) {\n\t\topaqueBucket = banded ? 4u : 14u;\n\t} else {\n\t\tbool useFar = false;\n\t\tif (isFar) {\n\t\t\tvec3 ahead = aheadAndFlags.xyz;\n\t\t\tfloat depth = min(ahead.x * bMin.x, ahead.x * bMax.x) + min(ahead.y * bMin.y, ahead.y * bMax.y) + min(ahead.z * bMin.z, ahead.z * bMax.z);\n\t\t\tuseFar = depth > camMoveAndPlain.w;\n\t\t}\n\t\tif (!banded) {\n\t\t\topaqueBucket = useFar ? 15u : 13u;\n\t\t} else if (useFar) {\n\t\t\tfloat ratio = max(nearXZ / max(camMoveAndPlain.w, 1.0), 1.0);\n\t\t\tuint farBand = clamp(uint(floor(log2(ratio) * 2.0)), 0u, 5u);\n\t\t\topaqueBucket = 5u + farBand;\n\t\t} else {\n\t\t\tuint plainBand = clamp(uint(floor(4.0 * nearXZ / max(camMoveAndPlain.w, 1.0))), 0u, 3u);\n\t\t\topaqueBucket = plainBand;\n\t\t}\n\t}\n\n\tint starts[9];\n\tstarts[0] = piece.tileAndStarts0.z;\n\tstarts[1] = piece.tileAndStarts0.w;\n\tstarts[2] = piece.startsA.x;\n\tstarts[3] = piece.startsA.y;\n\tstarts[4] = piece.startsA.z;\n\tstarts[5] = piece.startsA.w;\n\tstarts[6] = piece.startsB.x;\n\tstarts[7] = piece.startsB.y;\n\tstarts[8] = piece.startsB.z;\n\n\tint runStart = -1;\n\tfor (int dir = 0; dir <= 7; dir++) {\n\t\tbool seen = false;\n\t\tif (dir == 0) seen = bMax.z > 0.0;\n\t\telse if (dir == 1) seen = bMax.x > 0.0;\n\t\telse if (dir == 2) seen = bMin.y < 0.0;\n\t\telse if (dir == 3) seen = bMin.x < 0.0;\n\t\telse if (dir == 4) seen = bMin.z < 0.0;\n\t\telse if (dir == 5) seen = bMax.y > 0.0;\n\t\telse if (dir == 6) seen = seamNeeded;\n\t\tif (seen && runStart < 0) {\n\t\t\trunStart = starts[dir];\n\t\t} else if (!seen && runStart >= 0) {\n\t\t\tint qCount = starts[dir] - runStart;\n\t\t\tif (qCount > 0) {\n\t\t\t\temitDraw(opaqueBucket, firstQuad + uint(runStart), uint(qCount));\n\t\t\t}\n\t\t\trunStart = -1;\n\t\t}\n\t}\n\n\tif (bMin.y < 0.0) {\n\t\tint wCount = starts[8] - starts[7];\n\t\tif (wCount > 0) {\n\t\t\temitDraw(covers == 0 && (meta & 128u) == 0u ? 11u : 12u, firstQuad + uint(starts[7]), uint(wCount));\n\t\t}\n\t}\n}\nlayout(set = 0, binding = 6) uniform sampler2D currentHiZ;\n\nvoid main() {\n\tuint tid = gl_GlobalInvocationID.x;\n\tuint total = min(counts[16], uint(prevHizInfo.z));\n\tif (tid >= total) {\n\t\treturn;\n\t}\n\n\tuint idx = retestIndices[tid];\n\tPieceData piece = pieces[idx];\n\tvec3 bMin = piece.minPosAndFirst.xyz - cameraDelta.xyz;\n\tvec3 bMax = piece.maxPosAndMeta.xyz - cameraDelta.xyz;\n\n\tif (isOccludedByHiZ(bMin, bMax, viewProj, vec3(0.0), currentHiZ, hizInfo.x, hizInfo.y, hizInfo.z, false)) {\n\t\treturn;\n\t}\n\n\tfloat nearXZ = length(vec2(max(0.0, max(bMin.x, -bMax.x)), max(0.0, max(bMin.z, -bMax.z))));\n\tbool isFar = nearXZ > cameraDelta.w;\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tint covers = isFar ? 0 : realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 0);\n\tif (covers == 2) {\n\t\treturn;\n\t}\n\n\tatomicAdd(counts[23], 1u);\n\temitPiece(piece, bMin, bMax, nearXZ, covers, isFar, false);\n}\n";
   private final VulkanDevice device;
   private final HiZPyramid.Pipelines hizPipelines;
   private final ComputePipeline phase1Pipeline;
   private final ComputePipeline prepareRetestPipeline;
   private final ComputePipeline phase2Pipeline;
   private final ComputeTimer timer;
   private @Nullable LandList list;
   private boolean listed;
   private int chosenPages;
   private int targetWidth;
   private int targetHeight;
   private long chosenPagesVersion = -1L;
   private final StorageBuffer frameBuffer;
   private final StorageBuffer realBuffer;
   private final StorageBuffer countsBuffer;
   private final StorageBuffer statsBuffer;
   private final StorageBuffer[] pieceBuffers = new StorageBuffer[4];
   private final long[] pieceBufferVersions = new long[4];
   private int pieceCapacity;
   private int pieceCount;
   private double uploadOriginX;
   private double uploadOriginZ;
   private @Nullable StorageBuffer commandsBuffer;
   private @Nullable StorageBuffer retestBuffer;
   private int commandCapacity;
   private final int[] bucketBases = new int[16];
   private final int[] bucketCaps = new int[16];
   private final long[] phase1Sets = new long[8];
   private final long[] phase2Sets = new long[8];
   private final long[] slotDescEpoch = new long[4];
   private long descriptorEpoch = 1L;
   private long prepDescriptorSet;
   private @Nullable HiZPyramid hiZA;
   private @Nullable HiZPyramid hiZB;
   private boolean aIsPrev;
   private final Matrix4f currViewProj = new Matrix4f();
   private final Matrix4f prevViewProj = new Matrix4f();
   private Vec3 currCamPos = Vec3.ZERO;
   private Vec3 prevCamPos = Vec3.ZERO;
   private boolean hasPrevFrame;
   private boolean phase1UsedPrev;
   /** For looking for the fault of the stopped Radeon cards: false leaves out the depth pyramid and the second look, the rest of the card's choice stays. */
   private static final boolean PYRAMID = !"false".equals(System.getProperty("uranium.vulkan.pyramid"));
   private boolean hizActive = PYRAMID;
   private int probeFrames = 5;
   private int probeCooldown;
   private Vec3 lastProbePos = Vec3.ZERO;
   private long frameIndex;
   private boolean preparedThisFrame;
   private boolean closed;
   private final int[] lastStats = new int[25];
   private boolean hasStats;

   private DistantGpuCuller(VulkanDevice device) {
      this.device = device;
      this.hizPipelines = new HiZPyramid.Pipelines(device);
      this.phase1Pipeline = new ComputePipeline(
         device,
         "uranium_distant_cull_p1.comp",
         "#version 460\nlayout(local_size_x = 64) in;\nstruct PieceData {\n\tvec4 minPosAndFirst;\n\tvec4 maxPosAndMeta;\n\tivec4 tileAndStarts0;\n\tivec4 startsA;\n\tivec4 startsB;\n};\n\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tvec4 planes[6];\n\tvec4 cameraDelta;\n\tvec4 camMoveAndPlain;\n\tvec4 aheadAndFlags;\n\tivec4 realInfo;\n\tivec4 hizInfo;\n\tivec4 prevHizInfo;\n\tuvec4 bucketBase[4];\n\tuvec4 bucketCap[4];\n};\n\nlayout(std430, binding = 1) readonly buffer Pieces {\n\tPieceData pieces[];\n};\n\nlayout(std430, binding = 2) readonly buffer RealDrawn {\n\tuint realDrawn[];\n};\n\nlayout(std430, binding = 3) buffer Commands {\n\tDrawCmd commands[];\n};\n\nlayout(std430, binding = 4) buffer Counts {\n\tuint counts[];\n};\n\nlayout(std430, binding = 5) buffer RetestList {\n\tuint retestIndices[];\n};\n\nuint getBucketBase(uint b) {\n\treturn bucketBase[b >> 2u][b & 3u];\n}\n\nuint getBucketCap(uint b) {\n\treturn bucketCap[b >> 2u][b & 3u];\n}\n\nvoid emitDraw(uint bucket, uint firstQuad, uint quadCount) {\n\tuint slot = atomicAdd(counts[bucket], 1u);\n\tif ((floatBitsToUint(aheadAndFlags.w) & 8u) != 0u) {\n\t\tatomicAdd(counts[24], quadCount);\n\t}\n\tuint cap = getBucketCap(bucket);\n\tif (slot < cap) {\n\t\tuint idx = getBucketBase(bucket) + slot;\n\t\tcommands[idx].indexCount = quadCount * 6u;\n\t\tcommands[idx].instanceCount = 1u;\n\t\tcommands[idx].firstIndex = 0u;\n\t\tcommands[idx].vertexOffset = int(firstQuad * 4u);\n\t\tcommands[idx].firstInstance = 0u;\n\t}\n}\n\nint realCovers(int tileX, int tileZ, int level, int around) {\n\tint size = 2 << level;\n\tint fromX = tileX * size - around;\n\tint fromZ = tileZ * size - around;\n\tint toX = (tileX + 1) * size + around;\n\tint toZ = (tileZ + 1) * size + around;\n\tint cx = realInfo.x;\n\tint cz = realInfo.y;\n\tint reach = realInfo.z;\n\tint minX = max(fromX, cx - reach);\n\tint maxX = min(toX, cx + reach + 1);\n\tint minZ = max(fromZ, cz - reach);\n\tint maxZ = min(toZ, cz + reach + 1);\n\tif (minX >= maxX || minZ >= maxZ) {\n\t\treturn 0;\n\t}\n\tbool inside = (fromX >= cx - reach) && (fromZ >= cz - reach) && (toX <= cx + reach + 1) && (toZ <= cz + reach + 1);\n\tbool some = false;\n\tbool all = inside;\n\tfor (int z = minZ; z < maxZ; z++) {\n\t\tint row = (z & 127) * 128;\n\t\tfor (int x = minX; x < maxX; x++) {\n\t\t\tuint here = realDrawn[row + (x & 127)];\n\t\t\tsome = some || (here != 0u);\n\t\t\tall = all && (here == 0xFFFFFFFFu);\n\t\t\tif (some && !all) {\n\t\t\t\treturn 1;\n\t\t\t}\n\t\t}\n\t}\n\treturn some ? (all ? 2 : 1) : 0;\n}\n\n// Conservative anisotropic Reversed-Z Hi-Z test: avoids square-mip sky leakage on wide/flat horizon tiles.\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n\nvoid emitPiece(PieceData piece, vec3 bMin, vec3 bMax, float nearXZ, int covers, bool isFar, bool banded) {\n\tuint firstQuad = floatBitsToUint(piece.minPosAndFirst.w);\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tbool hasSeams = (meta & 32u) != 0u;\n\tbool seamNeeded = (covers == 1) || (!isFar && hasSeams && realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 1) > 0);\n\n\tuint opaqueBucket;\n\tif (covers != 0 || (meta & 128u) != 0u || (meta & 256u) != 0u || (meta & 64u) != 0u && nearXZ < 0.15 * camMoveAndPlain.w) {\n\t\topaqueBucket = banded ? 4u : 14u;\n\t} else {\n\t\tbool useFar = false;\n\t\tif (isFar) {\n\t\t\tvec3 ahead = aheadAndFlags.xyz;\n\t\t\tfloat depth = min(ahead.x * bMin.x, ahead.x * bMax.x) + min(ahead.y * bMin.y, ahead.y * bMax.y) + min(ahead.z * bMin.z, ahead.z * bMax.z);\n\t\t\tuseFar = depth > camMoveAndPlain.w;\n\t\t}\n\t\tif (!banded) {\n\t\t\topaqueBucket = useFar ? 15u : 13u;\n\t\t} else if (useFar) {\n\t\t\tfloat ratio = max(nearXZ / max(camMoveAndPlain.w, 1.0), 1.0);\n\t\t\tuint farBand = clamp(uint(floor(log2(ratio) * 2.0)), 0u, 5u);\n\t\t\topaqueBucket = 5u + farBand;\n\t\t} else {\n\t\t\tuint plainBand = clamp(uint(floor(4.0 * nearXZ / max(camMoveAndPlain.w, 1.0))), 0u, 3u);\n\t\t\topaqueBucket = plainBand;\n\t\t}\n\t}\n\n\tint starts[9];\n\tstarts[0] = piece.tileAndStarts0.z;\n\tstarts[1] = piece.tileAndStarts0.w;\n\tstarts[2] = piece.startsA.x;\n\tstarts[3] = piece.startsA.y;\n\tstarts[4] = piece.startsA.z;\n\tstarts[5] = piece.startsA.w;\n\tstarts[6] = piece.startsB.x;\n\tstarts[7] = piece.startsB.y;\n\tstarts[8] = piece.startsB.z;\n\n\tint runStart = -1;\n\tfor (int dir = 0; dir <= 7; dir++) {\n\t\tbool seen = false;\n\t\tif (dir == 0) seen = bMax.z > 0.0;\n\t\telse if (dir == 1) seen = bMax.x > 0.0;\n\t\telse if (dir == 2) seen = bMin.y < 0.0;\n\t\telse if (dir == 3) seen = bMin.x < 0.0;\n\t\telse if (dir == 4) seen = bMin.z < 0.0;\n\t\telse if (dir == 5) seen = bMax.y > 0.0;\n\t\telse if (dir == 6) seen = seamNeeded;\n\t\tif (seen && runStart < 0) {\n\t\t\trunStart = starts[dir];\n\t\t} else if (!seen && runStart >= 0) {\n\t\t\tint qCount = starts[dir] - runStart;\n\t\t\tif (qCount > 0) {\n\t\t\t\temitDraw(opaqueBucket, firstQuad + uint(runStart), uint(qCount));\n\t\t\t}\n\t\t\trunStart = -1;\n\t\t}\n\t}\n\n\tif (bMin.y < 0.0) {\n\t\tint wCount = starts[8] - starts[7];\n\t\tif (wCount > 0) {\n\t\t\temitDraw(covers == 0 && (meta & 128u) == 0u ? 11u : 12u, firstQuad + uint(starts[7]), uint(wCount));\n\t\t}\n\t}\n}\nlayout(set = 0, binding = 6) uniform sampler2D prevHiZ;\n\nvoid main() {\n\tuint idx = gl_GlobalInvocationID.x;\n\tif (idx >= uint(realInfo.w)) {\n\t\treturn;\n\t}\n\n\tPieceData piece = pieces[idx];\n\tif (piece.startsB.z <= 0) {\n\t\treturn;\n\t}\n\n\tvec3 bMin = piece.minPosAndFirst.xyz - cameraDelta.xyz;\n\tvec3 bMax = piece.maxPosAndMeta.xyz - cameraDelta.xyz;\n\n\t// 1. Conservative 6-plane frustum test\n\tvec3 center = 0.5 * (bMin + bMax);\n\tfloat eps = 0.5 + 1.0e-5 * length(center);\n\tfor (int i = 0; i < 6; i++) {\n\t\tvec4 p = planes[i];\n\t\tvec3 pv = vec3(p.x > 0.0 ? bMax.x : bMin.x, p.y > 0.0 ? bMax.y : bMin.y, p.z > 0.0 ? bMax.z : bMin.z);\n\t\tif (dot(p.xyz, pv) + p.w < -eps) {\n\t\t\tatomicAdd(counts[20], 1u);\n\t\t\treturn;\n\t\t}\n\t}\n\n\t// 2. Real chunk coverage (exact match to RealChunks.covers)\n\tfloat nearXZ = length(vec2(max(0.0, max(bMin.x, -bMax.x)), max(0.0, max(bMin.z, -bMax.z))));\n\tbool isFar = nearXZ > cameraDelta.w;\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tint covers = isFar ? 0 : realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 0);\n\tif (covers == 2) {\n\t\tatomicAdd(counts[21], 1u);\n\t\treturn;\n\t}\n\n\t// 3. Previous-frame full-depth Hi-Z occlusion test (when active).\n\tuint flags = floatBitsToUint(aheadAndFlags.w);\n\tif ((flags & 3u) == 3u) {\n\t\tif (isOccludedByHiZ(bMin, bMax, prevViewProj, camMoveAndPlain.xyz, prevHiZ, hizInfo.w, prevHizInfo.x, prevHizInfo.y, true)) {\n\t\t\tuint rSlot = atomicAdd(counts[16], 1u);\n\t\t\tif (rSlot < uint(prevHizInfo.z)) {\n\t\t\t\tretestIndices[rSlot] = idx;\n\t\t\t\treturn;\n\t\t\t}\n\t\t}\n\t}\n\n\tatomicAdd(counts[22], 1u);\n\temitPiece(piece, bMin, bMax, nearXZ, covers, isFar, true);\n}\n",
         new ComputePipeline.Binding[]{
            new ComputePipeline.Binding(0, 7),
            new ComputePipeline.Binding(1, 7),
            new ComputePipeline.Binding(2, 7),
            new ComputePipeline.Binding(3, 7),
            new ComputePipeline.Binding(4, 7),
            new ComputePipeline.Binding(5, 7),
            new ComputePipeline.Binding(6, 1)
         },
         0,
         2
      );
      this.prepareRetestPipeline = new ComputePipeline(
         device,
         "uranium_distant_prepare.comp",
         "#version 460\nlayout(local_size_x = 1) in;\nlayout(std430, binding = 0) buffer Counts {\n\tuint counts[];\n};\nlayout(push_constant) uniform Push {\n\tuint maxRetest;\n};\n\nvoid main() {\n\tuint r = min(counts[16], maxRetest);\n\tcounts[17] = (r + 63u) >> 6u;\n\tcounts[18] = 1u;\n\tcounts[19] = 1u;\n}\n",
         new ComputePipeline.Binding[]{new ComputePipeline.Binding(0, 7)},
         4,
         1
      );
      this.phase2Pipeline = new ComputePipeline(
         device,
         "uranium_distant_cull_p2.comp",
         "#version 460\nlayout(local_size_x = 64) in;\nstruct PieceData {\n\tvec4 minPosAndFirst;\n\tvec4 maxPosAndMeta;\n\tivec4 tileAndStarts0;\n\tivec4 startsA;\n\tivec4 startsB;\n};\n\nstruct DrawCmd {\n\tuint indexCount;\n\tuint instanceCount;\n\tuint firstIndex;\n\tint vertexOffset;\n\tuint firstInstance;\n};\n\nlayout(std430, binding = 0) readonly buffer FrameData {\n\tmat4 viewProj;\n\tmat4 prevViewProj;\n\tvec4 planes[6];\n\tvec4 cameraDelta;\n\tvec4 camMoveAndPlain;\n\tvec4 aheadAndFlags;\n\tivec4 realInfo;\n\tivec4 hizInfo;\n\tivec4 prevHizInfo;\n\tuvec4 bucketBase[4];\n\tuvec4 bucketCap[4];\n};\n\nlayout(std430, binding = 1) readonly buffer Pieces {\n\tPieceData pieces[];\n};\n\nlayout(std430, binding = 2) readonly buffer RealDrawn {\n\tuint realDrawn[];\n};\n\nlayout(std430, binding = 3) buffer Commands {\n\tDrawCmd commands[];\n};\n\nlayout(std430, binding = 4) buffer Counts {\n\tuint counts[];\n};\n\nlayout(std430, binding = 5) buffer RetestList {\n\tuint retestIndices[];\n};\n\nuint getBucketBase(uint b) {\n\treturn bucketBase[b >> 2u][b & 3u];\n}\n\nuint getBucketCap(uint b) {\n\treturn bucketCap[b >> 2u][b & 3u];\n}\n\nvoid emitDraw(uint bucket, uint firstQuad, uint quadCount) {\n\tuint slot = atomicAdd(counts[bucket], 1u);\n\tif ((floatBitsToUint(aheadAndFlags.w) & 8u) != 0u) {\n\t\tatomicAdd(counts[24], quadCount);\n\t}\n\tuint cap = getBucketCap(bucket);\n\tif (slot < cap) {\n\t\tuint idx = getBucketBase(bucket) + slot;\n\t\tcommands[idx].indexCount = quadCount * 6u;\n\t\tcommands[idx].instanceCount = 1u;\n\t\tcommands[idx].firstIndex = 0u;\n\t\tcommands[idx].vertexOffset = int(firstQuad * 4u);\n\t\tcommands[idx].firstInstance = 0u;\n\t}\n}\n\nint realCovers(int tileX, int tileZ, int level, int around) {\n\tint size = 2 << level;\n\tint fromX = tileX * size - around;\n\tint fromZ = tileZ * size - around;\n\tint toX = (tileX + 1) * size + around;\n\tint toZ = (tileZ + 1) * size + around;\n\tint cx = realInfo.x;\n\tint cz = realInfo.y;\n\tint reach = realInfo.z;\n\tint minX = max(fromX, cx - reach);\n\tint maxX = min(toX, cx + reach + 1);\n\tint minZ = max(fromZ, cz - reach);\n\tint maxZ = min(toZ, cz + reach + 1);\n\tif (minX >= maxX || minZ >= maxZ) {\n\t\treturn 0;\n\t}\n\tbool inside = (fromX >= cx - reach) && (fromZ >= cz - reach) && (toX <= cx + reach + 1) && (toZ <= cz + reach + 1);\n\tbool some = false;\n\tbool all = inside;\n\tfor (int z = minZ; z < maxZ; z++) {\n\t\tint row = (z & 127) * 128;\n\t\tfor (int x = minX; x < maxX; x++) {\n\t\t\tuint here = realDrawn[row + (x & 127)];\n\t\t\tsome = some || (here != 0u);\n\t\t\tall = all && (here == 0xFFFFFFFFu);\n\t\t\tif (some && !all) {\n\t\t\t\treturn 1;\n\t\t\t}\n\t\t}\n\t}\n\treturn some ? (all ? 2 : 1) : 0;\n}\n\n// Conservative anisotropic Reversed-Z Hi-Z test: avoids square-mip sky leakage on wide/flat horizon tiles.\nbool isOccludedByHiZ(vec3 bMin, vec3 bMax, mat4 vp, vec3 offset, sampler2D hizTex, int hizW, int hizH, int hizMips, bool requireFullyInside) {\n\tvec3 p0 = bMin + offset;\n\tvec3 p1 = bMax + offset;\n\tfloat uMin = 1e30;\n\tfloat uMax = -1e30;\n\tfloat vMin = 1e30;\n\tfloat vMax = -1e30;\n\tfloat zMax = 0.0;\n\tfor (int i = 0; i < 8; i++) {\n\t\tvec3 corner = vec3(\n\t\t\t(i & 1) != 0 ? p1.x : p0.x,\n\t\t\t(i & 2) != 0 ? p1.y : p0.y,\n\t\t\t(i & 4) != 0 ? p1.z : p0.z\n\t\t);\n\t\tvec4 clip = vp * vec4(corner, 1.0);\n\t\tif (clip.w <= 0.001) {\n\t\t\treturn false;\n\t\t}\n\t\tvec3 ndc = clip.xyz / clip.w;\n\t\tfloat u = ndc.x * 0.5 + 0.5;\n\t\tfloat v = ndc.y * 0.5 + 0.5;\n\t\tuMin = min(uMin, u);\n\t\tuMax = max(uMax, u);\n\t\tvMin = min(vMin, v);\n\t\tvMax = max(vMax, v);\n\t\tzMax = max(zMax, ndc.z);\n\t}\n\tif (requireFullyInside) {\n\t\tif (uMin < 0.0 || uMax > 1.0 || vMin < 0.0 || vMax > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t} else {\n\t\tif (uMax < 0.0 || uMin > 1.0 || vMax < 0.0 || vMin > 1.0) {\n\t\t\treturn false;\n\t\t}\n\t}\n\tfloat padU = 1.0 / float(hizW);\n\tfloat padV = 1.0 / float(hizH);\n\tuMin = clamp(uMin - padU, 0.0, 1.0);\n\tuMax = clamp(uMax + padU, 0.0, 1.0);\n\tvMin = clamp(vMin - padV, 0.0, 1.0);\n\tvMax = clamp(vMax + padV, 0.0, 1.0);\n\n\tfloat spanX = max((uMax - uMin) * float(hizW), 1.0);\n\tfloat spanY = max((vMax - vMin) * float(hizH), 1.0);\n\tfloat shortSpan = min(spanX, spanY);\n\tfloat longSpan = max(spanX, spanY);\n\tint mipShort = int(ceil(log2(shortSpan)));\n\tint mipLong = int(ceil(log2(max(longSpan * 0.125, 1.0))));\n\tint mip = clamp(max(mipShort, mipLong), 0, hizMips - 1);\n\n\tint mw = max(1, hizW >> mip);\n\tint mh = max(1, hizH >> mip);\n\tint ix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\tint ix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\tint iy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\tint iy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\twhile ((ix1 - ix0 >= 8 || iy1 - iy0 >= 8) && mip + 1 < hizMips) {\n\t\tmip++;\n\t\tmw = max(1, hizW >> mip);\n\t\tmh = max(1, hizH >> mip);\n\t\tix0 = clamp(int(floor(uMin * float(mw))), 0, mw - 1);\n\t\tix1 = clamp(int(floor(uMax * float(mw))), 0, mw - 1);\n\t\tiy0 = clamp(int(floor(vMin * float(mh))), 0, mh - 1);\n\t\tiy1 = clamp(int(floor(vMax * float(mh))), 0, mh - 1);\n\t}\n\n\tfloat minDepth = 1.0;\n\tfor (int y = iy0; y <= iy1; y++) {\n\t\tfor (int x = ix0; x <= ix1; x++) {\n\t\t\tfloat d = texelFetch(hizTex, ivec2(x, y), mip).r;\n\t\t\tminDepth = min(minDepth, d);\n\t\t}\n\t}\n\treturn zMax < minDepth;\n}\n\nvoid emitPiece(PieceData piece, vec3 bMin, vec3 bMax, float nearXZ, int covers, bool isFar, bool banded) {\n\tuint firstQuad = floatBitsToUint(piece.minPosAndFirst.w);\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tbool hasSeams = (meta & 32u) != 0u;\n\tbool seamNeeded = (covers == 1) || (!isFar && hasSeams && realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 1) > 0);\n\n\tuint opaqueBucket;\n\tif (covers != 0 || (meta & 128u) != 0u || (meta & 256u) != 0u || (meta & 64u) != 0u && nearXZ < 0.15 * camMoveAndPlain.w) {\n\t\topaqueBucket = banded ? 4u : 14u;\n\t} else {\n\t\tbool useFar = false;\n\t\tif (isFar) {\n\t\t\tvec3 ahead = aheadAndFlags.xyz;\n\t\t\tfloat depth = min(ahead.x * bMin.x, ahead.x * bMax.x) + min(ahead.y * bMin.y, ahead.y * bMax.y) + min(ahead.z * bMin.z, ahead.z * bMax.z);\n\t\t\tuseFar = depth > camMoveAndPlain.w;\n\t\t}\n\t\tif (!banded) {\n\t\t\topaqueBucket = useFar ? 15u : 13u;\n\t\t} else if (useFar) {\n\t\t\tfloat ratio = max(nearXZ / max(camMoveAndPlain.w, 1.0), 1.0);\n\t\t\tuint farBand = clamp(uint(floor(log2(ratio) * 2.0)), 0u, 5u);\n\t\t\topaqueBucket = 5u + farBand;\n\t\t} else {\n\t\t\tuint plainBand = clamp(uint(floor(4.0 * nearXZ / max(camMoveAndPlain.w, 1.0))), 0u, 3u);\n\t\t\topaqueBucket = plainBand;\n\t\t}\n\t}\n\n\tint starts[9];\n\tstarts[0] = piece.tileAndStarts0.z;\n\tstarts[1] = piece.tileAndStarts0.w;\n\tstarts[2] = piece.startsA.x;\n\tstarts[3] = piece.startsA.y;\n\tstarts[4] = piece.startsA.z;\n\tstarts[5] = piece.startsA.w;\n\tstarts[6] = piece.startsB.x;\n\tstarts[7] = piece.startsB.y;\n\tstarts[8] = piece.startsB.z;\n\n\tint runStart = -1;\n\tfor (int dir = 0; dir <= 7; dir++) {\n\t\tbool seen = false;\n\t\tif (dir == 0) seen = bMax.z > 0.0;\n\t\telse if (dir == 1) seen = bMax.x > 0.0;\n\t\telse if (dir == 2) seen = bMin.y < 0.0;\n\t\telse if (dir == 3) seen = bMin.x < 0.0;\n\t\telse if (dir == 4) seen = bMin.z < 0.0;\n\t\telse if (dir == 5) seen = bMax.y > 0.0;\n\t\telse if (dir == 6) seen = seamNeeded;\n\t\tif (seen && runStart < 0) {\n\t\t\trunStart = starts[dir];\n\t\t} else if (!seen && runStart >= 0) {\n\t\t\tint qCount = starts[dir] - runStart;\n\t\t\tif (qCount > 0) {\n\t\t\t\temitDraw(opaqueBucket, firstQuad + uint(runStart), uint(qCount));\n\t\t\t}\n\t\t\trunStart = -1;\n\t\t}\n\t}\n\n\tif (bMin.y < 0.0) {\n\t\tint wCount = starts[8] - starts[7];\n\t\tif (wCount > 0) {\n\t\t\temitDraw(covers == 0 && (meta & 128u) == 0u ? 11u : 12u, firstQuad + uint(starts[7]), uint(wCount));\n\t\t}\n\t}\n}\nlayout(set = 0, binding = 6) uniform sampler2D currentHiZ;\n\nvoid main() {\n\tuint tid = gl_GlobalInvocationID.x;\n\tuint total = min(counts[16], uint(prevHizInfo.z));\n\tif (tid >= total) {\n\t\treturn;\n\t}\n\n\tuint idx = retestIndices[tid];\n\tPieceData piece = pieces[idx];\n\tvec3 bMin = piece.minPosAndFirst.xyz - cameraDelta.xyz;\n\tvec3 bMax = piece.maxPosAndMeta.xyz - cameraDelta.xyz;\n\n\tif (isOccludedByHiZ(bMin, bMax, viewProj, vec3(0.0), currentHiZ, hizInfo.x, hizInfo.y, hizInfo.z, false)) {\n\t\treturn;\n\t}\n\n\tfloat nearXZ = length(vec2(max(0.0, max(bMin.x, -bMax.x)), max(0.0, max(bMin.z, -bMax.z))));\n\tbool isFar = nearXZ > cameraDelta.w;\n\tuint meta = floatBitsToUint(piece.maxPosAndMeta.w);\n\tint level = int(meta & 31u);\n\tint covers = isFar ? 0 : realCovers(piece.tileAndStarts0.x, piece.tileAndStarts0.y, level, 0);\n\tif (covers == 2) {\n\t\treturn;\n\t}\n\n\tatomicAdd(counts[23], 1u);\n\temitPiece(piece, bMin, bMax, nearXZ, covers, isFar, false);\n}\n",
         new ComputePipeline.Binding[]{
            new ComputePipeline.Binding(0, 7),
            new ComputePipeline.Binding(1, 7),
            new ComputePipeline.Binding(2, 7),
            new ComputePipeline.Binding(3, 7),
            new ComputePipeline.Binding(4, 7),
            new ComputePipeline.Binding(5, 7),
            new ComputePipeline.Binding(6, 1)
         },
         0,
         2
      );
      this.timer = new ComputeTimer(device, 3);
      this.list = LandList.tryCreate(device);
      this.frameBuffer = StorageBuffer.hostVisible(device, 2048L, "Uranium Distant FrameData");
      this.realBuffer = StorageBuffer.hostVisible(device, 262144L, "Uranium Distant RealDrawn");
      this.countsBuffer = StorageBuffer.deviceLocal(device, 112L, "Uranium Distant DrawCounts");
      this.statsBuffer = StorageBuffer.hostReadback(device, 512L, "Uranium Distant Stats");
      MemoryStack stack = MemoryStack.stackPush();

      try {
         this.prepDescriptorSet = this.prepareRetestPipeline.allocateDescriptorSet(0, stack);
         Buffer pWrites = VkWriteDescriptorSet.calloc(1, stack);
         ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)pWrites.get(0), stack, this.prepDescriptorSet, 0, this.countsBuffer.vkBuffer(), 0L, 112L);
         this.prepareRetestPipeline.updateDescriptorSets(pWrites);
      } catch (Throwable var6) {
         if (stack != null) {
            try {
               stack.close();
            } catch (Throwable var5) {
               var6.addSuppressed(var5);
            }
         }

         throw var6;
      }

      if (stack != null) {
         stack.close();
      }

      Uranium.LOGGER.info("Vulkan GPU Front-to-Back Banded Anisotropic Hi-Z culling enabled for distant land (pyramid {}, count {}, {} barriers)",
         PYRAMID, VulkanAccess.DRAW_COUNT, VulkanAccess.FULL_BARRIERS ? "full" : "usual");
      Marks.keep("The card picks the distant land: pyramid " + PYRAMID + ", count " + VulkanAccess.DRAW_COUNT + ", full barriers " + VulkanAccess.FULL_BARRIERS);
   }

   /**
    * Radeon RX 400 and 500 with AMD's own driver. An RX 580 on Windows loses its device here and doesn't without this class.
    * shortcut: by name, and only the RX 580 was seen, until the cause in the compute work is known. Mesa (RADV) is another driver.
    */
   static boolean stopsTheCard(String card) {
      return card.matches(".*Radeon.* RX [45][5-9]0\\b.*") && !card.contains("RADV");
   }

   static @Nullable DistantGpuCuller tryCreate() {
      if (!VulkanAccess.supportsIndirectCount()) {
         return null;
      }

      VulkanDevice device = VulkanAccess.device();
      if (device == null) {
         return null;
      }

      String card = RenderSystem.getDevice().getDeviceInfo().name();
      if (stopsTheCard(card) && !"true".equals(System.getProperty("uranium.vulkan.cull"))) {
         Uranium.LOGGER.info("The processor picks the distant land to draw, because this graphics card stopped when it did that itself: {}", card);
         return null;
      }

      try {
         return new DistantGpuCuller(device);
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("Could not initialize Vulkan GPU culling for distant land, falling back to CPU", e);
         return null;
      }
   }

   void prepareFrame(
      List<LandPiece> chosen,
      List<LandPiece> leaving,
      LandOrder order,
      boolean isChanging,
      long piecesVersion,
      RealChunks real,
      CameraRenderState camera,
      ClientLevel level,
      double allReal,
      double allPlain,
      LandMemory memory,
      LandMatrix matrix
   ) {
      this.preparedThisFrame = false;
      int count = Math.min(chosen.size(), order.size()) + leaving.size();
      this.pieceCount = count;
      if (count == 0) {
         this.invalidateHistory();
      } else {
         int slot = Math.floorMod(this.frameIndex, 4);
         if (this.frameIndex >= 4L) {
            long statAddr = this.statsBuffer.address() + slot * 128L;

            for (int i = 0; i < this.lastStats.length; i++) {
               this.lastStats[i] = MemoryUtil.memGetInt(statAddr + i * 4L);
            }

            this.hasStats = true;
            if (this.hizActive) {
               if (this.probeFrames > 0) {
                  this.probeFrames--;
               } else {
                  int hizCulled = this.lastStats[16];
                  int total = this.lastStats[22] + hizCulled;
                  if (total > 0 && hizCulled * 100 < total * 6) {
                     this.hizActive = false;
                     this.probeCooldown = 300;
                     this.lastProbePos = camera.pos;
                     this.invalidateHistory();
                  }
               }
            } else if (PYRAMID && (--this.probeCooldown <= 0 || camera.pos.distanceToSqr(this.lastProbePos) > 576.0)) {
               this.hizActive = true;
               this.probeFrames = 5;
               this.lastProbePos = camera.pos;
            }
         }

         this.ensureCommandBuffers(count);
         this.ensurePieceSlot(slot, chosen, leaving, order, count, piecesVersion, isChanging);
         ByteBuffer realDst = MemoryUtil.memByteBuffer(this.realBuffer.address() + slot * 65536L, 65536).order(ByteOrder.nativeOrder());
         realDst.asIntBuffer().put(real.drawn());
         Matrix4f proj = VulkanAccess.levelProjection(camera.projectionMatrix, new Matrix4f());
         Matrix4f mv = RenderSystem.getModelViewMatrixCopy();
         this.currViewProj.set(proj).mul(mv);
         this.currCamPos = camera.pos;
         double moveX = this.hasPrevFrame ? this.currCamPos.x - this.prevCamPos.x : 0.0;
         double moveY = this.hasPrevFrame ? this.currCamPos.y - this.prevCamPos.y : 0.0;
         double moveZ = this.hasPrevFrame ? this.currCamPos.z - this.prevCamPos.z : 0.0;
         if (this.hasPrevFrame && moveX * moveX + moveY * moveY + moveZ * moveZ > 4096.0) {
            this.invalidateHistory();
         }

         Minecraft minecraft = Minecraft.getInstance();
         RenderTarget mainTarget = minecraft.gameRenderer.mainRenderTarget();
         int targetW = Math.max(1, mainTarget != null ? mainTarget.width : minecraft.getWindow().getWidth());
         int targetH = Math.max(1, mainTarget != null ? mainTarget.height : minecraft.getWindow().getHeight());
         this.targetWidth = targetW;
         this.targetHeight = targetH;
         this.ensurePyramids(targetW, targetH);
         this.ensureDescriptorsForSlot(slot);
         HiZPyramid currHiZ = this.aIsPrev ? this.hiZB : this.hiZA;
         HiZPyramid prevHiZ = this.aIsPrev ? this.hiZA : this.hiZB;
         // The list hides more, single rectangles too, and needs neither of the pyramids.
         boolean listed = this.list != null && !LandList.resting && this.list.pays(count, this.listed, System.nanoTime());
         if (listed != this.listed) {
            LandList.tell(listed, count);
            this.listed = listed;
         }

         boolean usePrev = !this.listed && this.hizActive && this.hasPrevFrame && prevHiZ.isValid();
         this.phase1UsedPrev = usePrev;
         long frameOffset = slot * 512L;
         ByteBuffer fb = MemoryUtil.memByteBuffer(this.frameBuffer.address() + frameOffset, 512).order(ByteOrder.nativeOrder());
         this.currViewProj.get(0, fb);
         this.prevViewProj.get(64, fb);
         writeFrustumPlanes(this.currViewProj, fb, 128);
         fb.putFloat(224, (float)(this.currCamPos.x - this.uploadOriginX));
         fb.putFloat(228, (float)this.currCamPos.y);
         fb.putFloat(232, (float)(this.currCamPos.z - this.uploadOriginZ));
         fb.putFloat(236, (float)allReal);
         fb.putFloat(240, (float)moveX);
         fb.putFloat(244, (float)moveY);
         fb.putFloat(248, (float)moveZ);
         fb.putFloat(252, (float)allPlain);
         Vector3f ahead = new Vector3f(0.0F, 0.0F, -1.0F).rotate(camera.orientation);
         boolean hiding = !level.getBlockState(BlockPos.containing(camera.pos)).isSolidRender();
         int flags = (usePrev ? 1 : 0) | (hiding ? 2 : 0) | (Overlay.showsLand() ? 8 : 0);
         fb.putFloat(256, ahead.x);
         fb.putFloat(260, ahead.y);
         fb.putFloat(264, ahead.z);
         fb.putInt(268, flags);
         fb.putInt(272, SectionPos.blockToSectionCoord(camera.pos.x));
         fb.putInt(276, SectionPos.blockToSectionCoord(camera.pos.z));
         fb.putInt(280, real.reach());
         fb.putInt(284, count);
         fb.putInt(288, currHiZ.width());
         fb.putInt(292, currHiZ.height());
         fb.putInt(296, currHiZ.mipLevels());
         fb.putInt(300, prevHiZ.width());
         fb.putInt(304, prevHiZ.height());
         fb.putInt(308, prevHiZ.mipLevels());
         fb.putInt(312, this.commandCapacity);
         fb.putInt(316, 0);

         for (int i = 0; i < 16; i++) {
            fb.putInt(320 + i * 4, this.bucketBases[i]);
            fb.putInt(384 + i * 4, this.bucketCaps[i]);
         }

         if (this.listed) {
            try {
               this.prepareList(slot, chosen, leaving, piecesVersion, real, allReal, allPlain, ahead, memory, matrix, fb, prevHiZ);
               this.preparedThisFrame = true;
               return;
            } catch (RuntimeException e) {
               // Most likely there is no memory for it. This frame goes on without it, and so do all others.
               Uranium.LOGGER.warn("The dense list of distant land failed, drawing it as before", e);
               LandList failed = this.list;
               this.list = null;
               this.listed = false;

               try {
                  failed.close();
               } catch (RuntimeException left) {
                  Uranium.LOGGER.warn("Not all of its memory could be given back", left);
               }
            }
         }

         this.timer.nextFrame();
         if (this.hizActive) {
            this.hizPipelines.beginFrame(this.frameIndex);
         }

         long cntBuf = this.countsBuffer.vkBuffer();
         long set1 = this.phase1Sets[slot * 2 + (this.aIsPrev ? 1 : 0)];
         long prepSet = this.prepDescriptorSet;
         boolean copyStats = !this.hizActive && Overlay.showsLand();
         VulkanAccess.submitCompute(this.device, "Distant land: what is in view", cmd -> {
            prevHiZ.ensureLayout(cmd);
            MemoryStack stack = MemoryStack.stackPush();

            try {
               if (VulkanAccess.FULL_BARRIERS) {
                  VulkanAccess.barrier(cmd, stack, 0L, 0L, 0L, 0L);
               }

               VK12.vkCmdFillBuffer(cmd, cntBuf, 0L, 112L, 0);
               if (!VulkanAccess.DRAW_COUNT) {
                  VK12.vkCmdFillBuffer(cmd, this.commandsBuffer.vkBuffer(), 0L, VK12.VK_WHOLE_SIZE, 0);
               }

               VulkanAccess.barrier(cmd, stack, EARLIER, 40112L, 2048L, 25769803776L);
               this.timer.begin(cmd, 0);
               this.phase1Pipeline.bind(cmd, stack, set1);
               ComputePipeline.dispatch1D(cmd, count, 64);
               this.timer.end(cmd, 0);
               if (usePrev) {
                  VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 2048L, 25769803776L);
                  this.prepareRetestPipeline.bind(cmd, stack, prepSet);
                  ByteBuffer push = stack.malloc(4);
                  push.putInt(0, this.commandCapacity);
                  this.prepareRetestPipeline.pushConstants(cmd, push);
                  VK12.vkCmdDispatch(cmd, 1, 1, 1);
               }

               if (copyStats) {
                  // Without a second look at the depth nobody else copies the numbers.
                  VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 4096L, 2048L);
                  VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack).srcOffset(0L).dstOffset(slot * 128L).size(112L);
                  VK12.vkCmdCopyBuffer(cmd, cntBuf, this.statsBuffer.vkBuffer(), copy);
               }

               // The second look writes the same buffers again.
               VulkanAccess.barrier(cmd, stack, 2048L, 17179869184L, 2050L, 25769803777L);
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
         this.preparedThisFrame = true;
      }
   }

   private void prepareList(
      int slot, List<LandPiece> chosen, List<LandPiece> leaving, long version, RealChunks real, double allReal, double allPlain, Vector3f ahead, LandMemory memory, LandMatrix matrix,
      ByteBuffer frame, HiZPyramid unused
   ) {
      if (version != this.chosenPagesVersion) {
         this.chosenPagesVersion = version;
         this.chosenPages = 0;

         for (LandPiece piece : chosen) {
            this.chosenPages += LandMemory.pages(piece.shape.count());
         }

         for (LandPiece piece : leaving) {
            this.chosenPages += LandMemory.pages(piece.shape.count());
         }
      }

      VulkanAccess.submitCompute(this.device, "Distant land: list cleared", cmd -> {
         // Only for the way without a list, if it is too short.
         unused.ensureLayout(cmd);
         try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanAccess.barrier(cmd, stack, EARLIER, 40112L, 4096L, 4096L);
            VK12.vkCmdFillBuffer(cmd, this.countsBuffer.vkBuffer(), 0L, 112L, 0);
            if (!VulkanAccess.DRAW_COUNT) {
               VK12.vkCmdFillBuffer(cmd, this.commandsBuffer.vkBuffer(), 0L, VK12.VK_WHOLE_SIZE, 0);
            }

            VulkanAccess.barrier(cmd, stack, 4096L, 4096L, 2050L, 25769803777L);
         }
      });
      this.list.prepare(
         this.pieceCount,
         this.chosenPages,
         memory.quads(),
         this.pieceBuffers[slot],
         this.realBuffer,
         slot * 65536L,
         65536L,
         new LandList.View(
            frame.slice(128, 96),
            frame.getFloat(224),
            frame.getFloat(228),
            frame.getFloat(232),
            (float)allReal,
            ahead.x,
            ahead.y,
            ahead.z,
            (float)allPlain,
            frame.getInt(272),
            frame.getInt(276),
            real.reach(),
            matrix,
            this.targetWidth,
            this.targetHeight
         )
      );
   }

   private void drawList(
      RenderPass pass, IndirectCountPass vkPass, @Nullable ImprovedFogTextures fog, DistantGpuCuller.PipelineBinder binder, GpuTextureView depthView, int width, int height
   ) {
      int slot = Math.floorMod(this.frameIndex, 4);
      long set = this.phase1Sets[slot * 2 + (this.aIsPrev ? 1 : 0)];
      LandPipelines.Kind[] first = {LandPipelines.Kind.HOLE, LandPipelines.Kind.PLAIN, LandPipelines.Kind.FAR};

      for (int i = 0; i < 3; i++) {
         if (binder.bind(pass, fog, first[i])) {
            this.list.draw(vkPass, i);
         }
      }

      boolean fits = this.list.fits(width, height);
      vkPass.uranium$suspendForCompute(cmd -> {
         try (MemoryStack stack = MemoryStack.stackPush()) {
            Marks.begin(this.device, cmd, "Distant land: list, second look");
            if (fits) {
               this.list.again(
                  cmd, this.pieceBuffers[slot], this.realBuffer, slot * 65536L, 65536L, VulkanAccess.vkImageView(depthView), this.hizPipelines.sampler()
               );
            }

            this.phase1Pipeline.bind(cmd, stack, set);
            if (fits) {
               this.list.dispatchOldWay(cmd);
            } else {
               // Drawn into another size than the one the list was made for.
               ComputePipeline.dispatch1D(cmd, this.pieceCount, 64);
            }

            Marks.end(this.device, cmd, "Distant land: list, second look");
            this.list.copyStats(cmd, stack);
            VulkanAccess.barrier(cmd, stack, 6144L, 17179873280L, 2L, 1L);
         }
      });
      this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.HOLE, 4);
      this.drawBucketRange(pass, vkPass, fog, binder, LandPipelines.Kind.PLAIN, 0, 4);
      this.drawBucketRange(pass, vkPass, fog, binder, LandPipelines.Kind.FAR, 5, 6);
      LandPipelines.Kind[] second = {
         LandPipelines.Kind.PLAIN,
         LandPipelines.Kind.FAR,
         LandPipelines.Kind.water(false),
         LandPipelines.Kind.water(true)
      };

      for (int i = fits ? 0 : 4; i < 4; i++) {
         if (binder.bind(pass, fog, second[i])) {
            this.list.draw(vkPass, 3 + i);
         }
      }

      this.drawBucket(pass, vkPass, fog, binder, second[2], 11);
      this.drawBucket(pass, vkPass, fog, binder, second[3], 12);
      this.frameIndex++;
   }

   private void ensureDescriptorsForSlot(int slot) {
      if (this.slotDescEpoch[slot] != this.descriptorEpoch) {
         long frameOffset = slot * 512L;
         long realOffset = slot * 65536L;
         long pieceBuf = this.pieceBuffers[slot].vkBuffer();
         long cmdBuf = this.commandsBuffer.vkBuffer();
         long cntBuf = this.countsBuffer.vkBuffer();
         long retBuf = this.retestBuffer.vkBuffer();
         long viewA = this.hiZA.fullView();
         long viewB = this.hiZB.fullView();
         this.phase1Pipeline.resetSlot(slot);
         this.phase2Pipeline.resetSlot(slot);
         MemoryStack stack = MemoryStack.stackPush();

         try {
            for (int phase = 0; phase < 2; phase++) {
               long prevView = phase == 1 ? viewA : viewB;
               long currView = phase == 1 ? viewB : viewA;
               long s1 = this.phase1Pipeline.allocateDescriptorSet(slot, stack);
               Buffer w1 = VkWriteDescriptorSet.calloc(7, stack);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(0), stack, s1, 0, this.frameBuffer.vkBuffer(), frameOffset, 512L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(1), stack, s1, 1, pieceBuf, 0L, -1L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(2), stack, s1, 2, this.realBuffer.vkBuffer(), realOffset, 65536L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(3), stack, s1, 3, cmdBuf, 0L, -1L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(4), stack, s1, 4, cntBuf, 0L, 112L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w1.get(5), stack, s1, 5, retBuf, 0L, -1L);
               ComputePipeline.writeCombinedImageSampler((VkWriteDescriptorSet)w1.get(6), stack, s1, 6, this.hizPipelines.sampler(), prevView);
               this.phase1Pipeline.updateDescriptorSets(w1);
               this.phase1Sets[slot * 2 + phase] = s1;
               long s2 = this.phase2Pipeline.allocateDescriptorSet(slot, stack);
               Buffer w2 = VkWriteDescriptorSet.calloc(7, stack);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(0), stack, s2, 0, this.frameBuffer.vkBuffer(), frameOffset, 512L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(1), stack, s2, 1, pieceBuf, 0L, -1L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(2), stack, s2, 2, this.realBuffer.vkBuffer(), realOffset, 65536L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(3), stack, s2, 3, cmdBuf, 0L, -1L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(4), stack, s2, 4, cntBuf, 0L, 112L);
               ComputePipeline.writeStorageBuffer((VkWriteDescriptorSet)w2.get(5), stack, s2, 5, retBuf, 0L, -1L);
               ComputePipeline.writeCombinedImageSampler((VkWriteDescriptorSet)w2.get(6), stack, s2, 6, this.hizPipelines.sampler(), currView);
               this.phase2Pipeline.updateDescriptorSets(w2);
               this.phase2Sets[slot * 2 + phase] = s2;
            }
         } catch (Throwable var31) {
            if (stack != null) {
               try {
                  stack.close();
               } catch (Throwable var30) {
                  var31.addSuppressed(var30);
               }
            }

            throw var31;
         }

         if (stack != null) {
            stack.close();
         }

         this.slotDescEpoch[slot] = this.descriptorEpoch;
      }
   }

   private void ensureCommandBuffers(int count) {
      if (count > this.commandCapacity || this.commandsBuffer == null || this.retestBuffer == null) {
         int cap = Math.max(4096, count + count / 2);
         this.commandCapacity = cap;

         for (int i = 0; i < 4; i++) {
            this.bucketCaps[0 + i] = cap;
         }

         this.bucketCaps[4] = Math.max(2048, cap);

         for (int i = 0; i < 5; i++) {
            this.bucketCaps[5 + i] = cap;
         }

         this.bucketCaps[10] = cap * 3;
         this.bucketCaps[11] = cap;
         this.bucketCaps[12] = Math.max(1024, cap / 2);
         this.bucketCaps[13] = cap * 2;
         this.bucketCaps[14] = Math.max(1024, cap / 2);
         this.bucketCaps[15] = cap * 2;
         int total = 0;

         for (int i = 0; i < 16; i++) {
            this.bucketBases[i] = total;
            total += this.bucketCaps[i];
         }

         if (this.commandsBuffer != null) {
            this.commandsBuffer.close();
         }

         if (this.retestBuffer != null) {
            this.retestBuffer.close();
         }

         this.commandsBuffer = StorageBuffer.deviceLocal(this.device, total * 20L, "Uranium Distant IndirectCmds");
         this.retestBuffer = StorageBuffer.deviceLocal(this.device, cap * 4L, "Uranium Distant RetestList");
         this.descriptorEpoch++;
      }
   }

   private void ensurePieceSlot(int slot, List<LandPiece> chosen, List<LandPiece> leaving, LandOrder order, int count, long piecesVersion, boolean isChanging) {
      if (this.pieceBuffers[slot] == null || count > this.pieceCapacity) {
         int newCap = Math.max(4096, Math.max(count + count / 2, this.pieceCapacity));
         if (newCap > this.pieceCapacity) {
            this.pieceCapacity = newCap;

            for (int i = 0; i < 4; i++) {
               if (this.pieceBuffers[i] != null) {
                  this.pieceBuffers[i].close();
                  this.pieceBuffers[i] = null;
               }

               this.pieceBufferVersions[i] = -1L;
            }
         }

         this.pieceBuffers[slot] = StorageBuffer.hostVisible(this.device, this.pieceCapacity * 80L, "Uranium Distant Pieces[" + slot + "]");
         this.pieceBufferVersions[slot] = -1L;
         this.slotDescEpoch[slot] = 0L;
      }

      if (this.pieceBufferVersions[slot] != piecesVersion) {
         // The place all numbers count from belongs to the order, which never changes without a new version.
         this.uploadOriginX = order.originX();
         this.uploadOriginZ = order.originZ();
         int ordered = count - leaving.size();
         IntBuffer rows = MemoryUtil.memIntBuffer(this.pieceBuffers[slot].address(), count * LandOrder.ROW);
         rows.put(0, order.table(), 0, ordered * LandOrder.ROW);
         if (isChanging) {
            for (int i = 0; i < ordered; i++) {
               if (chosen.get(order.piece[i]).isChanging) {
                  int at = i * LandOrder.ROW + 7;
                  rows.put(at, order.table()[at] | LandOrder.CHANGING);
               }
            }

            int[] row = new int[LandOrder.ROW];

            for (int i = 0; i < leaving.size(); i++) {
               order.write(leaving.get(i), row, 0);
               row[7] |= leaving.get(i).isChanging ? LandOrder.CHANGING : 0;
               rows.put((ordered + i) * LandOrder.ROW, row);
            }
         }

         this.pieceBufferVersions[slot] = piecesVersion;
      }
   }

   static void writeFrustumPlanes(Matrix4f m, ByteBuffer out, int offset) {
      float r0x = m.m00();
      float r0y = m.m10();
      float r0z = m.m20();
      float r0w = m.m30();
      float r1x = m.m01();
      float r1y = m.m11();
      float r1z = m.m21();
      float r1w = m.m31();
      float r2x = m.m02();
      float r2y = m.m12();
      float r2z = m.m22();
      float r2w = m.m32();
      float r3x = m.m03();
      float r3y = m.m13();
      float r3z = m.m23();
      float r3w = m.m33();
      putPlane(out, offset, r3x + r0x, r3y + r0y, r3z + r0z, r3w + r0w);
      putPlane(out, offset + 16, r3x - r0x, r3y - r0y, r3z - r0z, r3w - r0w);
      putPlane(out, offset + 32, r3x + r1x, r3y + r1y, r3z + r1z, r3w + r1w);
      putPlane(out, offset + 48, r3x - r1x, r3y - r1y, r3z - r1z, r3w - r1w);
      putPlane(out, offset + 64, r2x, r2y, r2z, r2w);
      putPlane(out, offset + 80, r3x - r2x, r3y - r2y, r3z - r2z, r3w - r2w);
   }

   private static void putPlane(ByteBuffer out, int offset, float a, float b, float c, float d) {
      float len = (float)Math.sqrt((double)a * a + (double)b * b + (double)c * c);
      float inv = len > 1.0E-8F ? 1.0F / len : 1.0F;
      out.putFloat(offset, a * inv);
      out.putFloat(offset + 4, b * inv);
      out.putFloat(offset + 8, c * inv);
      out.putFloat(offset + 12, d * inv);
   }

   void skipFrame() {
      this.preparedThisFrame = false;
      this.pieceCount = 0;
   }

   void draw(RenderPass pass, @Nullable ImprovedFogTextures fog, DistantGpuCuller.PipelineBinder binder) {
      if (this.preparedThisFrame && this.pieceCount != 0) {
         this.preparedThisFrame = false;
         IndirectCountPass vkPass = (IndirectCountPass)pass;
         GpuTextureView depthView = vkPass.uranium$depthAttachment();
         if (depthView != null) {
            int depthW = depthView.getWidth(0);
            int depthH = depthView.getHeight(0);
            if (this.listed) {
               this.drawList(pass, vkPass, fog, binder, depthView, depthW, depthH);
               return;
            }

            int slot = Math.floorMod(this.frameIndex, 4);
            HiZPyramid currHiZ = this.aIsPrev ? this.hiZB : this.hiZA;
            boolean canRunHiZ = this.hizActive && currHiZ != null && currHiZ.matches(depthW, depthH);
            if (this.hizActive && !canRunHiZ) {
               this.invalidateHistory();
            }

            long depthImageView = VulkanAccess.vkImageView(depthView);
            long cntBuf = this.countsBuffer.vkBuffer();
            long set2 = this.phase2Sets[slot * 2 + (this.aIsPrev ? 1 : 0)];
            boolean usePrev = this.phase1UsedPrev;
            this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.HOLE, 4);
            this.drawBucketRange(pass, vkPass, fog, binder, LandPipelines.Kind.PLAIN, 0, 4);
            this.drawBucketRange(pass, vkPass, fog, binder, LandPipelines.Kind.FAR, 5, 6);
            if (canRunHiZ) {
               vkPass.uranium$suspendForCompute(cmd -> {
                  MemoryStack stack = MemoryStack.stackPush();

                  try {
                     this.timer.begin(cmd, 1);
                     Marks.begin(this.device, cmd, "Distant land: depth pyramid");
                     currHiZ.build(cmd, this.hizPipelines, depthImageView, depthW, depthH);
                     Marks.end(this.device, cmd, "Distant land: depth pyramid");
                     this.timer.end(cmd, 1);
                     if (usePrev) {
                        this.timer.begin(cmd, 2);
                        this.phase2Pipeline.bind(cmd, stack, set2);
                        Marks.begin(this.device, cmd, "Distant land: second look");
                        VK12.vkCmdDispatchIndirect(cmd, cntBuf, 68L);
                        Marks.end(this.device, cmd, "Distant land: second look");
                        this.timer.end(cmd, 2);
                     }

                     VulkanAccess.barrier(cmd, stack, 6144L, 17179873280L, EARLIER, 2048L);
                     org.lwjgl.vulkan.VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack).srcOffset(0L).dstOffset(slot * 128L).size(112L);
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
               });
               if (usePrev) {
                  this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.HOLE, 14);
                  this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.PLAIN, 13);
                  this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.FAR, 15);
               }

               this.aIsPrev = !this.aIsPrev;
               this.prevViewProj.set(this.currViewProj);
               this.prevCamPos = this.currCamPos;
               this.hasPrevFrame = true;
            }

            this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.water(false), 11);
            this.drawBucket(pass, vkPass, fog, binder, LandPipelines.Kind.water(true), 12);
            this.frameIndex++;
         }
      } else {
         this.preparedThisFrame = false;
      }
   }

   private void drawBucket(
      RenderPass pass, IndirectCountPass vkPass, @Nullable ImprovedFogTextures fog, DistantGpuCuller.PipelineBinder binder, LandPipelines.Kind kind, int bucket
   ) {
      int cap = this.bucketCaps[bucket];
      if (cap > 0 && binder.bind(pass, fog, kind)) {
         vkPass.uranium$drawIndexedIndirectCount(this.commandsBuffer.vkBuffer(), this.bucketBases[bucket] * 20L, this.countsBuffer.vkBuffer(), bucket * 4L, cap);
      }
   }

   private void drawBucketRange(
      RenderPass pass,
      IndirectCountPass vkPass,
      @Nullable ImprovedFogTextures fog,
      DistantGpuCuller.PipelineBinder binder,
      LandPipelines.Kind kind,
      int firstBucket,
      int count
   ) {
      if (binder.bind(pass, fog, kind)) {
         long cmdBuf = this.commandsBuffer.vkBuffer();
         long cntBuf = this.countsBuffer.vkBuffer();

         for (int i = 0; i < count; i++) {
            int bucket = firstBucket + i;
            int cap = this.bucketCaps[bucket];
            if (cap > 0) {
               vkPass.uranium$drawIndexedIndirectCount(cmdBuf, this.bucketBases[bucket] * 20L, cntBuf, bucket * 4L, cap);
            }
         }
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

         this.hiZA = new HiZPyramid(this.device, width, height, "Uranium Distant HiZ A");
         this.hiZB = new HiZPyramid(this.device, width, height, "Uranium Distant HiZ B");
         this.hasPrevFrame = false;
         this.descriptorEpoch++;
      }
   }

   void invalidateHistory() {
      this.hasPrevFrame = false;
      if (this.hiZA != null) {
         this.hiZA.invalidate();
      }

      if (this.hiZB != null) {
         this.hiZB.invalidate();
      }
   }

   /** Rectangles in the picture some frames ago. The card only counts them while the numbers are shown. */
   int quads() {
      return this.listed ? this.list.quads() : this.hasStats ? this.lastStats[24] : 0;
   }

   String report() {
      if (this.listed) {
         return this.list.report();
      }

      if (!this.hasStats) {
         return "GPU Hi-Z culling active";
      }

      int p1Draws = this.lastStats[4];

      for (int i = 0; i < 4; i++) {
         p1Draws += this.lastStats[0 + i];
      }

      for (int i = 0; i < 6; i++) {
         p1Draws += this.lastStats[5 + i];
      }

      int p2Draws = this.lastStats[13] + this.lastStats[14] + this.lastStats[15];
      int water = this.lastStats[11] + this.lastStats[12];
      int hizCulled = this.lastStats[16];
      int frustumCulled = this.lastStats[20];
      int realCulled = this.lastStats[21];
      int p1Pieces = this.lastStats[22];
      int p2Rescued = this.lastStats[23];
      return String.format(
         Locale.ROOT,
         "GPU Hi-Z (%s): %d P1 + %d P2 + %d water draws (pieces: %d vis, %d hiz-culled [%d rescued], %d frustum, %d real), %.0f+%.0f+%.0f us compute",
         this.hizActive ? "active" : "open-air",
         p1Draws,
         p2Draws,
         water,
         p1Pieces,
         hizCulled,
         p2Rescued,
         frustumCulled,
         realCulled,
         this.timer.micros(0),
         this.timer.micros(1),
         this.timer.micros(2)
      );
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         this.hizPipelines.close();
         if (this.list != null) {
            this.list.close();
         }

         this.phase1Pipeline.close();
         this.prepareRetestPipeline.close();
         this.phase2Pipeline.close();
         this.timer.close();
         this.frameBuffer.close();
         this.realBuffer.close();
         this.countsBuffer.close();
         this.statsBuffer.close();

         for (int i = 0; i < 4; i++) {
            if (this.pieceBuffers[i] != null) {
               this.pieceBuffers[i].close();
               this.pieceBuffers[i] = null;
            }
         }

         if (this.commandsBuffer != null) {
            this.commandsBuffer.close();
         }

         if (this.retestBuffer != null) {
            this.retestBuffer.close();
         }

         if (this.hiZA != null) {
            this.hiZA.close();
         }

         if (this.hiZB != null) {
            this.hiZB.close();
         }
      }
   }

   @FunctionalInterface
   interface PipelineBinder {
      boolean bind(RenderPass var1, @Nullable ImprovedFogTextures var2, LandPipelines.Kind var3);
   }
}
