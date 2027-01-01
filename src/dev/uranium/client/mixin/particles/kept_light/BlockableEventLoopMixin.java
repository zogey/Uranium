package dev.uranium.client.mixin.particles.kept_light;

import dev.uranium.client.particle.StillLight;
import net.minecraft.client.Minecraft;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlockableEventLoop.class)
abstract class BlockableEventLoopMixin {
   @Inject(method = "doRunTask", at = @At("HEAD"))
   private void uranium$aTask(CallbackInfo ci) {
      if ((Object)this instanceof Minecraft) {
         StillLight.somethingHappened();
      }
   }
}
