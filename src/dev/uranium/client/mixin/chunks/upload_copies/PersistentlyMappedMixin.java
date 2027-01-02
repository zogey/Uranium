package dev.uranium.client.mixin.chunks.upload_copies;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Three times 32 MB belong into the computer's memory, not into that of a graphics card with 6 GB. */
@Mixin(targets = "com.mojang.blaze3d.vertex.StagingBuffer$PersistentlyMapped")
abstract class PersistentlyMappedMixin {
   @ModifyArg(
      method = "<init>",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/MappableRingBuffer;<init>(Ljava/util/function/Supplier;II)V"),
      index = 1
   )
   private int uranium$inTheComputer(int usage) {
      return VulkanAccess.isModern() ? usage | GpuBuffer.USAGE_HINT_CLIENT_STORAGE : usage;
   }
}
