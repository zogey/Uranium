package dev.uranium.client.mixin.chunks.upload_copies;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.vertex.StagingBuffer;
import dev.uranium.client.chunk.StagingPlaces;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(StagingBuffer.class)
abstract class StagingBufferMixin implements StagingPlaces {
   @Shadow
   private int nextWriteOffset;
   @Shadow
   private int usedBufferCount;
   @Unique
   private final AtomicInteger uranium$copying = new AtomicInteger();
   @Unique
   private boolean uranium$shut;

   @Shadow
   protected abstract ByteBuffer getWriteBuffer();

   /**
    * The game knows two ways: into its own memory, and from there the render thread copies everything a second time, or straight into memory that the
    * graphics card can read. For Vulkan it takes the first one. The second one leaves nothing to the render thread but the command.
    */
   @ModifyExpressionValue(
      method = "create",
      at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/HintsAndWorkarounds;writeToBufferIsSlow()Z")
   )
   private static boolean uranium$onlyOneCopy(boolean slow) {
      return slow || VulkanAccess.isModern();
   }

   /**
    * There are three such buffers. The game goes on to the next one after every frame with new meshes, and would have to wait for the card
    * if that one is still being read. Behind what was written there is room for more, so it stays until a quarter is full.
    */
   @Inject(method = "tryClearAndRotate", at = @At("HEAD"), cancellable = true)
   private void uranium$notYet(CallbackInfo ci) {
      if (this.uranium$isCardMemory() && this.nextWriteOffset < this.getWriteBuffer().capacity() / 4) {
         ci.cancel();
      }
   }

   @Unique
   private boolean uranium$isCardMemory() {
      return ((Object)this).getClass().getName().endsWith("$PersistentlyMapped");
   }

   @Override
   public long uranium$reserve(ByteBuffer[] meshes, StagingBuffer.@Nullable BufferHandle[] handles) {
      ByteBuffer memory = this.getWriteBuffer();
      int offset = this.nextWriteOffset;
      int size = 0;

      for (ByteBuffer mesh : meshes) {
         size += mesh.remaining();
      }

      if (size > memory.capacity() - offset) {
         return 0L;
      }

      long address = MemoryUtil.memAddress0(memory) + offset;

      for (int i = 0; i < meshes.length; i++) {
         handles[i] = ((StagingBuffer)(Object)this).new BufferHandle(offset, meshes[i].remaining());
         offset += meshes[i].remaining();
      }

      // As long as one of them is used, the buffer doesn't begin again from the front.
      this.usedBufferCount += meshes.length;
      this.nextWriteOffset = offset;
      this.uranium$copying.incrementAndGet();
      return address;
   }

   @Override
   public void uranium$copied() {
      this.uranium$copying.decrementAndGet();
   }

   @Override
   public void uranium$shut() {
      this.uranium$shut = true;

      while (this.uranium$copying.get() > 0) {
         Thread.onSpinWait();
      }
   }

   @Override
   public boolean uranium$isShut() {
      return this.uranium$shut;
   }

   @Override
   public int uranium$size() {
      return this.getWriteBuffer().capacity();
   }
}
