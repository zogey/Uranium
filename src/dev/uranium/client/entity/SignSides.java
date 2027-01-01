package dev.uranium.client.entity;

import dev.uranium.compat.Additions;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

/** terrain.sign_sides: which sides of a sign show nothing. The card leaves out letters that are seen from behind, and a line without a letter draws nothing. */
public final class SignSides {
   /** With view bobbing the eye is up to about 0.12 blocks beside the camera's place, and the letters are not exactly in one plane. */
   private static final float BESIDE = 0.25F;
   /** Seen nearly edge-on (under 3.6 degrees) a letter is so thin that the card's rounding decides, so the card is asked. */
   private static final float EDGE_ON = 0.0625F;
   /** What another mod draws on a sign may be there for an empty side, too, or be seen from behind. */
   private static final boolean GAMES_OWN = !Additions.byOthers(AbstractSignRenderer.class);
   private static boolean on = true;

   private SignSides() {
   }

   /** Only between two frames. */
   public static void use(boolean on) {
      SignSides.on = on;
   }

   public static boolean isOn() {
      return on && GAMES_OWN;
   }

   /** @param pose of the text, as it is handed in: letters run along x and down along y */
   public static boolean facesAway(Matrix4fc pose, BlockPos block, Vec3 camera) {
      float x = pose.m30();
      float y = pose.m31();
      float z = pose.m32();
      // Somebody draws a sign elsewhere than in the world around the camera, in a menu for example: then the eye isn't at 0 0 0.
      if (Math.abs(block.getX() - camera.x - x) > 2.0 || Math.abs(block.getY() - camera.y - y) > 2.0 || Math.abs(block.getZ() - camera.z - z) > 2.0) {
         return false;
      }

      // down x right: points to where the letters can be read from
      float nx = pose.m11() * pose.m02() - pose.m12() * pose.m01();
      float ny = pose.m12() * pose.m00() - pose.m10() * pose.m02();
      float nz = pose.m10() * pose.m01() - pose.m11() * pose.m00();
      float length = (float)Math.sqrt(nx * nx + ny * ny + nz * nz);
      float behind = nx * x + ny * y + nz * z;
      return behind > length * (BESIDE + EDGE_ON * (float)Math.sqrt(x * x + y * y + z * z));
   }

   public static boolean isEmpty(FormattedCharSequence[] lines) {
      // What accept returns can't be used: the game's own sequences don't agree on what it means.
      boolean[] found = new boolean[1];

      for (FormattedCharSequence line : lines) {
         line.accept((position, style, codepoint) -> {
            found[0] = true;
            return false;
         });
         if (found[0]) {
            return false;
         }
      }

      return true;
   }
}
