package dev.uranium.client.mixin.particles.kept_light;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.uranium.client.particle.StillLight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
abstract class PacketMixin {
   /** The server of a world of your own uses the same class on its own thread. */
   @Inject(method = "handle", at = @At("HEAD"))
   private void uranium$aPacket(CallbackInfo ci) {
      if (RenderSystem.isOnRenderThread()) {
         StillLight.somethingHappened();
      }
   }
}
