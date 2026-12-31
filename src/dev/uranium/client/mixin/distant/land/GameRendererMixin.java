package dev.uranium.client.mixin.distant.land;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.uranium.client.distant.DistantLand;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
   @Shadow
   @Final
   private RenderTarget mainRenderTarget;

   @Shadow
   @Final
   private GameRenderState gameRenderState;

   /** The hand is drawn over the depth of the world after this. */
   @Inject(
      method = "renderLevel",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/GameRenderer;render3dHud(Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/client/renderer/state/level/PlayerRenderState;Lnet/minecraft/client/renderer/state/OptionsRenderState;Z)V"
      ),
      require = 0
   )
   private void uranium$aim(CallbackInfo ci) {
      DistantLand.afterWorld(this.mainRenderTarget, this.gameRenderState.levelRenderState.cameraRenderState);
   }
}
