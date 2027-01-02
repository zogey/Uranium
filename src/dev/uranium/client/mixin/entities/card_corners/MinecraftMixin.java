package dev.uranium.client.mixin.entities.card_corners;

import dev.uranium.client.vertex.CardCorners;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
   @Inject(method = "setLevel", at = @At("TAIL"))
   private void uranium$makeReady(ClientLevel level, CallbackInfo info) {
      CardCorners.prepare();
   }
}
