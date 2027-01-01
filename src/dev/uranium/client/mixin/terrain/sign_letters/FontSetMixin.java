package dev.uranium.client.mixin.terrain.sign_letters;

import dev.uranium.client.entity.SignLetters;
import net.minecraft.client.gui.font.FontSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Every new font and every font whose options change comes through here: from now on its letters lie elsewhere. */
@Mixin(FontSet.class)
abstract class FontSetMixin {
   @Inject(method = "resetTextures", at = @At("HEAD"))
   private void uranium$forgetLetters(CallbackInfo info) {
      SignLetters.fontsChanged();
   }
}
