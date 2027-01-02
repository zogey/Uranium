package dev.uranium.client.metal;

import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.OptionalLong;

/**
 * M chips can't note the time between two draws. What they know is when a command buffer began and was finished, so the encoder ends one wherever somebody wants
 * to know the time, and this remembers which.
 */
final class MetalQueryPool implements GpuQueryPool {
   private static final long STATUS = Objc.selector("status");
   private static final long START_TIME = Objc.selector("GPUStartTime");
   private static final long END_TIME = Objc.selector("GPUEndTime");
   private static final double NANOSECONDS = 1.0E9;
   private final long[] commands;
   /** Nothing came before it in its frame: then it is the moment the work begins, not the one at which the frame before was done. */
   private final boolean[] isStart;

   MetalQueryPool(int size) {
      this.commands = new long[size];
      this.isStart = new boolean[size];
   }

   /** Keeps the command buffer until the next one comes to this place. 0: not known yet. */
   void set(int index, long commandBuffer, boolean isStart) {
      long old = this.commands[index];
      this.commands[index] = commandBuffer == 0L ? 0L : Objc.retain(commandBuffer);
      this.isStart[index] = isStart;
      if (old != 0L) {
         Objc.release(old);
      }
   }

   @Override
   public int size() {
      return this.commands.length;
   }

   @Override
   public OptionalLong getValue(int index) {
      long buffer = this.commands[index];
      return buffer == 0L || Objc.send(buffer, STATUS) < MetalConst.COMPLETED
         ? OptionalLong.empty()
         : OptionalLong.of((long)(Objc.getDouble(buffer, this.isStart[index] ? START_TIME : END_TIME) * NANOSECONDS));
   }

   @Override
   public OptionalLong[] getValues(int index, int count) {
      if (index + count > this.commands.length) {
         throw new IndexOutOfBoundsException(count + " values from " + index + " on are more than the " + this.commands.length + " there are");
      }

      OptionalLong[] result = new OptionalLong[count];

      for (int i = 0; i < count; i++) {
         result[i] = this.getValue(index + i);
      }

      return result;
   }

   @Override
   public void close() {
      for (int i = 0; i < this.commands.length; i++) {
         if (this.commands[i] != 0L) {
            Objc.release(this.commands[i]);
            this.commands[i] = 0L;
         }
      }
   }
}
