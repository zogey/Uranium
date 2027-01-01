package dev.uranium.client.mixin.particles.kept_light;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.uranium.client.particle.StillLight;
import dev.uranium.compat.StandsInFor;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** Around particles.light, so that its table isn't asked either. Mods with light that changes from frame to frame change one of these methods, then this part is off. */
@StandsInFor({
		"net.minecraft.client.particle.Particle.getLightCoords",
		"net.minecraft.util.LightCoordsUtil.getLightCoords",
		"net.minecraft.world.level.BlockAndLightGetter.getBrightness",
		"net.minecraft.world.level.BlockAndLightGetter.getRawBrightness",
		"net.minecraft.world.level.lighting.LevelLightEngine.getRawBrightness",
		"net.minecraft.world.level.lighting.LightEngine.getLightValue"
})
@Mixin(value = Particle.class, priority = 1100)
abstract class ParticleMixin {
	@Shadow
	protected double x;

	@Shadow
	protected double y;

	@Shadow
	protected double z;

	/** 0: never looked up. */
	@Unique
	private int uranium$lightMoment;

	@Unique
	private long uranium$lightPlace;

	@Unique
	private int uranium$light;

	@WrapMethod(method = "getLightCoords")
	private int uranium$lightOncePerMoment(float partialTick, Operation<Integer> original) {
		if (!StillLight.isOn()) {
			return original.call(partialTick);
		}

		int moment = StillLight.moment();
		long place = BlockPos.asLong(Mth.floor(this.x), Mth.floor(this.y), Mth.floor(this.z));
		if (this.uranium$lightMoment != moment || this.uranium$lightPlace != place) {
			this.uranium$light = original.call(partialTick);
			this.uranium$lightMoment = moment;
			this.uranium$lightPlace = place;
		}

		return this.uranium$light;
	}
}
