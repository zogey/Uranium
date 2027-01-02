package dev.uranium.client.terrain;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.Uranium;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.metal.MetalBoxPipeline;
import dev.uranium.client.vulkan.BoxPipeline;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import dev.uranium.client.vulkan.VulkanFeatures;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayerGroup;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.DrawIndirect;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.GpuMultiDrawIndexedIndirect;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * terrain.seen_boxes: draws the sections first that were in sight a few frames ago. The boxes of all others are held against that depth, and a box that
 * shows switches on what is inside, in the same frame. What was in sight is only a guess that saves work: a wrong one never changes the picture.
 */
public final class SeenBoxes {
   public static final boolean ON = UraniumMixinPlugin.states().isOn("terrain.seen_boxes");
   /** Below this many hidden sections the break in the pass costs more than drawing them. */
   private static final int FEW = 64;
   /** One of so many sections in sight is asked again in each frame. */
   private static final int TURNS = 8;
   /** Models may stand out of their section by a block, and plants stand a quarter beside their place. */
   private static final float AROUND = 1.25F;
   private static final float SIZE = 16.0F + 2.0F * AROUND;
   /** Boxes nearer than this to the eye are cut open by the near plane. They count as seen. */
   private static final double NEAR = 1.0;
   private static final int SLOTS = 6;
   private static final int BOX = 32;
   private static final String VERTEX = """
      #version 460
      struct Box { vec4 low; uvec4 draws; };
      layout(std430, set = 0, binding = 0) readonly buffer Boxes { Box boxes[]; };
      layout(push_constant) uniform Pushed { mat4 view; float size; uint stamp; };
      layout(location = 0) flat out uvec4 draws;
      const vec2 CORNERS[6] = vec2[](vec2(0, 0), vec2(1, 0), vec2(1, 1), vec2(0, 0), vec2(1, 1), vec2(0, 1));
      void main() {
         Box box = boxes[gl_InstanceIndex];
         int side = gl_VertexIndex / 6;
         vec2 corner = CORNERS[gl_VertexIndex % 6];
         vec3 at = box.low.xyz;
         // The eye is at 0. The side that looks at it, one for each direction.
         at[side] += at[side] > 0.0 ? 0.0 : size;
         at[(side + 1) % 3] += corner.x * size;
         at[(side + 2) % 3] += corner.y * size;
         gl_Position = view * vec4(at, 1.0);
         draws = uvec4(box.draws.xyz, uint(gl_InstanceIndex));
      }
      """;
   private static final String FRAGMENT = """
      #version 460
      layout(early_fragment_tests) in;
      layout(std430, set = 0, binding = 1) buffer Commands { uint commands[]; };
      layout(std430, set = 0, binding = 2) buffer Seen { uint seen[]; };
      layout(push_constant) uniform Pushed { mat4 view; float size; uint stamp; };
      layout(location = 0) flat in uvec4 draws;
      void main() {
         // Many pixels may come here at once, all of them write the same.
         if (seen[draws.w] != stamp) {
            seen[draws.w] = stamp;
            for (int i = 0; i < 3; i++) {
               uint first = draws[i] >> 3;
               for (uint n = 0u; n < (draws[i] & 7u); n++) commands[(first + n) * 5u + 1u] = 1u;
            }
         }
      }
      """;
   private static @Nullable SeenBoxes prepared;
   private static boolean failed;
   /** Only Turns sets it, between two frames. */
   private static boolean resting;
   private final NativeScratch commands = new NativeScratch();
   private final Slot[] slots = new Slot[SLOTS];
   private final Matrix4f view = new Matrix4f();
   private long[] nodes = new long[0];
   private boolean[] unseen = new boolean[0];
   private boolean[] hidden = new boolean[1024];
   private int[] targets = new int[3072];
   /** The sections with something to draw: place in the list, index, corner. Copied when the list changes. */
   private int[] places = new int[1024];
   private int[] indexes = new int[1024];
   private int[] origins = new int[3072];
   private int size;
   /** Which of these are asked in this frame. */
   private int[] asked = new int[1024];
   private int askedCount;
   private boolean copied;
   /** The commands in our memory still fit the list and what is hidden. */
   private boolean sorted;
   private @Nullable VulkanDevice device;
   /** There is a device and all that belongs to it. On Metal the one above stays null. */
   private boolean ready;
   private @Nullable BoxPipeline pipeline;
   private @Nullable MetalBoxPipeline metalPipeline;
   private RenderPassLayout.@Nullable Subpass subpass;
   private @Nullable GpuBuffer commandBuffer;
   private @Nullable StorageBuffer seen;
   private int frame;
   private Vec3 eye = Vec3.ZERO;
   private @Nullable Slot current;
   private @Nullable EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> draws;
   private EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> rest = lists();
   private int heldBack;

