package dev.uranium.distant;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * The stretches of air in a column besides the one in Hollows, for girders, figures and platforms above each other. Only those that the light of the sky reaches, so no
 * closed caves, and only for columns that have any.
 */
final class Gaps {
   /** For one chunk. Beyond that the lowest stretches are solid again. */
   static final int MOST_IN_CHUNK = 1024;
   static final int MOST = 4 * MOST_IN_CHUNK;
   /** Off: none are read, loaded, written or shown. Not final, so that tests can compare both. */
   static boolean on = !"false".equals(System.getProperty("uranium.distant.gaps"));
   /** From the highest to the lowest one. */
   private final Gap @Nullable [][] columns;

   /** roof: the lowest block above it. ground: the highest block below it, or NONE if there is none. */
   record Gap(short roof, short ground, short water, @Nullable BlockState top, @Nullable BlockState wet) {
      int surface() {
         return Math.max(this.ground, this.water);
      }

      int height() {
         return this.roof - 1 - Math.max(this.surface(), -2048);
      }
   }

   Gaps(int columns) {
      this.columns = new Gap[columns][];
   }

   boolean has(int i) {
      return this.columns[i] != null;
   }

   Gap @Nullable [] column(int i) {
      return this.columns[i];
   }

   /** It is kept as it is and must not change afterwards. */
   void set(int i, Gap @Nullable [] column) {
      this.columns[i] = column == null || column.length == 0 ? null : column;
   }

   int size() {
      return this.columns.length;
   }

   int count() {
      int count = 0;

      for (Gap[] column : this.columns) {
         count += column == null ? 0 : column.length;
      }

      return count;
   }

   /** The closest stretch above this height, if none of Hollows is closer. */
   @Nullable Gap above(int i, int y, @Nullable Hollows hollows) {
      Gap[] column = this.columns[i];
      Gap found = null;

      for (int k = 0; column != null && k < column.length && column[k].roof > y; k++) {
         found = column[k];
      }

      return found == null || hollows != null && hollows.has(i) && hollows.roof[i] > y && hollows.roof[i] < found.roof ? null : found;
   }

   /** The roof of the next stretch at or below this height: what belongs to the ground above it ends there. */
   static int roofBelow(@Nullable Gaps gaps, int i, int y) {
      Gap[] column = gaps == null ? null : gaps.columns[i];

      for (int k = 0; column != null && k < column.length; k++) {
         if (column[k].roof <= y) {
            return column[k].roof;
         }
      }

      return Integer.MIN_VALUE;
   }

   /** The beds and the clear water look for the sea in Hollows. So in a tile the lowest stretch trades places with the largest one, if only it has the sea. */
   void seaFirst(int i, Hollows hollows) {
      Gap[] column = this.columns[i];
      Gap low = column == null ? null : column[column.length - 1];
      if (low == null || low.ground == LandTile.NONE || low.wet == null || !low.wet.is(Blocks.WATER) || hollows.has(i) && (low.roof > hollows.ground[i] || Beds.isSeaBelow(hollows, i))) {
         return;
      }

      // With less than four blocks of air above the sea the column has nothing in Hollows yet.
      boolean isFree = !hollows.has(i);
      Gap[] others = isFree ? Arrays.copyOf(column, column.length - 1) : column.clone();
      if (!isFree) {
         others[others.length - 1] = new Gap(hollows.roof[i], hollows.ground[i], hollows.water[i], hollows.top[i], hollows.wet[i]);
         Arrays.sort(others, (one, other) -> other.roof - one.roof);
      }

      this.set(i, others);
      hollows.roof[i] = low.roof;
      hollows.ground[i] = low.ground;
      hollows.water[i] = low.water;
      hollows.top[i] = low.top;
      hollows.wet[i] = low.wet;
   }

   void shorten() {
      for (int height = 1; this.count() > MOST_IN_CHUNK; height++) {
         int least = height;

         for (int i = 0; i < this.columns.length; i++) {
            if (this.columns[i] != null) {
               this.set(i, Arrays.stream(this.columns[i]).filter(gap -> gap.height() > least).toArray(Gap[]::new));
            }
         }
      }
   }

   static Gap[] array(List<Gap> gaps) {
      return gaps.toArray(Gap[]::new);
   }

   static boolean isSame(@Nullable Gaps one, int i, @Nullable Gaps other, int j) {
      return Arrays.equals(one == null ? null : one.columns[i], other == null ? null : other.columns[j]);
   }
}
