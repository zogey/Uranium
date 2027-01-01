package dev.uranium.client.mixin.particles.kept_light;

import dev.uranium.client.particle.StillLight;
import java.util.Deque;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientLevel.class)
abstract class ClientLevelMixin {
   @Shadow
   @Final
   private Deque<Runnable> lightUpdateQueue;

   /** The game works on the light in every frame, not only in ticks. */
   @Inject(method = "update", at = @At("HEAD"))
   private void uranium$newLight(CallbackInfo ci) {
      if (!this.lightUpdateQueue.isEmpty() || ((ClientLevel)(Object)this).getChunkSource().getLightEngine().hasLightWork()) {
         StillLight.somethingHappened();
      }
   }

   /** Another mod may do this at any time. */
   @Inject(method = "setBlock", at = @At("HEAD"))
   private void uranium$newBlock(BlockPos pos, BlockState state, int flags, int limit, CallbackInfoReturnable<Boolean> cir) {
      StillLight.somethingHappened();
   }
}
