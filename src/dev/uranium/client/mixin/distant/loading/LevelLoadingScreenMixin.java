package dev.uranium.client.mixin.distant.loading;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.menu.page.Words;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Minecraft's own loading screen: pauses the world while it waits for distant land, and says so. */
@Mixin(LevelLoadingScreen.class)
abstract class LevelLoadingScreenMixin {
   @Inject(method = "isPauseScreen", at = @At("HEAD"), cancellable = true)
   private void uranium$pause(CallbackInfoReturnable<Boolean> cir) {
      if (DistantLand.isAwaited()) {
         cir.setReturnValue(true);
      }
   }

   @ModifyExpressionValue(
      method = "extractRenderState",
      at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;DOWNLOADING_TERRAIN_TEXT:Lnet/minecraft/network/chat/Component;")
   )
   private Component uranium$sayWhatIsMissing(Component usual) {
      return DistantLand.isAwaited()
         ? Component.literal(Words.of("uranium.loading.far_land", "multiplayer.downloadingTerrain") + " " + (int)(100.0 * DistantLand.share()) + " %")
         : usual;
   }

   @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "FIELD", target = "Lnet/minecraft/client/gui/screens/LevelLoadingScreen;smoothedProgress:F"))
   private float uranium$showHowMuch(float usual) {
      return DistantLand.isAwaited() ? (float)DistantLand.share() : usual;
   }
}
