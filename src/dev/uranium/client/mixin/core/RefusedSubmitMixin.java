package dev.uranium.client.mixin.core;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import dev.uranium.Uranium;
import dev.uranium.client.vulkan.Marks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** The game doesn't look at the answer. After a refused submit it only notices at the next wait, and nobody knows that the card never got this work. */
@Mixin(VulkanQueue.Submission.class)
abstract class RefusedSubmitMixin {
	@Unique
	private static boolean uranium$told;

	@ModifyExpressionValue(method = "close", at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/KHRSynchronization2;vkQueueSubmit2KHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I"))
	private int uranium$tell(int result) {
		if (result != 0 && !uranium$told) {
			uranium$told = true;
			Marks.keep("The graphics card refused work: " + VulkanUtils.resultToString(result));
			Uranium.LOGGER.error("The graphics card refused work: {}", VulkanUtils.resultToString(result));
		}
		return result;
	}
}