   /** What was in sight before the rest is only a guess like any other, and a frame that asked before it is read after it. */
   public static void use(boolean on) {
      resting = !on;
   }

   /** For tests: how many sections waited for their box in the last frame, 0 if all were drawn as always. */
   public int heldBack() {
      return this.heldBack;
   }

   public void forget() {
      Arrays.fill(this.nodes, Long.MIN_VALUE);
      this.copied = false;
      this.sorted = false;
      this.draws = null;
      this.rest = lists();
      this.current = null;
   }

   /** Decides which sections wait for their box. False: draw everything as always. */
   boolean choose(DrawCollector collector, boolean changed, Object[] sections, int count, Vec3 eye, Matrix4fc modelView) {
      this.heldBack = 0;
      this.current = null;
      prepared = null;
      if (changed) {
         this.copied = false;
         this.sorted = false;
      }

      if (failed || resting) {
         return false;
      }

      try {
         if (!this.begin()) {
            return false;
         }

         this.readAnswers();
         if (failed) {
            return false;
         }

         this.frame++;
         if (!this.copied) {
            this.copyList(collector, sections, count);
            this.copied = true;
            this.sorted = false;
         }

         this.askedCount = this.pick(eye);
         if (this.askedCount == 0) {
            return false;
         }

         Slot slot = this.slots[this.frame % SLOTS];
         // Still on the card after so many frames: one frame without this costs nothing but time.
         if (slot.asked > 0) {
            return false;
         }

         this.eye = eye;
         this.current = slot;
         VulkanAccess.levelProjection(new Matrix4f(), this.view).mul(modelView);
         return true;
      } catch (RuntimeException e) {
         giveUp(e);
         return false;
      }
   }

   private static void giveUp(Throwable why) {
      failed = true;
      prepared = null;
      Uranium.LOGGER.warn("terrain.seen_boxes could not go on, all chunk sections are drawn as always", why);
   }

   private boolean begin() {
      VulkanDevice device = VulkanAccess.device();
      boolean isMetal = MetalAccess.isOn();
      if (!isMetal && (device == null || !device.enabledFeatures.contains(VulkanFeatures.FRAGMENT_STORES_FEATURESET))) {
         failed = true;
         Uranium.LOGGER.info("terrain.seen_boxes: this graphics card can't do it");
         return false;
      }

      if (!this.ready || this.device != device) {
         this.device = device;
         this.ready = true;
         this.pipelineFor(RenderPassLayouts.COLOR_DEPTH.subpass(0));

         for (int i = 0; i < SLOTS; i++) {
            this.slots[i] = new Slot(isMetal ? null : this.pipeline.buffers());
         }

         VulkanAccess.beforeClose(this::close);
      }

      return true;
   }

   private void pipelineFor(RenderPassLayout.Subpass subpass) {
      if (this.pipeline == null && this.metalPipeline == null || !subpass.equals(this.subpass)) {
         this.closePipeline();
         if (this.device == null) {
            this.metalPipeline = new MetalBoxPipeline(subpass, VERTEX, FRAGMENT);
         } else {
            this.pipeline = new BoxPipeline(this.device, subpass, VERTEX, FRAGMENT);
         }

         this.subpass = subpass;
      }
   }

   private void closePipeline() {
      if (this.pipeline != null) {
         this.pipeline.close();
      }

      if (this.metalPipeline != null) {
         this.metalPipeline.close();
      }

      this.pipeline = null;
      this.metalPipeline = null;
   }

