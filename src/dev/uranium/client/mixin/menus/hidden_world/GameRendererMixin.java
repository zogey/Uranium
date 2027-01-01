package dev.uranium.client.mixin.menus.hidden_world;

import dev.uranium.client.menu.page.Backdrop;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.Mixin;

/** The game has a switch of its own for frames without the world. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
	@ModifyVariable(method = "extract", at = @At("HEAD"), argsOnly = true)
	private boolean uranium$onlyDrawWhatCanBeSeen(boolean withWorld) {
		return withWorld && !(Backdrop.worldHidden = Backdrop.hidesWorld());
	}
}
