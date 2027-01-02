package dev.uranium.client.vertex;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * CardCheck proves the maths with boxes of its own. This looks at real mobs while the game runs: the processor works out some of the boxes the card
 * took as well, and what really lies in the game's vertex buffer has to be the same. Often in the beginning and whenever a shape is new, rarely later.
 * Nobody waits for the answer, it comes some frames later.
 */
final class CardWatch {
   private static final int MOST_BOXES = 256;
   private static final int MOST_BYTES = MOST_BOXES * CardCheck.BOX_BYTES;
   private static final int OFTEN = 16;
   private static final int RARELY = 1024;
   private final StorageBuffer got;
   private long want;
   /** For each piece its place in the vertex buffer and its length. In got and want they lie one after the other. */
   private final int[] pieces = new int[MOST_BOXES * 2];
   private int count;
   private int bytes;
   private boolean busy;
   private boolean arrived;
   private int uploads;
   private int looks;

   CardWatch(@Nullable VulkanDevice device) {
      this.got = StorageBuffer.hostReadback(device, MOST_BYTES, "Uranium mob watch");
      this.want = MemoryUtil.nmemAllocChecked(MOST_BYTES);
   }

   /** Once for each upload the card takes part in. */
   boolean isDue(boolean newShapes) {
      this.uploads++;
      return newShapes || this.uploads <= OFTEN || this.uploads % RARELY == 0;
   }

   boolean isFree() {
      return !this.busy;
   }

   void begin() {
      this.count = 0;
      this.bytes = 0;
   }

   /** Where the processor writes the corners of one more box, 0 if there is no room. */
   long next(int target, int size) {
      if (this.count == MOST_BOXES || this.bytes + size > MOST_BYTES) {
         return 0L;
      }

      long place = this.want + this.bytes;
      this.pieces[this.count * 2] = target;
      this.pieces[this.count++ * 2 + 1] = size;
      this.bytes += size;
      return place;
   }

   /** Behind the program that wrote the corners. */
   void record(VkCommandBuffer cmd, MemoryStack stack, long corners, long offset) {
      // written by the copy and by the program -> copied
      VulkanAccess.barrier(cmd, stack, 4096L | 2048L, 4096L | 17179869184L, 4096L, 2048L);

      try (VkBufferCopy.Buffer copies = VkBufferCopy.calloc(this.count)) {
         int at = 0;

         for (int i = 0; i < this.count; i++) {
            copies.get(i).srcOffset(offset + this.pieces[i * 2]).dstOffset(at).size(this.pieces[i * 2 + 1]);
            at += this.pieces[i * 2 + 1];
         }

         VK12.vkCmdCopyBuffer(cmd, corners, this.got.vkBuffer(), copies);
      }

      // copied -> read by the processor
      VulkanAccess.barrier(cmd, stack, 4096L, 4096L, 16384L, 8192L);
   }

   void copyWithMetal(GpuBuffer corners, long offset) {
      int at = 0;

      for (int i = 0; i < this.count; i++) {
         MetalAccess.copy(corners, offset + this.pieces[i * 2], this.got.metal(), at, this.pieces[i * 2 + 1]);
         at += this.pieces[i * 2 + 1];
      }
   }

   void sent(@Nullable VulkanDevice device) {
      this.busy = true;
      this.arrived = false;
      VulkanAccess.later(device, () -> this.arrived = true);
   }

   /** False: the card drew other corners than the processor would have. */
   boolean isRight() {
      if (!this.busy || !this.arrived) {
         return true;
      }

      this.busy = false;
      this.looks++;
      return MemoryUtil.memByteBuffer(this.want, this.bytes).mismatch(MemoryUtil.memByteBuffer(this.got.address(), this.bytes)) == -1;
   }

   void close() {
      this.got.close();
      MemoryUtil.nmemFree(this.want);
      this.want = 0L;
   }
}
