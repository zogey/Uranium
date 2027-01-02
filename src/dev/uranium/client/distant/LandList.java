package dev.uranium.client.distant;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.Uranium;
import dev.uranium.client.vulkan.ComputePipeline;
import dev.uranium.client.vulkan.ComputeTimer;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import dev.uranium.client.vulkan.VulkanFeatures;
import dev.uranium.distant.Sprouts;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * One dense list of the rectangles that can be seen, made by the graphics card in every frame (distant.dense_list).
 *
 * Seen flat, most rectangles of far land lie between the middles of two rows of pixels and color nothing, and most of the others are behind hills.
 * The card still works out all their corners. So a rectangle is left out if no middle of a pixel can lie in it, or if everything where it would be is nearer.
 *
 * First turn, before the pass: what was seen in the last frame is written into an index buffer and drawn. Nothing is tested, it only makes the depth.
 * Second turn, inside the pass: whole pieces and then every single rectangle are tested against the depth of this same frame, and what is seen and wasn't
 * drawn yet comes into a second list. So an old hint can cost time but never leave a hole. The order of the rectangles stays that of the pieces, near to far.
 * If the first list is too long, its far end is cut off. If the second is, the way without a list draws everything in this frame. Then the list grows.
 */
final class LandList implements AutoCloseable {
   static final String PART = "distant.dense_list";
   /**
    * From this many pieces on the list saves more than it costs: below, making it takes longer than drawing everything.
    * 0 is for tests: always.
    */
   private static final int PAYS_FROM = Integer.getInteger("uranium.distant.listFrom", 15000);
   static final int SLOTS = 4;
   static final int FRAME_BYTES = 512;
   private static final int BUFFERS = 15;
   static final int ARGS_BYTES = 512;
   // Places in args, the same numbers as in land_list.comp.
   static final int GROUPS_16_PAGES = 3;
   static final int GROUPS_64_PAGES = 6;
   static final int GROUPS_PAGE = 9;
   static final int GROUPS_SUMS = 12;
   static final int GROUPS_SUMS_ABOVE = 15;
   static final int DRAWS = 24;
   private static final int OLD_WAY = 60;
   static final int TOTALS = 64;
   private static final int FIRST_ROOM = 1 << 20;
   /** A smaller number is only for tests of a list that is too short. */
   private static final int MOST_ROOM = Integer.getInteger("uranium.distant.list", 1 << 22);
   private static final long COMPUTE = KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR;
   private static final long COPY = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT_KHR;
   private static final long COMMANDS = KHRSynchronization2.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT_KHR;
   private static final long INDICES = KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_INPUT_BIT_KHR;
   private static final long READ = KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR;
   private static final long WRITE = KHRSynchronization2.VK_ACCESS_2_SHADER_WRITE_BIT_KHR;
   private static final long COPIED = KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR;
   private static final long READ_COMMANDS = KHRSynchronization2.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT_KHR;
   private static final long READ_INDICES = KHRSynchronization2.VK_ACCESS_2_INDEX_READ_BIT_KHR;
   /** For tests and Turns: true draws without the list, to compare both ways in the same game. */
   static volatile boolean resting;
   private static int told;
   private final VulkanDevice device;
   private final ComputePipeline look;
   private final ComputePipeline lookAgain;
   private final ComputePipeline sum;
   private final ComputePipeline pages;
   private final ComputePipeline known;
   private final ComputePipeline test;
   private final ComputePipeline write;
   private final ComputePipeline rows;
   private final ComputePipeline[] all;
   private final ComputeTimer timer;
   private final StorageBuffer frame;
   private final StorageBuffer args;
   private final StorageBuffer stats;
   private final float off;
   private @Nullable StorageBuffer states;
   private @Nullable StorageBuffer pieceSums;
   private @Nullable StorageBuffer pageList;
   private @Nullable StorageBuffer masks;
   private @Nullable StorageBuffer pageSums;
   private @Nullable StorageBuffer seen;
   private @Nullable StorageBuffer alive;
   private @Nullable StorageBuffer indices;
   private @Nullable StorageBuffer runs;
   private @Nullable GpuBuffer quads;
   private long quadsView;
   private int pieceRoom;
   private int pageRoom;
   private int memoryPages;
   private int room;
   private boolean empty;
   private int width;
   private int height;
   private int slot;
   private int count;
   private int number = 1;
   private int frames;
   private final int[] last = new int[5];
   private final ListRest rest = new ListRest(MOST_ROOM);

