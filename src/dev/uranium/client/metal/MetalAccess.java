package dev.uranium.client.metal;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import dev.uranium.client.texture.MovingState;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** The door for the rest of Uranium to what Metal can do and the game's own interfaces have no word for. */
public final class MetalAccess {
   private static final long MEGABYTE = 1024L * 1024L;

   private MetalAccess() {
   }

   static @Nullable MetalDevice device() {
      return RenderSystem.tryGetDevice() instanceof FrontendGpuDevice frontend && frontend.backend instanceof MetalDevice metal ? metal : null;
   }

   public static boolean isOn() {
      return device() != null;
   }

   private static MetalDevice need() {
      MetalDevice device = device();
      if (device == null) {
         throw new IllegalStateException("The game doesn't run on Metal");
      }

      return device;
   }

   /** The pass that is finished for the game but still open for the card, see view.joined_passes. */
   public static @Nullable RenderPassDescriptor openPass() {
      return need().encoder().openPass();
   }

   /** Everything that is drawn from here on lies between 0 and this depth. 1 is the usual. */
   public static void depthRange(RenderPass pass, float end) {
      ((MetalRenderPass)((FrontendRenderPass)pass).backend).setDepthRange(end);
   }

   /** One moving texture with the pipeline that is bound, see MovingTextures. */
   public static void drawMoving(RenderPass pass, MovingState state, int frame, GpuBufferSlice place, GpuSampler sampler, int corners, int firstCorner) {
      ((MetalRenderPass)((FrontendRenderPass)pass).backend).drawMoving(state, frame, place, sampler, corners, firstCorner);
   }

   /** Counts the frames that were handed to the card. */
   public static long submitIndex() {
      return need().encoder().submitIndex();
   }

   /** How much the card may use before macOS begins to move things around. */
   public static long memoryMB() {
      return need().workingSet() / MEGABYTE;
   }

   public static long freeMemoryMB() {
      MetalDevice device = need();
      return Math.max(0L, device.workingSet() - device.allocated()) / MEGABYTE;
   }

   /** Outside of a render pass, in the order of everything else that is recorded. */
   public static void compute(String name, Consumer<MetalComputePass> work) {
      need().encoder().compute(name, work);
   }

   /** In the middle of a pass: it ends, the work runs and can read what was drawn, and the pass goes on. Whoever draws next sets its pipeline again. */
   public static void computeInPass(RenderPass pass, String name, Consumer<MetalComputePass> work) {
      breakPass(pass, () -> need().encoder().compute(name, work));
   }

   /** In the middle of a pass: it ends, whatever the work writes down comes next, and the pass goes on. */
   public static void breakPass(RenderPass pass, Runnable work) {
      ((MetalRenderPass)((FrontendRenderPass)pass).backend).suspend(work);
   }

   public static void copy(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long length) {
      need().encoder().copy(from, fromOffset, to, toOffset, length);
   }

   public static void later(Runnable work) {
      need().encoder().later(work);
   }

   public static void fill(GpuBufferSlice target, int value) {
      need().encoder().fill(target, value);
   }

   /** Filled with zeros. The processor can read it once the card is done. */
   public static GpuBuffer buffer(String name, @GpuBuffer.Usage int usage, long size) {
      return need().createBuffer(() -> name, usage, size);
   }

   public static long address(GpuBuffer buffer) {
      return ((MetalGpuBuffer)buffer).address();
   }
}
