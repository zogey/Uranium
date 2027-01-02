package dev.uranium.client.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * A few numbers that are new in every frame, written where the card reads them, as the game does it for its other ones. So there is no copy to wait for.
 * Three buffers take turns. One that was replaced in a submit is written again two submits later at the earliest, and the game never has more than
 * two submits on the way, so the card is done with it.
 */
public final class FrameUniform implements AutoCloseable {
   private static final int TURNS = 3;
   private final String name;
   private final GpuBuffer[] buffers = new GpuBuffer[TURNS];
   private int turn;
   private long writtenIn = -1L;

   public FrameUniform(String name) {
      this.name = name;
   }

   /** Nothing if this is the second time in one submit: then the buffers would come round too early, and the game's own way has to do it. */
   public @Nullable GpuBuffer write(ByteBuffer data) {
      long submit = VulkanAccess.submitIndex();
      if (submit < 0L || submit == this.writtenIn) {
         return null;
      }

      this.writtenIn = submit;
      this.turn = (this.turn + 1) % TURNS;
      GpuBuffer buffer = this.buffers[this.turn];
      if (buffer == null) {
         buffer = this.buffers[this.turn] = RenderSystem.getDevice()
            .createBuffer(() -> this.name, GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_MAP_WRITE, data.remaining());
      }

      try (var view = buffer.slice().map(false, true)) {
         view.data().put(data.duplicate());
      }

      return buffer;
   }

   @Override
   public void close() {
      for (int i = 0; i < TURNS; i++) {
         if (this.buffers[i] != null) {
            this.buffers[i].close();
            this.buffers[i] = null;
         }
      }
   }
}