   private LandList(VulkanDevice device, float off) {
      this.device = device;
      this.off = off;
      String source = source();
      this.look = this.step(source, 1, "");
      this.lookAgain = this.step(source, 1, "#define RETEST\n");
      this.sum = this.step(source, 2, "");
      this.pages = this.step(source, 3, "");
      this.known = this.step(source, 4, "");
      this.test = this.step(source, 5, Sprouts.ON ? "#define PLANTS\n" : "");
      this.write = this.step(source, 6, "");
      this.rows = this.step(source, 7, "");
      this.all = new ComputePipeline[]{this.look, this.lookAgain, this.sum, this.pages, this.known, this.test, this.write, this.rows};
      this.timer = new ComputeTimer(device, 2);
      this.frame = StorageBuffer.hostVisible(device, SLOTS * FRAME_BYTES, "Uranium Land List Frame");
      this.args = StorageBuffer.deviceLocal(device, ARGS_BYTES, "Uranium Land List Args");
      this.stats = StorageBuffer.hostReadback(device, SLOTS * ARGS_BYTES, "Uranium Land List Stats");
      MemoryUtil.memSet(this.stats.address(), 0, SLOTS * ARGS_BYTES);
   }

   /** Null if the part is off or the card can't do it. Then everything is drawn as before. */
   static @Nullable LandList tryCreate(VulkanDevice device) {
      if (!UraniumMixinPlugin.states().isOn(PART)) {
         return null;
      }

      try (MemoryStack stack = MemoryStack.stackPush()) {
         VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
         VK12.vkGetPhysicalDeviceProperties(device.vkDevice().getPhysicalDevice(), properties);
         VkPhysicalDeviceLimits limits = properties.limits();
         if (!device.enabledFeatures.contains(VulkanFeatures.LARGE_INDEX_FEATURESET)
            || limits.maxComputeWorkGroupInvocations() < 256
            || limits.maxComputeWorkGroupSize(0) < 256
            || Integer.compareUnsigned(limits.maxPerStageDescriptorStorageBuffers(), BUFFERS) < 0) {
            Uranium.LOGGER.info("This graphics card can't make the dense list of distant land");
            return null;
         }

         // A corner is put onto a grid finer than a pixel, 256 steps nearly everywhere and 16 at least. The rest is for rounding on the way there.
         return new LandList(device, (float)(1.0 / 128.0 + 2.0 / (1 << limits.subPixelPrecisionBits())));
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("Could not prepare the dense list of distant land, drawing it as before", e);
         return null;
      }
   }

   /** It goes on until a tenth fewer pieces are there, so that it doesn't change again and again. */
   static boolean pays(int pieces, boolean before, int from) {
      return pieces >= (before ? from - from / 10 : from);
   }

   static boolean pays(int pieces, boolean before) {
      return pays(pieces, before, PAYS_FROM);
   }

   /** Asked once before each frame. */
   boolean pays(int pieces, boolean before, long now) {
      boolean enough = pays(pieces, before);
      return PAYS_FROM == 0 || this.rest.pays(enough, this.last[4], this.last[3] * (long)LandMemory.PAGE, now) && enough;
   }

   /** The first time that it goes on and the first time that it goes off again, for the logs of people who try it on other cards. */
   static void tell(boolean on, int pieces) {
      if (told < (on ? 1 : 2) && (on || told == 1)) {
         told++;
         DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
         Uranium.LOGGER.info("The dense list of distant land goes {} at {} pieces ({}, {})", on ? "on" : pays(pieces, true) ? "off, because it would be too long here," : "off", pieces, info.name(), info.driverInfo());
      }
   }

