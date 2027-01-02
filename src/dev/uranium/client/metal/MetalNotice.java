package dev.uranium.client.metal;

import dev.uranium.Uranium;
import dev.uranium.compat.VulkanUsers;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

/** Tells the player once, at the title screen, which of the installed mods speak to Vulkan and so can't work while the game runs on Metal. */
public final class MetalNotice {
   private static final SystemToast.SystemToastId ID = new SystemToast.SystemToastId(10000L);

   private MetalNotice() {
   }

   public static void show(Minecraft game) {
      if (MetalAccess.isOn()) {
         CompletableFuture.supplyAsync(VulkanUsers::find, Util.ioPool()).thenAcceptAsync(mods -> tell(game, mods), game);
      }
   }

   private static void tell(Minecraft game, List<String> mods) {
      if (!mods.isEmpty()) {
         String names = String.join(", ", mods);
         Uranium.LOGGER.warn("These mods use Vulkan directly and may not work with Metal: {}", names);
         SystemToast.add(game.gui.toastManager(), ID, Component.translatable("uranium.metal.mods"), Component.translatable("uranium.metal.mods.text", names));
      }
   }
}
