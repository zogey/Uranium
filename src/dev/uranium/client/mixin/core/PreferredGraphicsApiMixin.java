package dev.uranium.client.mixin.core;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.api.device.GpuBackend;
import dev.uranium.client.metal.MetalBackend;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(PreferredGraphicsApi.class)
abstract class PreferredGraphicsApiMixin {
   /** The game takes the first one that starts. Who chose OpenGL gets OpenGL. */
   @ModifyReturnValue(method = "getBackendsToTry", at = @At("RETURN"))
   private GpuBackend[] uranium$tryMetalFirst(GpuBackend[] backends) {
      if ((Object)this == PreferredGraphicsApi.OPENGL || !MetalBackend.isWanted()) {
         return backends;
      }

      GpuBackend[] result = new GpuBackend[backends.length + 1];
      result[0] = new MetalBackend();
      System.arraycopy(backends, 0, result, 1, backends.length);
      return result;
   }
}
