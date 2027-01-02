package dev.uranium.client.sky;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import dev.uranium.client.vulkan.VulkanAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.dimension.DimensionType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;

/**
 * sky.small_veil: below the horizon the game lays the color of the fog over the sky, with an arc sine for every pixel of the picture. The picture was
 * emptied to the very same color just before, so this only changes something where the sun or the moon is. By day that is a small box or nothing at all.
 * With stars or a sunset the veil stays as large as it is.
 */
public final class VeilArea {
   static final int NOTHING = 0;
   static final int BOX = 1;
   static final int EVERYTHING = 2;
   private static final int BODIES = 2;
   /** Pixels around the box, for the rounding of the corners. */
   private static final int MARGIN = 2;
   /** A corner closer to the plane of the eye than this can't be divided by. */
   private static final float NEAR = 1.0E-3F;
   /** Asking the resource packs takes time, and they change behind a loading screen. */
   private static final int ASK_EVERY = 100;
   private static final String[] SHADERS = {
      "shaders/core/sky_occluder.vsh", "shaders/core/sky_occluder.fsh", "shaders/core/position_tex.vsh", "shaders/include/fullscreen_triangle.glsl"
   };
   private static final Matrix4f[] SEEN = {new Matrix4f(), new Matrix4f()};
   private static final int[][] BOXES = new int[BODIES][4];
   private static final Matrix4f WHOLE = new Matrix4f();
   private static final Vector4f CORNER = new Vector4f();
   private static int seen;
   private static boolean whole = true;
   private static int frames;
   private static boolean ownShaders;
   /** Only Turns sets it, between two frames. */
   private static boolean resting;

   private VeilArea() {
   }

   public static void use(boolean on) {
      resting = !on;
   }

   /** The sky begins. */
   public static void begin(SkyRenderState state) {
      seen = 0;
      // Under water and below the world the veil begins above the horizon, there it covers the blue as well.
      whole = resting || state.skybox != DimensionType.Skybox.OVERWORLD || state.occluderStartAngle > 0.0F || state.occluderEndAngle > 0.0F
         || state.starBrightness > 0.0F || state.sunriseAndSunsetColor.w() > 0.0F;
   }

   /** The sun or the moon was placed here, a square from -1 to 1 in x and z. */
   public static void body(Matrix4fc place) {
      if (seen < BODIES) {
         SEEN[seen].set(place);
      }

      seen++;
   }

   /** Lays the veil only over what was drawn. False: the game's way. */
   public static boolean draw(RenderPass pass, Vector4f fog, Runnable veil) {
      // Something else than the sun and the moon was placed, or somebody calls this alone.
      if (whole || seen != BODIES || fog.w != 1.0F || !(pass instanceof FrontendRenderPass frontend) || !VulkanAccess.isModern()
         || !VulkanAccess.hasLevelProjection() || !hasOwnShaders()) {
         return false;
      }

      int width = frontend.attachmentTextureViews.getFirst().getWidth(0);
      int height = frontend.attachmentTextureViews.getFirst().getHeight(0);
      VulkanAccess.levelProjection(WHOLE.identity(), WHOLE);
      int first = box(WHOLE, SEEN[0], width, height, BOXES[0]);
      int second = box(WHOLE, SEEN[1], width, height, BOXES[1]);
      // Laid twice over one place it would be thicker there.
      if (first == EVERYTHING || second == EVERYTHING || first == BOX && second == BOX && meet(BOXES[0], BOXES[1])) {
         return false;
      }

      if (first == BOX || second == BOX) {
         try {
            if (first == BOX) {
               lay(pass, BOXES[0], veil);
            }

            if (second == BOX) {
               lay(pass, BOXES[1], veil);
            }
         } finally {
            pass.disableScissor();
         }
      }

      return true;
   }

   private static void lay(RenderPass pass, int[] box, Runnable veil) {
      pass.enableScissor(box[0], box[1], box[2] - box[0], box[3] - box[1]);
      veil.run();
   }

   static boolean meet(int[] a, int[] b) {
      return a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3];
   }

   /** Fills low x, low y, high x, high y with the pixels that the square can touch. */
   static int box(Matrix4fc projection, Matrix4fc place, int width, int height, int[] out) {
      float lowX = Float.POSITIVE_INFINITY;
      float lowY = Float.POSITIVE_INFINITY;
      float highX = Float.NEGATIVE_INFINITY;
      float highY = Float.NEGATIVE_INFINITY;
      int behind = 0;

      for (int i = 0; i < 4; i++) {
         projection.transform(place.transform(CORNER.set((i & 1) * 2 - 1, 0.0F, (i & 2) - 1, 1.0F)));
         if (!(CORNER.w > NEAR)) {
            behind++;
         } else {
            lowX = Math.min(lowX, CORNER.x / CORNER.w);
            lowY = Math.min(lowY, CORNER.y / CORNER.w);
            highX = Math.max(highX, CORNER.x / CORNER.w);
            highY = Math.max(highY, CORNER.y / CORNER.w);
         }
      }

      if (behind > 0) {
         return behind == 4 && CORNER.w == CORNER.w ? NOTHING : EVERYTHING;
      }

      out[0] = pixel(lowX, width, -MARGIN);
      out[1] = pixel(lowY, height, -MARGIN);
      out[2] = pixel(highX, width, MARGIN + 1);
      out[3] = pixel(highY, height, MARGIN + 1);
      return out[0] < out[2] && out[1] < out[3] ? BOX : NOTHING;
   }

   private static int pixel(float at, int size, int more) {
      return Math.clamp((long)Math.floor((at + 1.0) * 0.5 * size) + more, 0, size);
   }

   private static boolean hasOwnShaders() {
      if (frames++ % ASK_EVERY == 0) {
         ownShaders = true;

         for (String file : SHADERS) {
            ownShaders &= Minecraft.getInstance()
               .getResourceManager()
               .getResource(Identifier.withDefaultNamespace(file))
               .map(resource -> resource.sourcePackId().equals("vanilla"))
               .orElse(false);
         }
      }

      return ownShaders;
   }
}