   private void close() {
      for (Slot slot : this.slots) {
         slot.close();
      }

      if (this.commandBuffer != null) {
         this.commandBuffer.close();
      }

      if (this.seen != null) {
         this.seen.close();
      }

      this.closePipeline();
      this.commandBuffer = null;
      this.seen = null;
      this.device = null;
      this.ready = false;
      this.sorted = false;
      this.draws = null;
      this.current = null;
   }

   private void readAnswers() {
      for (Slot slot : this.slots) {
         if (slot.asked > 0 && slot.fence == null) {
            if (!slot.drawn) {
               // Somebody draws the ground in another way. What waits for its box would never show.
               giveUp(new IllegalStateException("the boxes were never drawn"));
               return;
            }

            // The frame that asked is sent off by now, so a fence made here ends after it.
            slot.fence = RenderSystem.getDevice().createCommandEncoder().createFence();
         }
      }

      for (int i = 1; i <= SLOTS; i++) {
         Slot slot = this.slots[(this.frame + i) % SLOTS];
         if (slot.fence != null) {
            if (!slot.fence.awaitCompletion(0L)) {
               // The ones behind it were sent off later. Each question costs a call to the driver.
               break;
            }

            slot.fence.close();
            slot.fence = null;
            long answers = slot.answers.address();

            for (int box = 0; box < slot.asked; box++) {
               int index = slot.indexes[box];
               if (index < this.nodes.length && this.nodes[index] == slot.nodes[box]) {
                  this.unseen[index] = MemoryUtil.memGetInt(answers + box * 4L) != slot.stamp;
               }
            }

            slot.asked = 0;
         }
      }
   }

   /** Copies what the choice needs of all sections with something to draw. Asking the sections themselves in every frame took most of the time. */
   private void copyList(DrawCollector collector, Object[] sections, int count) {
      if (count > this.places.length) {
         int length = sections.length;
         this.hidden = new boolean[length];
         this.targets = new int[length * 3];
         this.places = new int[length];
         this.indexes = new int[length];
         this.origins = new int[length * 3];
         this.asked = new int[length];
      }

      Arrays.fill(this.hidden, 0, count, false);
      int size = 0;

      for (int i = 0; i < count; i++) {
         if (collector.draws(i)) {
            RenderSection section = (RenderSection)sections[i];
            int index = section.index;
            if (index >= this.nodes.length) {
               int length = this.nodes.length;
               this.nodes = Arrays.copyOf(this.nodes, Math.max(index + 1, length * 2));
               this.unseen = Arrays.copyOf(this.unseen, this.nodes.length);
               Arrays.fill(this.nodes, length, this.nodes.length, Long.MIN_VALUE);
            }

            long node = section.getSectionNode();
            if (this.nodes[index] != node) {
               // New here: its box decides right now.
               this.nodes[index] = node;
               this.unseen[index] = true;
            }

            BlockPos origin = section.getRenderOrigin();
            this.places[size] = i;
            this.indexes[size] = index;
            this.origins[size * 3] = origin.getX();
            this.origins[size * 3 + 1] = origin.getY();
            this.origins[size * 3 + 2] = origin.getZ();
            size++;
         }
      }

      this.size = size;
   }

   /** Fills hidden and asked. Returns how many boxes to ask. */
   private int pick(Vec3 eye) {
      int waiting = 0;
      int asked = 0;

      for (int i = 0; i < this.size; i++) {
         int index = this.indexes[i];
         boolean unseen = this.unseen[index];
         if (isBeside(this.origins[i * 3] - eye.x) && isBeside(this.origins[i * 3 + 1] - eye.y) && isBeside(this.origins[i * 3 + 2] - eye.z)) {
            this.unseen[index] = unseen = false;
         } else if (unseen || (index + this.frame) % TURNS == 0) {
            this.asked[asked++] = i;
         }

         waiting += unseen ? 1 : 0;
         int place = this.places[i];
         if (this.hidden[place] != unseen) {
            this.hidden[place] = unseen;
            this.sorted = false;
         }
      }

      if (waiting < FEW) {
         Arrays.fill(this.hidden, false);
         this.sorted = false;
         // Nobody waits, so there is no hurry to know: only now and then.
         if (this.frame % TURNS != 0) {
            return 0;
         }

         waiting = 0;
      }

      this.heldBack = waiting;
      return asked;
   }

