package dev.uranium.client.mixin.terrain.sign_letters;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.uranium.client.entity.SignLetters;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.blockentity.state.SignRenderState;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(AbstractSignRenderer.class)
abstract class AbstractSignRendererMixin {
   @ModifyExpressionValue(
      method = "submitSignText",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/world/level/block/entity/SignText;getRenderMessages(ZLjava/util/function/Function;)[Lnet/minecraft/util/FormattedCharSequence;"
      )
   )
   private FormattedCharSequence[] uranium$asOne(FormattedCharSequence[] lines, SignRenderState state, PoseStack poses, SubmitNodeCollector collector, SignText text) {
      return SignLetters.of(text, lines, state.textLineHeight, collector);
   }

   /** The kept letters know their places. */
   @WrapOperation(
      method = "submitSignText",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Font;width(Lnet/minecraft/util/FormattedCharSequence;)I")
   )
   private int uranium$noNeedToMeasure(Font font, FormattedCharSequence line, Operation<Integer> original) {
      return line instanceof SignLetters ? 0 : original.call(font, line);
   }
}
