package dev.uranium.client.mixin.terrain.sign_sides;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.uranium.client.entity.SignSides;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractSignRenderer.class)
abstract class AbstractSignRendererMixin {
   @WrapOperation(
      method = "submit(Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/blockentity/AbstractSignRenderer;submitSignText(Lnet/minecraft/client/renderer/blockentity/state/SignRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/world/level/block/entity/SignText;)V"
      )
   )
   private void uranium$notFromBehind(
      AbstractSignRenderer<?> renderer,
      SignRenderState state,
      PoseStack poses,
      SubmitNodeCollector collector,
      SignText text,
      Operation<Void> original,
      @Local(argsOnly = true) CameraRenderState camera
   ) {
      if (!SignSides.isOn() || !SignSides.facesAway(poses.last().pose(), state.blockPos, camera.pos)) {
         original.call(renderer, state, poses, collector, text);
      }
   }

   @Inject(
      method = "submitSignText",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/SignText;hasGlowingText()Z"),
      cancellable = true
   )
   private void uranium$notWithoutLetters(CallbackInfo ci, @Local FormattedCharSequence[] lines) {
      if (SignSides.isOn() && SignSides.isEmpty(lines)) {
         ci.cancel();
      }
   }
}