   static String source() {
      try (InputStream in = LandList.class.getResourceAsStream("/uranium/land_list.comp")) {
         return new String(in.readAllBytes(), StandardCharsets.UTF_8);
      } catch (IOException | NullPointerException e) {
         throw new IllegalStateException("land_list.comp is missing", e);
      }
   }

   /** The source of one step, with its number and what else is different behind the first line. */
   static String program(String source, int step, String more) {
      int line = source.indexOf('\n') + 1;
      return source.substring(0, line) + "#define STEP " + step + "\n" + more + source.substring(line);
   }

   private ComputePipeline step(String source, int step, String more) {
      ComputePipeline.Binding[] bindings = new ComputePipeline.Binding[BUFFERS];

      for (int i = 0; i < BUFFERS; i++) {
         bindings[i] = new ComputePipeline.Binding(i, i == 3 ? VK12.VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER : i == 13 ? 1 : 7);
      }

      return new ComputePipeline(
         this.device, "uranium_land_list_" + step + ".comp", program(source, step, more), bindings, 12, 2
      );
   }

   static int above(int count) {
      return (count + 255) / 256 + 1;
   }

   private static @Nullable StorageBuffer replace(@Nullable StorageBuffer old, StorageBuffer now) {
      if (old != null) {
         old.close();
      }

      return now;
   }

   private StorageBuffer local(long size, String name) {
      return StorageBuffer.deviceLocal(this.device, size, "Uranium Land List " + name);
   }

   private void makeRoom(int pieces, int pages, GpuBuffer quads, int width, int height) {
      if (pieces > this.pieceRoom) {
         this.pieceRoom = Math.max(4096, pieces + pieces / 2);
         this.states = replace(this.states, this.local(this.pieceRoom * 4L, "States"));
         this.pieceSums = replace(this.pieceSums, this.local((this.pieceRoom + above(this.pieceRoom) + 256L) * 16L, "Piece Sums"));
      }

      if (pages > this.pageRoom) {
         this.pageRoom = Math.max(65536, pages + pages / 4);
         this.pageList = replace(this.pageList, this.local(this.pageRoom * 8L, "Pages"));
         this.masks = replace(this.masks, this.local(this.pageRoom * 16L, "Masks"));
         this.pageSums = replace(this.pageSums, this.local((this.pageRoom + above(this.pageRoom) + 256L) * 16L, "Page Sums"));
      }

      if (quads != this.quads) {
         this.forgetView();
         this.quads = quads;
         this.quadsView = view(this.device, quads);
         this.memoryPages = (int)(quads.size() / (LandMemory.PAGE * 8L));
         this.seen = replace(this.seen, this.local(this.memoryPages * 16L, "Seen"));
         this.alive = replace(this.alive, this.local(this.memoryPages * 4L, "Alive"));
         this.empty = true;
      }

      int wanted = this.room == 0 ? Math.min(FIRST_ROOM, MOST_ROOM) : this.room;
      if (this.last[4] > wanted / 4 * 3) {
         wanted = (int)Math.min(MOST_ROOM, this.last[4] * 3L / 2L);
      }

      if (wanted > this.room) {
         this.room = wanted;
         this.indices = replace(this.indices, StorageBuffer.indices(this.device, this.room * 24L, "Uranium Land List Indices"));
      }

      if (width != this.width || height != this.height) {
         this.width = width;
         this.height = height;
         long run = (width + 7) / 8;
         this.runs = replace(this.runs, this.local((run + (run + 7) / 8) * height * 4L, "Runs"));
      }
   }

