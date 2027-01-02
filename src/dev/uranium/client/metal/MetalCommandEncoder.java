package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import dev.uranium.Uranium;
import dev.uranium.client.vulkan.DepthClears;
import dev.uranium.client.vulkan.PassJoint;
import dev.uranium.mixin.UraniumMixinPlugin;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Writes down a frame. Metal looks itself which command needs the result of an earlier one, so there are no barriers in here. It doesn't keep what the
 * commands use, though: everything that is closed goes through {@link #releaseLater} and lives until the card is done with it.
 */
final class MetalCommandEncoder implements CommandEncoderBackend {
   private static final long NEW_QUEUE = Objc.selector("newCommandQueue");
   private static final long NEW_EVENT = Objc.selector("newSharedEvent");
   private static final long SET_SIGNALED = Objc.selector("setSignaledValue:");
   private static final long GET_SIGNALED = Objc.selector("signaledValue");
   static final long WAIT = Objc.selector("waitUntilSignaledValue:timeoutMS:");
   private static final long COMMAND_BUFFER = Objc.selector("commandBufferWithUnretainedReferences");
   private static final long SIGNAL = Objc.selector("encodeSignalEvent:value:");
   private static final long COMMIT = Objc.selector("commit");
   private static final long WAIT_COMPLETED = Objc.selector("waitUntilCompleted");
   private static final long STATUS = Objc.selector("status");
   private static final long ERROR = Objc.selector("error");
   private static final long BLIT = Objc.selector("blitCommandEncoder");
   private static final long COMPUTE = Objc.selector("computeCommandEncoder");
   private static final long FILL = Objc.selector("fillBuffer:range:value:");
   private static final long RENDER = Objc.selector("renderCommandEncoderWithDescriptor:");
   private static final long END = Objc.selector("endEncoding");
   private static final long COPY_BUFFER = Objc.selector("copyFromBuffer:sourceOffset:toBuffer:destinationOffset:size:");
   private static final long COPY_TO_TEXTURE = Objc.selector(
      "copyFromBuffer:sourceOffset:sourceBytesPerRow:sourceBytesPerImage:sourceSize:toTexture:destinationSlice:destinationLevel:destinationOrigin:"
   );
   private static final long COPY_FROM_TEXTURE = Objc.selector(
      "copyFromTexture:sourceSlice:sourceLevel:sourceOrigin:sourceSize:toBuffer:destinationOffset:destinationBytesPerRow:destinationBytesPerImage:"
   );
   private static final long COPY_TEXTURE = Objc.selector(
      "copyFromTexture:sourceSlice:sourceLevel:sourceOrigin:sourceSize:toTexture:destinationSlice:destinationLevel:destinationOrigin:"
   );
   /** The first submit has this number, the one before counts as done. So a fence can always be compared. */
   private static final long FIRST = 2L;
   private static final boolean JOINED_PASSES = UraniumMixinPlugin.states().isOn("view.joined_passes");
   private static final boolean DEPTH_CLEARS = UraniumMixinPlugin.states().isOn("terrain.depth_clears");
   private static final long PATIENCE_MS = 5000L;
   private static final long LAST_CHANCE_MS = 1000L;
   private static final long FOREVER_MS = 86_400_000L;
   private static final int TOLD_ERRORS = 10;
   private static final long TEXTURE_ALIGNMENT = 16L;
   private static final long BUFFER_ALIGNMENT = 4L;
   private final MetalDevice device;
   private final long queue;
   private final long event;
   private final MetalTransientMemory memory;
   private final Object lock = new Object();
   private long submit = FIRST;
   private long completed = FIRST - 1L;
   private long commands;
   private long blit;
   /** The last one the card got. Kept to ask it for an error or for the time. */
   private long committed;
   /** The last one of the submit before, which is the one we wait for. */
   private long awaitedCommands;
   private @Nullable MetalRenderPass pass;
   /** Finished for the game, not yet for the card. Anything else that is written down ends it. */
   private @Nullable MetalRenderPass open;
   /** How the pass began that is drawn now or still open. */
   private @Nullable RenderPassDescriptor began;
   private Leftovers now = new Leftovers();
   private Leftovers before = new Leftovers();
   private int errors;
   /** Since the last submit. */
   private boolean committedSomething;
   /** Times that were asked for before anything was written down in this frame. */
   private final List<MetalRenderPass.Stamp> starting = new ArrayList<>();

   MetalCommandEncoder(MetalDevice device) {
      this.device = device;
      this.queue = Objc.send(device.handle(), NEW_QUEUE);
      this.event = Objc.send(device.handle(), NEW_EVENT);
      Objc.send(this.event, SET_SIGNALED, this.completed);
      this.memory = new MetalTransientMemory(device, this);
   }

   /** For things that are closed while the card may still use them. Also called by threads that build chunks. */
   void releaseLater(long object) {
      synchronized (this.lock) {
         this.now.objects.add(object);
      }
   }

   void later(Runnable work) {
      synchronized (this.lock) {
         this.now.work.add(work);
      }
   }

   long commands() {
      if (this.commands == 0L) {
         long pool = Objc.openPool();

         try {
            this.commands = Objc.retain(Objc.send(this.queue, COMMAND_BUFFER));
         } finally {
            Objc.closePool(pool);
         }
      }

      return this.commands;
   }

   private long blit() {
      if (this.pass != null) {
         throw new IllegalStateException("Cannot copy while inside RenderPass");
      }

      this.endOpen();
      if (this.blit == 0L) {
         long pool = Objc.openPool();

         try {
            this.blit = Objc.retain(Objc.send(this.commands(), BLIT));
         } finally {
            Objc.closePool(pool);
         }
      }

      return this.blit;
   }

   void endBlit() {
      if (this.blit != 0L) {
         Objc.send(this.blit, END);
         Objc.release(this.blit);
         this.blit = 0L;
      }
   }

   private void endOpen() {
      MetalRenderPass ended = this.open;
      if (ended != null) {
         this.open = null;
         ended.end();
      }
   }

   @Nullable RenderPassDescriptor openPass() {
      return this.open == null ? null : this.began;
   }

   /** An encoder for this descriptor. Whoever gets it ends and releases it. */
   long render(long descriptor) {
      this.endOpen();
      this.endBlit();
      long pool = Objc.openPool();

      try {
         long result = Objc.send(this.commands(), RENDER, descriptor);
         if (result == 0L) {
            throw new IllegalStateException("Metal refused a render pass");
         }

         return Objc.retain(result);
      } finally {
         Objc.closePool(pool);
      }
   }

   static void end(long encoder) {
      Objc.send(encoder, END);
      Objc.release(encoder);
   }

   long submitIndex() {
      return this.submit;
   }

   /** While a pass is interrupted, everything can be written down that can't inside of one. */
   void without(MetalRenderPass interrupted, Runnable work) {
      this.pass = null;

      try {
         work.run();
      } finally {
         this.endBlit();
         this.pass = interrupted;
      }
   }

   void compute(String name, Consumer<MetalComputePass> work) {
      if (this.pass != null) {
         throw new IllegalStateException("Cannot compute while inside RenderPass");
      }

      this.endOpen();
      this.endBlit();
      long pool = Objc.openPool();
      long compute;

      try {
         compute = Objc.retain(Objc.send(this.commands(), COMPUTE));
      } finally {
         Objc.closePool(pool);
      }

      try {
         if (this.device.isDebuggingEnabled()) {
            Objc.label(compute, name);
         }

         work.accept(new MetalComputePass(compute));
      } finally {
         end(compute);
      }
   }

   /** One byte again and again. */
   void fill(GpuBufferSlice target, int value) {
      Objc.send(this.blit(), FILL, ((MetalGpuBuffer)target.buffer()).handle(), target.offset(), target.length(), value);
   }

   private void commit() {
      this.endOpen();
      this.endBlit();
      long buffer = this.commands();
      Objc.send(buffer, COMMIT);
      this.committedSomething = true;
      this.starting.forEach(stamp -> ((MetalQueryPool)stamp.pool()).set(stamp.index(), buffer, true));
      this.starting.clear();
      if (this.committed != 0L) {
         Objc.release(this.committed);
      }

      this.committed = buffer;
      this.commands = 0L;
   }

   @Override
   public void submit() {
      if (this.pass != null) {
         throw new IllegalStateException("Cannot submit while inside RenderPass");
      }

      // A frame that isn't shown, in a minimized window, has nothing behind its last pass that would end it.
      this.endOpen();
      this.endBlit();
      this.memory.endSubmit();
      Objc.send(this.commands(), SIGNAL, this.event, this.submit);
      this.commit();
      this.committedSomething = false;
      this.submit++;
      long awaited = this.submit - 2L;
      if (!this.await(awaited, PATIENCE_MS)) {
         Uranium.LOGGER.warn("The graphics card needs more than {} ms for a frame, waiting a little longer", PATIENCE_MS);
         if (!this.await(awaited, LAST_CHANCE_MS)) {
            long stuck = this.awaitedCommands;
            throw new IllegalStateException("Metal didn't finish a frame within 6 s: " + (stuck == 0L ? "nothing known" : Objc.describe(Objc.send(stuck, ERROR))));
         }
      }

      this.finishAwaited();
      Leftovers done;
      synchronized (this.lock) {
         done = this.before;
         this.before = this.now;
         this.now = new Leftovers();
      }

      done.clear();
   }

   /** The card tells the event first and Metal a moment later. Only after that it lets go of what the commands used. */
   private void finishAwaited() {
      if (this.awaitedCommands != 0L) {
         Objc.send(this.awaitedCommands, WAIT_COMPLETED);
         if (this.errors < TOLD_ERRORS && Objc.send(this.awaitedCommands, STATUS) == MetalConst.FAILED) {
            this.errors++;
            Uranium.LOGGER.error("Metal couldn't finish a frame: {}", Objc.describe(Objc.send(this.awaitedCommands, ERROR)));
         }

         Objc.release(this.awaitedCommands);
      }

      this.awaitedCommands = Objc.retain(this.committed);
   }

   private boolean await(long number, long milliseconds) {
      if (this.completed >= number) {
         return true;
      }

      if (Objc.send(this.event, GET_SIGNALED) >= number || milliseconds != 0L && Objc.isTrue(Objc.send(this.event, WAIT, number, milliseconds))) {
         this.completed = Math.max(this.completed, number);
         return true;
      }

      return false;
   }

   void close() {
      this.memory.endSubmit();
      this.commit();
      Objc.send(this.committed, WAIT_COMPLETED);
      this.before.clear();
      this.now.clear();
      this.memory.close();
      this.now.clear();
      if (this.awaitedCommands != 0L) {
         Objc.release(this.awaitedCommands);
      }

      Objc.release(this.committed);
      Objc.release(this.event);
      Objc.release(this.queue);
   }

   @Override
   public TransientMemory transientMemory() {
      return this.memory;
   }

   @Override
   public RenderPassBackend createRenderPass(RenderPassDescriptor descriptor) {
      RenderPassDescriptor next = DEPTH_CLEARS ? DepthClears.join(descriptor, this::clearNow) : descriptor;
      if (this.open != null && PassJoint.fits(this.began, next)) {
         this.pass = this.open;
         this.open = null;
         this.pass.goOn(next);
      } else {
         this.endOpen();
         this.endBlit();
         this.pass = new MetalRenderPass(this.device, this, next);
      }

      this.began = next;
      return this.pass;
   }

   @Override
   public void submitRenderPass() {
      MetalRenderPass ended = this.pass;
      if (ended == null) {
         throw new IllegalStateException("Cannot submit a renderpass if one hasn't been started!");
      }

      this.pass = null;
      if (JOINED_PASSES && ended.timestamps().isEmpty() && PassJoint.canStayOpen(this.began)) {
         this.open = ended;
         return;
      }

      ended.end();
      ended.timestamps().forEach(stamp -> this.writeTimestamp(stamp.pool(), stamp.index()));
   }

   private void clear(@Nullable GpuTexture color, @Nullable Vector4fc clearColor, @Nullable GpuTexture depth, double clearDepth) {
      GpuTexture first = color != null ? color : depth;

      for (int level = 0; level < first.getMipLevels(); level++) {
         MetalPassDescriptor descriptor = new MetalPassDescriptor();

         try {
            if (color != null) {
               descriptor.color(0, ((MetalGpuTexture)color).handle(), level, MetalConst.CLEAR, MetalConst.STORE);
               descriptor.clearColor(0, clearColor);
            }

            if (depth != null) {
               long texture = ((MetalGpuTexture)depth).handle();
               descriptor.depth(texture, level, MetalConst.CLEAR, MetalConst.STORE);
               descriptor.clearDepth(clearDepth);
               if (depth.getFormat().hasStencilAspect()) {
                  descriptor.stencil(texture, level, MetalConst.LOAD, MetalConst.STORE);
               }
            }

            end(this.render(descriptor.handle()));
         } finally {
            descriptor.close();
         }
      }
   }

   @Override
   public void clearColorTexture(GpuTexture colorTexture, Vector4fc clearColor) {
      this.clear(colorTexture, clearColor, null, 0.0);
   }

   @Override
   public void clearColorAndDepthTextures(GpuTexture colorTexture, Vector4fc clearColor, GpuTexture depthTexture, double clearDepth) {
      DepthClears.forget(depthTexture);
      if (colorTexture.getWidth(0) == depthTexture.getWidth(0) && colorTexture.getHeight(0) == depthTexture.getHeight(0)) {
         this.clear(colorTexture, clearColor, depthTexture, clearDepth);
      } else {
         this.clear(colorTexture, clearColor, null, 0.0);
         this.clear(null, null, depthTexture, clearDepth);
      }
   }

   @Override
   public void clearDepthTexture(GpuTexture depthTexture, double clearDepth) {
      if (!DEPTH_CLEARS || !DepthClears.postpone(depthTexture, clearDepth)) {
         this.clearNow(depthTexture, clearDepth);
      }
   }

   private void clearNow(GpuTexture depth, double value) {
      this.clear(null, null, depth, value);
   }

   /** Before a copy, a clear of terrain.depth_clears that still waits has to be there. */
   private void catchUp(GpuTexture used) {
      if (DEPTH_CLEARS) {
         DepthClears.catchUp(used, this::clearNow);
      }
   }

   @Override
   public void clearStencilTexture(GpuTexture stencilTexture, byte clearStencil) {
      long texture = ((MetalGpuTexture)stencilTexture).handle();

      for (int level = 0; level < stencilTexture.getMipLevels(); level++) {
         MetalPassDescriptor descriptor = new MetalPassDescriptor();

         try {
            if (stencilTexture.getFormat().hasDepthAspect()) {
               descriptor.depth(texture, level, MetalConst.LOAD, MetalConst.STORE);
            }

            descriptor.stencil(texture, level, MetalConst.CLEAR, MetalConst.STORE);
            descriptor.clearStencil(clearStencil & 0xFF);
            end(this.render(descriptor.handle()));
         } finally {
            descriptor.close();
         }
      }
   }

   @Override
   public void writeToBuffer(GpuBufferSlice destination, ByteBuffer data) {
      if (data.hasRemaining()) {
         // Not straight into the buffer: the card may still be drawing the last frame with what is in there.
         GpuBufferSlice staged = this.memory.uploadStaging(data, BUFFER_ALIGNMENT, GpuBuffer.USAGE_COPY_SRC);
         this.copy(staged, destination, data.remaining());
      }
   }

   @Override
   public void copyToBuffer(GpuBufferSlice source, GpuBufferSlice target) {
      if (source.length() > 0L) {
         this.copy(source, target, source.length());
      }
   }

   private void copy(GpuBufferSlice source, GpuBufferSlice target, long length) {
      this.copy(source.buffer(), source.offset(), target.buffer(), target.offset(), length);
   }

   void copy(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long length) {
      Objc.quick(this.blit(), COPY_BUFFER, ((MetalGpuBuffer)from).handle(), fromOffset, ((MetalGpuBuffer)to).handle(), toOffset, length);
   }

   @Override
   public void writeToTexture(GpuTexture destination, ByteBuffer source, int mipLevel, int layer, int x, int y, int width, int height) {
      if (width > 0 && height > 0) {
         GpuBufferSlice staged = this.memory.uploadStaging(source, TEXTURE_ALIGNMENT, GpuBuffer.USAGE_COPY_SRC);
         this.toTexture(staged.buffer(), staged.offset(), width, destination, x, y, width, height, mipLevel, layer);
      }
   }

   @Override
   public void copyBufferToTexture(
      GpuBufferSlice source,
      int sourceX,
      int sourceY,
      int sourceWidth,
      int sourceHeight,
      GpuTexture destination,
      int destinationX,
      int destinationY,
      int copyWidth,
      int copyHeight,
      int mipLevel,
      int layer
   ) {
      if (copyWidth > 0 && copyHeight > 0) {
         long skipped = (sourceX + (long)sourceY * sourceWidth) * destination.getFormat().blockSize();
         this.toTexture(
            source.buffer(), source.offset() + skipped, sourceWidth, destination, destinationX, destinationY, copyWidth, copyHeight, mipLevel, layer
         );
      }
   }

   private void toTexture(
      GpuBuffer source, long offset, int rowWidth, GpuTexture destination, int x, int y, int width, int height, int mipLevel, int layer
   ) {
      this.catchUp(destination);
      long row = (long)rowWidth * destination.getFormat().blockSize();

      try (MemoryStack stack = MemoryStack.stackPush()) {
         long size = MemoryUtil.memAddress(stack.longs(width, height, 1L));
         long origin = MemoryUtil.memAddress(stack.longs(x, y, 0L));
         Objc.send(
            this.blit(),
            COPY_TO_TEXTURE,
            ((MetalGpuBuffer)source).handle(),
            offset,
            row,
            row * height,
            size,
            ((MetalGpuTexture)destination).handle(),
            layer,
            mipLevel,
            origin
         );
      }
   }

   @Override
   public void copyTextureToBuffer(GpuTexture source, GpuBuffer destination, long offset, int mipLevel, int x, int y, int width, int height) {
      if (width <= 0 || height <= 0) {
         return;
      }

      this.catchUp(source);
      long row = (long)width * source.getFormat().blockSize();

      try (MemoryStack stack = MemoryStack.stackPush()) {
         long size = MemoryUtil.memAddress(stack.longs(width, height, 1L));
         long origin = MemoryUtil.memAddress(stack.longs(x, y, 0L));
         Objc.send(
            this.blit(),
            COPY_FROM_TEXTURE,
            ((MetalGpuTexture)source).handle(),
            0L,
            mipLevel,
            origin,
            size,
            ((MetalGpuBuffer)destination).handle(),
            offset,
            row,
            row * height
         );
      }
   }

   @Override
   public void copyTextureToTexture(
      GpuTexture source, GpuTexture destination, int mipLevel, int destX, int destY, int sourceX, int sourceY, int width, int height
   ) {
      if (width <= 0 || height <= 0) {
         return;
      }

      this.catchUp(source);
      this.catchUp(destination);
      GpuFormat format = source.getFormat();
      if (format != destination.getFormat()) {
         // Vulkan copies between formats of the same size, Metal only on the way over a buffer.
         GpuBufferSlice between = this.memory
            .allocateGpu((long)width * height * format.blockSize(), TEXTURE_ALIGNMENT, GpuBuffer.USAGE_COPY_SRC | GpuBuffer.USAGE_COPY_DST);
         this.copyTextureToBuffer(source, between.buffer(), between.offset(), mipLevel, sourceX, sourceY, width, height);
         this.toTexture(between.buffer(), between.offset(), width, destination, destX, destY, width, height, mipLevel, 0);
         return;
      }

      try (MemoryStack stack = MemoryStack.stackPush()) {
         long size = MemoryUtil.memAddress(stack.longs(width, height, 1L));
         long from = MemoryUtil.memAddress(stack.longs(sourceX, sourceY, 0L));
         long to = MemoryUtil.memAddress(stack.longs(destX, destY, 0L));
         Objc.send(
            this.blit(),
            COPY_TEXTURE,
            ((MetalGpuTexture)source).handle(),
            0L,
            mipLevel,
            from,
            size,
            ((MetalGpuTexture)destination).handle(),
            0L,
            mipLevel,
            to
         );
      }
   }

   @Override
   public GpuFence createFence() {
      long number = this.submit;
      return new GpuFence() {
         private boolean done;

         @Override
         public boolean awaitCompletion(long timeoutNS) {
            if (!this.done) {
               if (number == MetalCommandEncoder.this.submit) {
                  if (timeoutNS == 0L) {
                     return false;
                  }

                  throw new IllegalStateException("Cannot wait on a fence for the current submit");
               }

               // less than a millisecond is still more than not waiting at all, and a negative number means for ever
               long milliseconds = timeoutNS < 0L ? FOREVER_MS : (timeoutNS + 999_999L) / 1_000_000L;
               this.done = MetalCommandEncoder.this.await(number, milliseconds);
            }

            return this.done;
         }

         @Override
         public void close() {
            this.done = true;
         }
      };
   }

   /** Everything up to here goes to the card now. When it is done with that is the time that was asked for. */
   @Override
   public void writeTimestamp(GpuQueryPool pool, int index) {
      if (this.pass != null) {
         this.pass.writeTimestamp(pool, index);
         return;
      }

      if (this.commands == 0L && !this.committedSomething) {
         ((MetalQueryPool)pool).set(index, 0L, true);
         this.starting.add(new MetalRenderPass.Stamp(pool, index));
         return;
      }

      if (this.commands != 0L) {
         this.commit();
      }

      ((MetalQueryPool)pool).set(index, this.committed, false);
   }

   private static final class Leftovers {
      private final LongArrayList objects = new LongArrayList();
      private final List<Runnable> work = new ArrayList<>();

      private void clear() {
         // what runs here may leave something itself, that goes into the next list
         List<Runnable> waiting = List.copyOf(this.work);
         this.work.clear();
         waiting.forEach(Runnable::run);

         for (int i = 0; i < this.objects.size(); i++) {
            Objc.release(this.objects.getLong(i));
         }

         this.objects.clear();
      }
   }
}
