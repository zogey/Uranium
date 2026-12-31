package dev.uranium.client.mixin.distant.loading;

import dev.uranium.client.distant.DistantLand;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The loading screen stays until distant land is there, see LandWait. */
@Mixin(LevelLoadTracker.class)
abstract class LevelLoadTrackerMixin {
   @Inject(method = "isLevelReady", at = @At("RETURN"), cancellable = true)
   private void uranium$waitForLand(CallbackInfoReturnable<Boolean> cir) {
      if (cir.getReturnValueZ() && DistantLand.waits()) {
         cir.setReturnValue(false);
      }
   }
}
