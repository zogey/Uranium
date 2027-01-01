package dev.uranium.client.mixin.menus.hidden_world;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import dev.uranium.client.menu.page.Backdrop;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Without the world a frame costs next to nothing, and the card made thousands a second of a menu that stands still. The game's own menus outside of a world have the same limit. */
@Mixin(FramerateLimitTracker.class)
abstract class FramerateLimitTrackerMixin {
	@ModifyReturnValue(method = "getFramerateLimit", at = @At("RETURN"))
	private int uranium$calmMenu(int limit) {
		return Backdrop.worldHidden && Minecraft.getInstance().isPaused() ? Math.min(limit, 60) : limit;
	}
}
