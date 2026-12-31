package dev.uranium.client.view;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import dev.uranium.Uranium;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Choices;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;

/**
 * Smooth Edges in the video settings: the mean of several frames, see {@link SteadyEdges}. It comes before effects and the HUD, so text stays sharp.
 */
public final class SmoothEdges {
   private static final String NAME = "view.smooth_edges";
   private static final Choices CHOICES = UraniumMixinPlugin.states().choices();
   /** How it is written in uranium.properties. 1 was another way that no longer exists: whoever had chosen it gets the usual one. */
   private static final int OFF = 0;
   private static final int TAA = 2;
   /** off or taa: whoever sets it decides instead of the player, at any time. For mods that smooth or scale the picture themselves, and for tests. */
   private static final String OUTSIDE = "uranium.smoothEdges";
   private static boolean on = !"false".equals(System.getProperty("uranium.enabled")) && isOnIn(CHOICES);
   private static boolean now;

   private SmoothEdges() {
   }

   static boolean isOnIn(Choices choices) {
      return choices.number(NAME, TAA) != OFF;
   }

   public static boolean isOn() {
      return on;
   }

   public static void turn(boolean on) {
      if (SmoothEdges.on == on) {
         return;
      }

      SmoothEdges.on = on;
      SteadyEdges.again();

      try {
         CHOICES.setNumber(NAME, on ? TAA : OFF);
      } catch (IOException e) {
         Uranium.LOGGER.error("Could not save the choice for smooth edges", e);
      }
   }

   private static boolean isWanted() {
      String outside = System.getProperty(OUTSIDE);
      return outside == null ? on : outside.equals("taa");
   }

   private static String name(boolean on) {
      return on ? "TAA" : "Off";
   }

   /** For reports, in English: what is chosen, and why it isn't in the picture if that is so. */
   public static String report() {
      boolean wanted = isWanted();
      String text = name(wanted) + (System.getProperty(OUTSIDE) == null ? "" : " (set from outside, the player chose " + name(on) + ")");
      if (!wanted) {
         return text;
      }

      if (SteadyEdges.isBroken()) {
         return text + ", but not in the picture: the graphics card did not take it";
      }

      return decide(Minecraft.getInstance().gameRenderer.mainRenderTarget()) ? text : text + ", but not in the picture: the world has another size than the window";
   }

   private static boolean decide(RenderTarget main) {
      return isWanted() && (System.getProperty(OUTSIDE) != null || !isSmoothedByOthers(main)) && !SteadyEdges.isBroken();
   }

   /** What is drawn in another size than the window is scaled by somebody. */
   private static boolean isSmoothedByOthers(RenderTarget main) {
      Window window = Minecraft.getInstance().getWindow();
      return main.width != window.getWidth() || main.height != window.getHeight();
   }

   /** Before anything reads the matrix that the world of this frame is drawn with. */
   public static void shift(Matrix4f projection, RenderTarget main) {
      now = decide(main);
      if (now) {
         SteadyEdges.shift(projection, main.width, main.height);
      }
   }

   /** The frame before keeps the world and two pictures as large as the window. */
   public static void leaveWorld() {
      SteadyEdges.close();
   }

   /** When the world is finished and the hand not begun. */
   public static void afterWorld(RenderTarget main, CameraRenderState camera) {
      if (now) {
         SteadyEdges.draw(main, camera);
      } else {
         SteadyEdges.close();
      }
   }
}