   private static boolean isBeside(double low) {
      return low < AROUND + NEAR && low > -16.0 - AROUND - NEAR;
   }

   EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> split(DrawCollector collector) {
      int commandCount = collector.commandCount();
      long bytes = commandCount * 20L;
      if (this.commandBuffer == null || this.commandBuffer.size() < bytes) {
         if (this.commandBuffer != null) {
            this.commandBuffer.close();
         }

         // 512: commands, which our buffers may also write to from a shader. 8: filled by a copy.
         this.sorted = false;
         this.commandBuffer = RenderSystem.getDevice().createBuffer(() -> "Uranium commands with boxes", 520, Math.max(bytes + bytes / 2L, 40960L));
      }

      GpuBuffer buffer = this.commandBuffer;
      if (!this.sorted || this.draws == null) {
         this.draws = lists();
         this.rest = lists();
         long[] offsets = new long[1];
         collector.split(this.hidden, this.targets, this.commands, into(this.draws, buffer, offsets), into(this.rest, buffer, offsets));
         this.sorted = true;
      }

      // Every frame anew: the card has switched some of them on.
      RenderSystem.getDevice()
         .createCommandEncoder()
         .writeToBuffer(buffer.slice(0L, bytes), MemoryUtil.memByteBuffer(this.commands.address(), (int)bytes));
      this.fillBoxes();
      prepared = this;
      return this.draws;
   }

   private static DrawCollector.Calls into(EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> lists, GpuBuffer buffer, long[] offset) {
      return (layer, vertices, indices, indexType, commands) -> {
         GpuBufferSlice slice = buffer.slice(offset[0], commands * 20L);
         lists.get(layer).add(new GpuMultiDrawIndexedIndirect(vertices.slice(), indices == null ? null : indices.slice(), indexType, slice, commands));
         offset[0] += commands * 20L;
      };
   }

   private static EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> lists() {
      EnumMap<ChunkSectionLayer, List<GpuMultiDrawIndexedIndirect>> lists = new EnumMap<>(ChunkSectionLayer.class);

      for (ChunkSectionLayer layer : ChunkSectionLayer.values()) {
         lists.put(layer, new ArrayList<>());
      }

      return lists;
   }

   private void fillBoxes() {
      Slot slot = this.current;
      slot.ensure(this.device, this.askedCount);
      if (this.seen == null || this.seen.size() < slot.boxes.size() / (BOX / 4)) {
         if (this.seen != null) {
            this.seen.close();
         }

         this.seen = StorageBuffer.deviceLocal(this.device, slot.boxes.size() / (BOX / 4), "Uranium boxes in sight");
      }

      long out = slot.boxes.address();

      for (int box = 0; box < this.askedCount; box++) {
         int i = this.asked[box];
         int target = this.places[i] * 3;
         slot.indexes[box] = this.indexes[i];
         slot.nodes[box] = this.nodes[this.indexes[i]];
         MemoryUtil.memPutFloat(out, (float)(this.origins[i * 3] - this.eye.x) - AROUND);
         MemoryUtil.memPutFloat(out + 4L, (float)(this.origins[i * 3 + 1] - this.eye.y) - AROUND);
         MemoryUtil.memPutFloat(out + 8L, (float)(this.origins[i * 3 + 2] - this.eye.z) - AROUND);
         MemoryUtil.memPutFloat(out + 12L, 0.0F);
         MemoryUtil.memPutInt(out + 16L, this.targets[target]);
         MemoryUtil.memPutInt(out + 20L, this.targets[target + 1]);
         MemoryUtil.memPutInt(out + 24L, this.targets[target + 2]);
         MemoryUtil.memPutInt(out + 28L, 0);
         out += BOX;
      }

      if (slot.set != null) {
         slot.set.set(slot.boxes.vkBuffer(), VulkanAccess.vkBuffer(this.commandBuffer), this.seen.vkBuffer());
      }

      slot.asked = this.askedCount;
      slot.stamp = this.frame;
      slot.drawn = false;
   }

