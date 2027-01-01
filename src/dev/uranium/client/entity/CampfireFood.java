package dev.uranium.client.entity;

import dev.uranium.compat.Additions;
import net.minecraft.client.renderer.blockentity.CampfireRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;

/** terrain.campfire_food: what all empty places on all campfires share. The game makes four of these for each fire in every frame and then draws none of them. */
public final class CampfireFood {
   public static final ItemStackRenderState NOTHING = new ItemStackRenderState();
   /** Another mod may put something there, and then each place needs its own. */
   private static final boolean GAMES_OWN = !Additions.byOthers(CampfireRenderer.class);
   private static boolean on = true;

   private CampfireFood() {
   }

   /** Only between two frames. */
   public static void use(boolean on) {
      CampfireFood.on = on;
   }

   public static boolean isOn() {
      return on && GAMES_OWN;
   }
}
