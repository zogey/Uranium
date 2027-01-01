package dev.uranium.client.mixin.core;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import dev.uranium.client.vulkan.Marks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(VulkanUtils.class)
abstract class KeptMarksMixin {
	@ModifyReturnValue(method = "formatCheckpoints", at = @At("RETURN"))
	private static String uranium$keep(String marks) {
		Marks.keep(marks);
		return marks;
	}
}
