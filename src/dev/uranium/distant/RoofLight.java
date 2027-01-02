package dev.uranium.distant;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.jspecify.annotations.Nullable;

/**
 * The last steps of the light of the sky down to 0, far below a wide roof that a player saw. The blocks of a piece end too close to its border to know them,
 * so this looks at the stretches of air in the columns around it instead.
 * shortcut: a stretch has one light from top to bottom, so below a roof with a deep hole under it, it is brighter than in the game. Count blocks up and down too if that is ever seen.
 */
final class RoofLight {
   /** From here on LandBlocks doesn't know any more. */
   private static final int WEAK = 7;

   private RoofLight() {
   }

   /** squares: what was seen in the piece and around it, by x * 3 + z. */
   static void spread(LandBlocks blocks, @Nullable Surface[] squares, int level) {
      boolean any = false;

      for (Surface square : squares) {
         any |= square != null && (square.hollows != null || square.gaps != null);
      }

      if (!any) {
         return;
      }

      int step = 1 << level;
      // One more than light reaches, because faces at the border take the light of the column beyond it.
      int around = 14 / step + 1;
      int wide = 32 + 2 * around;
      int[] sky = new int[wide * wide];
      int[] first = new int[wide * wide + 1];
      IntArrayList from = new IntArrayList();
      IntArrayList to = new IntArrayList();
      IntArrayList columns = new IntArrayList();

      for (int column = 0; column < wide * wide; column++) {
         int x = column / wide - around + 32;
         int z = column % wide - around + 32;
         Surface square = squares[(x >> 5) * 3 + (z >> 5)];
         int i = (x & 31) * 32 + (z & 31);
         sky[column] = Integer.MAX_VALUE;
         if (square != null && square.isKnown(i) && !square.isBarrier(i)) {
            sky[column] = Math.max(square.ground[i], square.water[i]) + 1;
            if (square.hollows != null && square.hollows.has(i)) {
               from.add(square.hollows.surface(i) + 1);
               to.add(square.hollows.roof[i] - 1);
               columns.add(column);
            }

            Gaps.Gap[] gaps = square.gaps == null ? null : square.gaps.column(i);

            for (int k = 0; gaps != null && k < gaps.length; k++) {
               from.add(gaps[k].surface() + 1);
               to.add(gaps[k].roof() - 1);
               columns.add(column);
            }
         }

         first[column + 1] = columns.size();
      }

      byte[] light = new byte[columns.size()];
      int[] sides = new int[]{-wide, wide, -1, 1};
      IntArrayList now = new IntArrayList();

      for (int k = 0; k < light.length; k++) {
         for (int side : sides) {
            int next = next(columns.getInt(k), side, wide);
            if (next >= 0 && to.getInt(k) >= sky[next] && light[k] == 0) {
               light[k] = (byte)(15 - step);
               now.add(k);
            }
         }
      }

      for (int weaker = 15 - 2 * step; weaker > 0 && !now.isEmpty(); weaker -= step) {
         IntArrayList then = new IntArrayList();

         for (int n = 0; n < now.size(); n++) {
            int k = now.getInt(n);

            for (int side : sides) {
               int next = next(columns.getInt(k), side, wide);

               for (int other = next < 0 ? 0 : first[next]; next >= 0 && other < first[next + 1]; other++) {
                  if (light[other] == 0 && to.getInt(other) >= from.getInt(k) && from.getInt(other) <= to.getInt(k)) {
                     light[other] = (byte)weaker;
                     then.add(other);
                  }
               }
            }
         }

         now = then;
      }

      for (int k = 0; k < light.length; k++) {
         int x = columns.getInt(k) / wide - around;
         int z = columns.getInt(k) % wide - around;
         if (light[k] > 0 && x >= -1 && x <= 32 && z >= -1 && z <= 32) {
            blocks.weakLight(blocks.index(x, z), from.getInt(k), to.getInt(k), Math.min(WEAK, light[k]));
         }
      }
   }

   private static int next(int column, int side, int wide) {
      int z = column % wide + (side == 1 || side == -1 ? side : 0);
      int next = column + side;
      return next < 0 || next >= wide * wide || z < 0 || z >= wide ? -1 : next;
   }
}