   private static long view(VulkanDevice device, GpuBuffer buffer) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         LongBuffer out = stack.callocLong(1);
         VkBufferViewCreateInfo info = VkBufferViewCreateInfo.calloc(stack)
            .sType$Default()
            .buffer(VulkanAccess.vkBuffer(buffer))
            .offset(0L)
            .range(VK12.VK_WHOLE_SIZE)
            .format(VK12.VK_FORMAT_R32G32_UINT);
         VulkanAccess.check(VK12.vkCreateBufferView(device.vkDevice(), info, null, out), "vkCreateBufferView(land list)");
         return out.get(0);
      }
   }

   private void forgetView() {
      long old = this.quadsView;
      if (old != 0L) {
         this.device.createCommandEncoder().queueForDestroy(() -> VK12.vkDestroyBufferView(this.device.vkDevice(), old, null));
         this.quadsView = 0L;
      }
   }

   /** The numbers of this frame that only the culler knows. Its boxes and real chunks are read from its own buffers. */
   record View(ByteBuffer planes, float moveX, float moveY, float moveZ, float allReal, float aheadX, float aheadY, float aheadZ, float allPlain,
      int chunkX, int chunkZ, int reach, LandMatrix matrix, int width, int height) {
   }

   /** First turn. Records into a command buffer that runs before the pass. */
   void prepare(int count, int pages, GpuBuffer quads, StorageBuffer pieces, StorageBuffer real, long realOffset, long realBytes, View view) {
      // Its own count: a frame can be prepared and then not drawn, and the card may still read what was written for it.
      int slot = Math.floorMod(this.frames++, SLOTS);
      if (this.frames > SLOTS) {
         long from = this.stats.address() + (long)slot * ARGS_BYTES + TOTALS * 4L;

         for (int i = 0; i < this.last.length; i++) {
            this.last[i] = MemoryUtil.memGetInt(from + i * 4L);
         }
      }

      this.slot = slot;
      this.count = count;
      this.makeRoom(count, pages, quads, view.width, view.height);
      this.writeFrame(view);
      this.timer.nextFrame();
      this.look.resetSlot(slot);
      boolean clear = this.empty;
      this.empty = false;
      VulkanAccess.submitCompute(this.device, "Distant land: list", cmd -> {
         try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = this.describe(stack, pieces, real, realOffset, realBytes, 0L, 0L);
            // The last frame may still read its list, and its second turn wrote what this one starts from.
            VulkanAccess.barrier(cmd, stack, COMPUTE | COPY | COMMANDS | INDICES, WRITE | COPIED, COMPUTE | COPY, READ | WRITE | COPIED);
            VK12.vkCmdFillBuffer(cmd, this.args.vkBuffer(), 0L, ARGS_BYTES, 0);
            if (clear) {
               VK12.vkCmdFillBuffer(cmd, this.seen.vkBuffer(), 0L, VK12.VK_WHOLE_SIZE, 0);
               VK12.vkCmdFillBuffer(cmd, this.alive.vkBuffer(), 0L, VK12.VK_WHOLE_SIZE, 0);
            }

            VulkanAccess.barrier(cmd, stack, COPY, COPIED, COMPUTE, READ | WRITE);
            this.timer.begin(cmd, 0);
            this.run(cmd, stack, this.look, set, 0, 0, 0, (count + 63) / 64);
            this.collect(cmd, stack, set, 0);
            this.timer.end(cmd, 0);
         }
      });
   }

   /** Second turn. The pass is interrupted, and its depth can be read. */
   void again(VkCommandBuffer cmd, StorageBuffer pieces, StorageBuffer real, long realOffset, long realBytes, long depthView, long sampler) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         long set = this.describe(stack, pieces, real, realOffset, realBytes, depthView, sampler);
         this.timer.begin(cmd, 1);
         this.between(cmd, stack);
         this.rows.bind(cmd, stack, set);
         this.push(cmd, stack, this.rows, 1, 0, 0);
         VK12.vkCmdDispatch(cmd, (this.width + 63) / 64, (this.height + 7) / 8, 1);
         this.between(cmd, stack);
         this.run(cmd, stack, this.lookAgain, set, 1, 0, 0, (this.count + 63) / 64);
         this.collect(cmd, stack, set, 1);
         this.timer.end(cmd, 1);
         this.number++;
      }
   }

   private void collect(VkCommandBuffer cmd, MemoryStack stack, long set, int turn) {
      for (int level = 0; level < 3; level++) {
         this.between(cmd, stack);
         int each = level == 0 ? 256 : level == 1 ? 65536 : 1 << 24;
         this.run(cmd, stack, this.sum, set, turn, 0, level, (this.count + each - 1) / each);
      }

      this.between(cmd, stack);
      this.run(cmd, stack, this.pages, set, turn, 0, 0, (this.count + 63) / 64);
      this.between(cmd, stack);
      this.runAsTold(cmd, stack, turn == 0 ? this.known : this.test, set, turn, 0, turn == 0 ? GROUPS_64_PAGES : GROUPS_PAGE);
      this.between(cmd, stack);
      this.runAsTold(cmd, stack, this.sum, set, turn, 0, GROUPS_SUMS);
      this.between(cmd, stack);
      this.runAsTold(cmd, stack, this.sum, set, turn, 1, GROUPS_SUMS_ABOVE);
      this.between(cmd, stack);
      this.run(cmd, stack, this.sum, set, turn, 1, 2, 1);
      this.between(cmd, stack);
      this.runAsTold(cmd, stack, this.write, set, turn, 0, GROUPS_16_PAGES);
      VulkanAccess.barrier(
         cmd, stack, COMPUTE, WRITE, COMMANDS | INDICES | COMPUTE | COPY, READ_COMMANDS | READ_INDICES | READ | WRITE | KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
      );
   }

   private void between(VkCommandBuffer cmd, MemoryStack stack) {
      VulkanAccess.barrier(cmd, stack, COMPUTE, WRITE, COMPUTE | COMMANDS, READ | WRITE | READ_COMMANDS);
   }

   private void push(VkCommandBuffer cmd, MemoryStack stack, ComputePipeline step, int turn, int pages, int level) {
      step.pushConstants(cmd, stack.malloc(12).putInt(0, turn).putInt(4, pages).putInt(8, level));
   }

   private void run(VkCommandBuffer cmd, MemoryStack stack, ComputePipeline step, long set, int turn, int pages, int level, int groups) {
      step.bind(cmd, stack, set);
      this.push(cmd, stack, step, turn, pages, level);
      VK12.vkCmdDispatch(cmd, groups, 1, 1);
   }

   private void runAsTold(VkCommandBuffer cmd, MemoryStack stack, ComputePipeline step, long set, int turn, int level, int place) {
      step.bind(cmd, stack, set);
      this.push(cmd, stack, step, turn, 1, level);
      VK12.vkCmdDispatchIndirect(cmd, this.args.vkBuffer(), place * 4L);
   }

   private long describe(MemoryStack stack, StorageBuffer pieces, StorageBuffer real, long realOffset, long realBytes, long depthView, long sampler) {
      long set = this.look.allocateDescriptorSet(this.slot, stack);
      StorageBuffer[] buffers = {
         null, pieces, null, null, this.states, this.pieceSums, this.pageList, this.masks, this.pageSums, this.seen, this.alive, this.indices, this.args, null, this.runs
      };
      VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(depthView == 0L ? BUFFERS - 1 : BUFFERS, stack);
      ComputePipeline.writeStorageBuffer(writes.get(), stack, set, 0, this.frame.vkBuffer(), (long)this.slot * FRAME_BYTES, FRAME_BYTES);
      ComputePipeline.writeStorageBuffer(writes.get(), stack, set, 2, real.vkBuffer(), realOffset, realBytes);
      ComputePipeline.writeTexelBuffer(writes.get(), stack, set, 3, this.quadsView);

      for (int i = 0; i < BUFFERS; i++) {
         if (buffers[i] != null) {
            ComputePipeline.writeStorageBuffer(writes.get(), stack, set, i, buffers[i].vkBuffer(), 0L, VK12.VK_WHOLE_SIZE);
         }
      }

      // The first turn doesn't read the depth, so nothing has to be there.
      if (depthView != 0L) {
         ComputePipeline.writeCombinedImageSampler(writes.get(), stack, set, 13, sampler, depthView);
      }

      this.look.updateDescriptorSets(writes.flip());
      return set;
   }

   private void writeFrame(View view) {
      write(
         MemoryUtil.memByteBuffer(this.frame.address() + (long)this.slot * FRAME_BYTES, FRAME_BYTES),
         view, this.number, this.count, this.room, this.pieceRoom, this.pageRoom, this.off
      );
   }

   /** The block "Frame" of land_list.comp. */
   static void write(ByteBuffer out, View view, int number, int count, int room, int pieceRoom, int pageRoom, float off) {
      LandMatrix matrix = view.matrix;
      matrix.matrix().get(0, out);
      MemoryUtil.memCopy(MemoryUtil.memAddress(view.planes), MemoryUtil.memAddress(out) + 64L, 96L);
      out.putFloat(160, view.moveX).putFloat(164, view.moveY).putFloat(168, view.moveZ).putFloat(172, view.allReal);
      out.putFloat(176, view.aheadX).putFloat(180, view.aheadY).putFloat(184, view.aheadZ).putFloat(188, view.allPlain);
      out.putInt(192, matrix.blockX()).putInt(196, matrix.blockY()).putInt(200, matrix.blockZ()).putInt(204, number + 1);
      out.putFloat(208, matrix.offsetX()).putFloat(212, matrix.offsetY()).putFloat(216, matrix.offsetZ()).putFloat(220, matrix.wider());
      out.putFloat(224, matrix.clearWater()).putFloat(228, 1.0F).putFloat(232, off).putFloat(236, 0.0F);
      out.putInt(240, view.chunkX).putInt(244, view.chunkZ).putInt(248, view.reach).putInt(252, count);
      out.putInt(256, view.width).putInt(260, view.height).putInt(264, (view.width + 7) / 8).putInt(268, room);
      out.putInt(272, pieceRoom).putInt(276, pieceRoom + above(pieceRoom)).putInt(280, pageRoom).putInt(284, pageRoom + above(pageRoom));
   }

   boolean fits(int width, int height) {
      return width == this.width && height == this.height;
   }

   /** Groups for the way without a list: none, or all if the list was too short. */
   void dispatchOldWay(VkCommandBuffer cmd) {
      VK12.vkCmdDispatchIndirect(cmd, this.args.vkBuffer(), OLD_WAY * 4L);
   }

   void copyStats(VkCommandBuffer cmd, MemoryStack stack) {
      VK12.vkCmdCopyBuffer(
         cmd, this.args.vkBuffer(), this.stats.vkBuffer(), VkBufferCopy.calloc(1, stack).srcOffset(0L).dstOffset((long)this.slot * ARGS_BYTES).size(ARGS_BYTES)
      );
   }

   /** 0 to 2: holes, plain and far land of the first turn. 3 to 6: plain and far land, water and water with holes of the second. */
   void draw(IndirectCountPass pass, int draw) {
      pass.uranium$drawIndexedIndirect(this.indices.vkBuffer(), this.args.vkBuffer(), (DRAWS + 5L * draw) * 4L);
   }

   int quads() {
      return this.last[0] + this.last[1];
   }

   String report() {
      return "dense list: "
         + this.last[0]
         + " rectangles seen before + "
         + this.last[1]
         + " new and water, from "
         + this.last[2]
         + " and "
         + this.last[3]
         + " pages of 128, room for "
         + this.room
         + (this.last[4] > this.room ? " (too short)" : "")
         + ", "
         + Math.round(this.timer.micros(0))
         + "+"
         + Math.round(this.timer.micros(1))
         + " us compute";
   }

   @Override
   public void close() {
      for (ComputePipeline step : this.all) {
         step.close();
      }

      this.timer.close();

      for (StorageBuffer buffer : new StorageBuffer[]{
         this.frame, this.args, this.stats, this.states, this.pieceSums, this.pageList, this.masks, this.pageSums, this.seen, this.alive, this.indices, this.runs
      }) {
         if (buffer != null) {
            buffer.close();
         }
      }

      this.forgetView();
   }
}
