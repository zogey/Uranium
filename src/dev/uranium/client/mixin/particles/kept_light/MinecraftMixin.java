package dev.uranium.client.mixin.particles.kept_light;

import dev.uranium.client.particle.StillLight;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
	/** At its end, too: a mod may ask for a particle's light in the middle of a tick, and then the world goes on changing. */
	@Inject(method = "tick", at = {@At("HEAD"), @At("RETURN")})
	private void uranium$aTick(CallbackInfo ci) {
		StillLight.somethingHappened();
	}
}
