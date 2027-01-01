package dev.uranium.client.mixin.core;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanUtils;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointStorage;
import dev.uranium.client.vulkan.Marks;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(VulkanCommandEncoder.class)
abstract class MarksMixin implements Marks {
	@Shadow
	@Final
	private CheckpointStorage checkpointStorage;

	@Shadow
	@Final
	private VulkanDevice device;

	@Override
	public CheckpointStorage uranium$marks() {
		return this.checkpointStorage;
	}

	/** With the names of only two submits the message is empty when the card stops before the first mark of a frame. */
	@ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension;createStorage(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;Lcom/mojang/renderpearl/backend/vulkan/VulkanQueue;I)Lcom/mojang/renderpearl/backend/vulkan/checkpoints/CheckpointExtension$CheckpointStorage;"))
	private int uranium$rememberLonger(int submits) {
		return ON ? submits + 2 : submits;
	}

	/** Windows resets a card after two seconds, sometimes with everything else. So the marks are kept after half a second of waiting already. */
	@WrapOperation(method = "submit", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;awaitSubmitCompletion(JJ)Z", ordinal = 0))
	private boolean uranium$keepMarksOfSlowWork(VulkanCommandEncoder self, long submit, long nanos, Operation<Boolean> wait) {
		if (!ON) {
			return wait.call(self, submit, nanos);
		}

		if (wait.call(self, submit, 500000000L)) {
			return true;
		}

		Marks.keep("The card has worked on one frame for half a second. The next line says where it is.");
		VulkanUtils.formatCheckpoints(this.device.checkpointExtension().retrieveCheckpoints(false));
		return wait.call(self, submit, nanos - 500000000L);
	}
}
