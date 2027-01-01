package dev.uranium.client.mixin.terrain.sign_letters;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.uranium.client.entity.SignLetters;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Mixin(TextFeatureRenderer.class)
abstract class TextFeatureRendererMixin extends RenderTypeFeatureRenderer<TextFeatureRenderer.Submit> {
   @WrapOperation(
      method = "buildGroup",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/feature/TextFeatureRenderer;renderText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$GlyphRenderer;Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Content$Text;)V"
      )
   )
   private void uranium$drawKeptLetters(
      Font font, @Coerce Object renderer, TextFeatureRenderer.Content.Text text, Operation<Void> original, @Local TextFeatureRenderer.Submit submit
   ) {
      if (!(text.string() instanceof SignLetters letters)) {
         original.call(font, renderer, text);
      } else if (!letters.draw(font, submit.pose(), submit.lightCoords(), text.color(), text.outlineColor(), this::getVertexBuilder)) {
         letters.eachLine(font, text.color(), text.outlineColor(), line -> original.call(font, renderer, line));
      }
   }
}
