package dev.uranium.client.mixin.terrain.sign_letters;

import dev.uranium.client.entity.SignLetters;
import net.minecraft.world.level.block.entity.SignText;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(SignText.class)
abstract class SignTextMixin implements SignLetters.Holder {
   @Unique
   private @Nullable SignLetters uranium$letters;

   @Override
   public @Nullable SignLetters uranium$letters() {
      return this.uranium$letters;
   }

   @Override
   public void uranium$keepLetters(SignLetters letters) {
      this.uranium$letters = letters;
   }
}
