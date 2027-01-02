package dev.uranium.distant;

import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * The light on a face of far land: how much comes from the sky and how much from blocks, 0 to 15 as in the game. There are only 5 bits for it in a rectangle,
 * so 32 pairs stand for all 256. The shader has the same list in the same order (LIGHTS in distant_land.vsh) and asks the game's light map with them.
 */
public final class LandLight {
   /** Under the sky, where almost all of the land is. */
   static final int OPEN = 0;
   /** Further inside than a tile can know: 7 or less, but nearly always 0 in the game, and the same on both sides of a border between tiles. */
   static final int DEEP = 0;
   /** From here on the face of a block is almost as bright as it can be. */
   private static final int STRONG = 12;
   private static final int[] SKY = new int[]{15, 14, 13, 12, 11, 10, 9, 8, 0, 15, 0, 15, 15, 6, 15, 15, 15, 4, 15, 15, 12, 12, 11, 10, 9, 9, 9, 2, 0, 0, 0, 0};
   private static final int[] BLOCK = new int[]{0, 0, 0, 0, 0, 0, 0, 0, 0, 15, 15, 3, 5, 0, 7, 8, 9, 0, 11, 12, 4, 7, 13, 11, 3, 6, 10, 0, 2, 5, 8, 13};
   private static final byte[] NEAREST = new byte[256];
   static final int GLOWS = 9;

   private LandLight() {
   }

   static int code(int sky, int block) {
      return NEAREST[sky << 4 | block];
   }

   public static int sky(int code) {
      return SKY[code];
   }

   public static int block(int code) {
      return BLOCK[code];
   }

   /** As bright as it can be, whatever is around it. */
   static boolean glows(@Nullable BlockState block) {
      return block != null && (block.emissiveRendering() || block.getLightEmission() >= STRONG);
   }

   /** How bright such a pair looks by day and at night, with the game's own formulas and the usual brightness setting. */
   private static float bright(int sky, int block, float day) {
      float color = Math.min(1.0F, 0.04F + day * curve(sky) + 1.4F * curve(block));
      float dark = 1.0F - color;
      return (color + 1.0F - dark * dark * dark * dark) / 2.0F;
   }

   private static float curve(int light) {
      return light / (60.0F - 3.0F * light);
   }

   static {
      for (int i = 0; i < NEAREST.length; i++) {
         float least = Float.MAX_VALUE;

         for (int code = 0; code < SKY.length; code++) {
            float day = Math.abs(bright(i >> 4, i & 15, 1.0F) - bright(SKY[code], BLOCK[code], 1.0F));
            float night = Math.abs(bright(i >> 4, i & 15, 0.2F) - bright(SKY[code], BLOCK[code], 0.2F));
            // A light that isn't there must not be seen, so black stays without blocks that glow.
            float wrong = Math.max(day, night) + ((i & 15) == 0 && BLOCK[code] > 0 ? 1.0F : 0.0F);
            if (wrong < least) {
               least = wrong;
               NEAREST[i] = (byte)code;
            }
         }
      }
   }

   // These have to stay below the block that fills NEAREST: above it they would be 0, which is OPEN, and the walls that close dark caves would shine.
   static final int DARK = code(DEEP, 0);
   /** Below a tree whose leaves are not known one by one, and in the mouth of a cave. */
   static final int SHADE = code(14, 0);
}