   /** Called when the solid and cutout layers are drawn: the boxes, one wait, and what is left. */
   public static void drawRest(
      DrawIndirect chunks, RenderPass pass, GpuSampler sampler, GpuTextureView atlas, @Nullable ImprovedFogTextures fog, boolean wireframe, boolean hasWaterMask
   ) {
      SeenBoxes boxes = prepared;
      if (boxes != null && boxes.draws == chunks.drawGroupsPerLayer && pass instanceof IndirectCountPass vulkanPass) {
         prepared = null;
         boxes.drawBoxes(pass, vulkanPass);
         if (boxes.heldBack > 0) {
            new DrawIndirect(chunks.terrainTransformUBO, boxes.rest, chunks.maxIndicesRequired, chunks.chunkSectionInfos)
               .renderLayers(
                  ChunkSectionLayerGroup.OPAQUE.layers(),
                  sampler,
                  pass,
                  atlas,
                  Minecraft.getInstance().gameRenderer.lightmap(),
                  fog,
                  wireframe,
                  null,
                  hasWaterMask
               );
         }
      }
   }

   private void drawBoxes(RenderPass pass, IndirectCountPass vulkanPass) {
      Slot slot = this.current;
      this.pipelineFor(pass.activeSubpass());

      try (MemoryStack stack = MemoryStack.stackPush()) {
         ByteBuffer pushed = stack.calloc(BoxPipeline.PUSHED);
         this.view.get(0, pushed);
         pushed.putFloat(64, SIZE).putInt(68, slot.stamp);
         if (this.metalPipeline != null) {
            this.metalPipeline.draw(pass, pushed, slot.asked, slot.boxes.metal(), this.commandBuffer, this.seen.metal());
            MetalAccess.breakPass(pass, () -> MetalAccess.copy(this.seen.metal(), 0L, slot.answers.metal(), 0L, slot.asked * 4L));
         } else {
            this.pipeline.draw(vulkanPass.uranium$commands(), slot.set, pushed, slot.asked);
            vulkanPass.uranium$suspendForCompute(cmd -> this.waitAndCopy(cmd, slot));
         }
      }

      slot.drawn = true;
   }

   private void waitAndCopy(VkCommandBuffer cmd, Slot slot) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         // Written by the pixels of the boxes. Read as commands, by the copy, and by the boxes of the next frame.
         VulkanAccess.barrier(cmd, stack, 0x80L, 0x40L, 0x2L | 0x1000L | 0x80L, 0x1L | 0x800L | 0x60L);
         VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack).size(slot.asked * 4L);
         VK12.vkCmdCopyBuffer(cmd, this.seen.vkBuffer(), slot.answers.vkBuffer(), copy);
         VulkanAccess.barrier(cmd, stack, 0x1000L, 0x1000L, 0x4000L | 0x80L, 0x2000L);
      }
   }

   /** What one frame asks, kept until the card has answered. */
   private static final class Slot {
      private final BoxPipeline.@Nullable Buffers set;
      private @Nullable StorageBuffer boxes;
      private @Nullable StorageBuffer answers;
      private int[] indexes = new int[0];
      private long[] nodes = new long[0];
      private int asked;
      private int stamp;
      private boolean drawn;
      private @Nullable GpuFence fence;

      private Slot(BoxPipeline.@Nullable Buffers set) {
         this.set = set;
      }

      private void ensure(@Nullable VulkanDevice device, int count) {
         if (count > this.indexes.length) {
            this.closeBuffers();
            int size = Math.max(1024, count + count / 2);
            this.indexes = new int[size];
            this.nodes = new long[size];
            this.boxes = StorageBuffer.hostVisible(device, (long)size * BOX, "Uranium boxes");
            this.answers = StorageBuffer.hostReadback(device, size * 4L, "Uranium boxes, answers");
         }
      }

      private void closeBuffers() {
         if (this.boxes != null) {
            this.boxes.close();
            this.answers.close();
         }
      }

      private void close() {
         this.closeBuffers();
         if (this.set != null) {
            this.set.close();
         }

         if (this.fence != null) {
            this.fence.close();
         }
      }
   }
}
