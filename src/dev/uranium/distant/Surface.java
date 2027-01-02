package dev.uranium.distant;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

final class Surface {
   static final byte KNOWN = 1;
   static final byte SNOW = 2;
   static final byte SNOWY_CROWN = 4;
   final int size;
   /** Among the flags of a column: its crown is a chorus plant, without posts below its branches. */
   static final int CHORUS = 8;
   final byte[] flags;
   final short[] ground;
   final short[] water;
   final short[] crown;
   final short[] under;
   final float[] cover;
   final @Nullable BlockState[] top;
   final @Nullable BlockState[] deep;
   final @Nullable BlockState[] wet;
   final @Nullable BlockState[] leaves;
   final @Nullable BlockState[] trunk;
   final @Nullable Holder<Biome>[] biome;
   /**
    * The lowest block of a trunk that ends above the ground, as a branch does, or NONE where it goes down to it. Null if all of them do. Files from before this have none, and there
    * a log on its side is a branch.
    */
   private short @Nullable [] trunkEnd;
   @Nullable Hollows hollows;
   /** Only where a column has more stretches of air than the one in hollows. */
   @Nullable Gaps gaps;
   /** Only where a chunk has no floor. */
   @Nullable Islands islands;
   /** Only where something stands on the land. */
   @Nullable Footing footing;
   /** Only between a footing and its top, and only in squares of level 0. */
   @Nullable Middle middle;
   /** See Lamps, from the corner of this square on and in blocks. Only levels 0 to 2 have any. */
   LongArrayList lamps = new LongArrayList();
   private static final int HANGS = 24;

   Surface(int size) {
      int columns = size * size;
      this.size = size;
      this.flags = new byte[columns];
      this.ground = new short[columns];
      this.water = new short[columns];
      this.crown = new short[columns];
      this.under = new short[columns];
      this.cover = new float[columns];
      this.top = new BlockState[columns];
      this.deep = new BlockState[columns];
      this.wet = new BlockState[columns];
      this.leaves = new BlockState[columns];
      this.trunk = new BlockState[columns];
      this.biome = new Holder[columns];
      Arrays.fill(this.ground, (short)-32768);
      Arrays.fill(this.water, (short)-32768);
      Arrays.fill(this.crown, (short)-32768);
   }

   static int percent(float cover) {
      return cover <= 0.0F ? 0 : Math.max(1, Math.round(cover * 100.0F));
   }

   int index(int x, int z) {
      return x * this.size + z;
   }

   boolean isKnown(int i) {
      return (this.flags[i] & 1) != 0;
   }

   /** Seen by an older version, for which a barrier was land. What is below it nobody knows. */
   boolean isBarrier(int i) {
      return this.top[i] != null && SurfaceReader.isUnseen(this.top[i]);
   }

   /** The same, but with air below the barrier: then the land under it is known. */
   void lookThroughBarriers() {
      for (int i = 0; i < this.flags.length && this.hollows != null; i++) {
         if (this.isBarrier(i) && this.water[i] == LandTile.NONE && this.hollows.ground[i] != LandTile.NONE) {
            this.ground[i] = this.hollows.ground[i];
            this.top[i] = this.hollows.top[i];
            this.deep[i] = LandMesher.earth(this.top[i]);
            this.water[i] = this.hollows.water[i];
            this.wet[i] = this.hollows.wet[i];
            this.hollows.clear(i);
         }
      }
   }

   private boolean isSame(int i, Surface other, int j) {
      return this.flags[i] == other.flags[j]
         && this.ground[i] == other.ground[j]
         && this.water[i] == other.water[j]
         && this.crown[i] == other.crown[j]
         && this.under[i] == other.under[j]
         && this.cover[i] == other.cover[j]
         && this.top[i] == other.top[j]
         && this.deep[i] == other.deep[j]
         && this.wet[i] == other.wet[j]
         && this.leaves[i] == other.leaves[j]
         && this.trunk[i] == other.trunk[j]
         && this.trunkEnd(i) == other.trunkEnd(j)
         && isSame(this.biome[i], other.biome[j])
         && Hollows.isSame(this.hollows, i, other.hollows, j)
         && Gaps.isSame(this.gaps, i, other.gaps, j)
         && Islands.isSame(this.islands, i, other.islands, j)
         && Footing.isSame(this.footing, i, other.footing, j)
         && Middle.isSame(this.middle, i, other.middle, j);
   }

   int trunkEnd(int i) {
      return this.trunkEnd == null ? LandTile.NONE : this.trunkEnd[i];
   }

   void endTrunk(int i, int y) {
      if (this.trunkEnd == null) {
         if (y == LandTile.NONE) {
            return;
         }

         this.trunkEnd = new short[this.flags.length];
         Arrays.fill(this.trunkEnd, (short)LandTile.NONE);
      }

      this.trunkEnd[i] = (short)y;
   }

   short @Nullable [] trunkEnds() {
      return this.trunkEnd;
   }

   /**
    * How long a trunk is that ends above the ground, or the most there is if it stands on it. With no more air below it than a column of the coarser square is wide it stands there,
    * too: that square has the ground of only one of its columns, and a trunk on a slope would float.
    */
   private int hanging(int i, int wide) {
      int end = this.trunkEnd(i);
      return end == LandTile.NONE || end - Math.max(this.ground[i], this.water[i]) - 1 <= wide ? Integer.MAX_VALUE : this.under[i] - end;
   }

   private void island(int i, @Nullable Islands other, int j) {
      if (other != null && other.has(j)) {
         this.islands = this.islands == null ? new Islands(this.flags.length) : this.islands;
         this.islands.set(i, other, j);
      } else if (this.islands != null) {
         this.islands.clear(i);
      }
   }

   private void hollow(int i, @Nullable Hollows other, int j) {
      if (other != null && other.has(j)) {
         this.hollows().set(i, other, j);
      } else if (this.hollows != null) {
         this.hollows.clear(i);
      }
   }

   private void gap(int i, @Nullable Gaps other, int j) {
      if (other != null && other.has(j)) {
         this.gaps().set(i, other.column(j));
      } else if (this.gaps != null) {
         this.gaps.set(i, null);
      }
   }

   private void foot(int i, @Nullable Footing other, int j) {
      if (other != null && other.has(j)) {
         this.footing().set(i, other.y[j], other.block[j]);
      } else if (this.footing != null) {
         this.footing.clear(i);
      }
   }

   private void mid(int i, @Nullable Middle other, int j) {
      if (other != null && other.has(j)) {
         this.middle().set(i, other.column(j));
      } else if (this.middle != null) {
         this.middle.clear(i);
      }
   }

   Middle middle() {
      if (this.middle == null) {
         this.middle = new Middle(this.flags.length);
      }

      return this.middle;
   }

   Footing footing() {
      if (this.footing == null) {
         this.footing = new Footing(this.flags.length);
      }

      return this.footing;
   }

   Gaps gaps() {
      if (this.gaps == null) {
         this.gaps = new Gaps(this.flags.length);
      }

      return this.gaps;
   }

   Hollows hollows() {
      if (this.hollows == null) {
         this.hollows = new Hollows(this.flags.length);
      }

      return this.hollows;
   }

   private static boolean isSame(@Nullable Holder<Biome> one, @Nullable Holder<Biome> other) {
      return one == other || one != null && other != null && one.unwrapKey().equals(other.unwrapKey());
   }

   private void set(int i, Surface other, int j) {
      this.flags[i] = other.flags[j];
      this.ground[i] = other.ground[j];
      this.water[i] = other.water[j];
      this.crown[i] = other.crown[j];
      this.under[i] = other.under[j];
      this.cover[i] = other.cover[j];
      this.top[i] = other.top[j];
      this.deep[i] = other.deep[j];
      this.wet[i] = other.wet[j];
      this.leaves[i] = other.leaves[j];
      this.trunk[i] = other.trunk[j];
      this.endTrunk(i, other.trunkEnd(j));
      this.biome[i] = other.biome[j];
      this.hollow(i, other.hollows, j);
      this.gap(i, other.gaps, j);
      this.island(i, other.islands, j);
      this.foot(i, other.footing, j);
      this.mid(i, other.middle, j);
   }

   boolean put(Surface part, int atX, int atZ) {
      boolean changed = false;

      for (int x = 0; x < part.size; x++) {
         for (int z = 0; z < part.size; z++) {
            int to = this.index(atX + x, atZ + z);
            int from = part.index(x, z);
            if (part.isKnown(from) && !this.isSame(to, part, from)) {
               this.set(to, part, from);
               changed = true;
            }
         }
      }

      return changed | this.putLamps(part.lamps, atX, atZ, part.size);
   }

   /** Everything in this part of the square is replaced, in blocks. */
   boolean putLamps(LongArrayList part, int atX, int atZ, int blocks) {
      LongArrayList before = new LongArrayList();
      LongArrayList now = new LongArrayList();

      for (int i = 0; i < this.lamps.size(); i++) {
         long lamp = this.lamps.getLong(i);
         int x = Lamps.x(lamp) - atX;
         int z = Lamps.z(lamp) - atZ;
         (x >= 0 && z >= 0 && x < blocks && z < blocks ? before : now).add(lamp);
      }

      int others = now.size();

      for (int i = 0; i < part.size(); i++) {
         now.add(Lamps.move(part.getLong(i), atX, atZ));
      }

      if (before.equals(now.subList(others, now.size()))) {
         return false;
      }

      this.lamps = now;
      return true;
   }

   /** How far the ground of a column is from standing for all four here: 0 where at least half of those known reach as high, and no higher one could be taken. */
   private int rank(int i, int x, int z) {
      int known = 0;
      int higher = 0;
      int same = 0;

      for (int part = 0; part < 4; part++) {
         int other = this.index(x + (part & 1), z + (part >> 1));
         if (this.isKnown(other)) {
            known++;
            higher += this.ground[other] > this.ground[i] ? 1 : 0;
            same += this.ground[other] == this.ground[i] ? 1 : 0;
         }
      }

      int wanted = (known + 1) / 2;
      return Math.max(0, higher + 1 - wanted) + Math.max(0, wanted - higher - same);
   }

   boolean shrink(int level, int x, int z, Surface fine, int fineX, int fineZ) {
      int first = level > 2 ? (level & 1) * 3 : 0;
      int best = -1;
      int known = 0;
      float cover = 0.0F;
      float crowns = 0.0F;
      float unders = 0.0F;
      int tallest = -1;
      int trunk = -1;
      int longest = 0;

      for (int i = 0; i < 4; i++) {
         int part = i ^ first;
         int from = fine.index(fineX + (part & 1), fineZ + (part >> 1));
         if (fine.isKnown(from)) {
            known++;
            // Of up to 2 x 2 columns that share one of level 1 or 2, see LandLattice.isMostlySolid. Coarser ones take turns with the corner.
            best = best < 0 || level <= 2 && fine.rank(from, fineX, fineZ) < fine.rank(best, fineX, fineZ) ? from : best;
            if (fine.cover[from] > 0.0F) {
               cover += fine.cover[from];
               crowns += fine.cover[from] * fine.crown[from];
               unders += fine.cover[from] * fine.under[from];
               tallest = tallest >= 0 && fine.crown[from] <= fine.crown[tallest] ? tallest : from;
               // One that goes down to the ground before all others, then the longest.
               int hanging = fine.trunk[from] == null ? 0 : fine.hanging(from, 1 << level);
               if (hanging > 0 && hanging >= longest) {
                  trunk = from;
                  longest = hanging;
               }
            }
         }
      }

      if (known == 0) {
         return false;
      }

      Surface result = new Surface(1);
      result.set(0, fine, best);
      if (level > LandBlocks.LAST_LEVEL) {
         // Coarser land shows no single blocks.
         result.footing = null;
         result.gaps = null;
      }

      // Only pieces of level 0 show single blocks above their footing.
      result.middle = null;

      result.cover[0] = percent(cover / known) / 100.0F;
      result.leaves[0] = null;
      result.trunk[0] = null;
      result.trunkEnd = null;
      result.crown[0] = -32768;
      result.under[0] = 0;
      result.flags[0] = (byte)(result.flags[0] & ~(4 | CHORUS));
      if (tallest >= 0) {
         result.leaves[0] = fine.leaves[tallest];
         result.crown[0] = (short)Math.round((crowns / cover + fine.crown[tallest]) / 2.0F);
         result.under[0] = (short)Math.round(unders / cover);
         result.trunk[0] = trunk < 0 ? null : fine.trunk[trunk];
         if (trunk >= 0 && longest != Integer.MAX_VALUE) {
            result.endTrunk(0, result.under[0] - longest);
         } else if (trunk >= 0) {
            result.trunk[0] = LandPlants.upright(fine.trunk[trunk]);
         }

         result.flags[0] = (byte)(result.flags[0] | (byte)(fine.flags[tallest] & (4 | CHORUS)));
      }

      int to = this.index(x, z);
      if (this.isSame(to, result, 0)) {
         return false;
      }

      this.set(to, result, 0);
      return true;
   }

   void show(int from, LandTile tile, int to) {
      this.show(from, tile, to, false);
   }

   /** chorus: whether chorus plants are shown, see KnownLand. */
   void show(int from, LandTile tile, int to, boolean chorus) {
      boolean isChorus = LandPlants.isChorus(this.leaves[from]);
      boolean drawn = isChorus
         ? chorus && this.showsChorus(from, tile, to)
         : this.cover[from] > 0.0F && this.cover[from] >= LandPlants.visibleCover(tile.step);
      int surface = Math.max(this.ground[from], this.water[from]);
      tile.endTrunk(to, LandTile.NONE);
      if (tile.isAsSeen(to, this.ground[from], this.top[from], this.water[from], drawn ? this.crown[from] : LandTile.NONE)) {
         return;
      }

      tile.simple[to] = true;
      tile.seen[to] = true;
      tile.ground[to] = this.ground[from];
      tile.water[to] = this.water[from];
      tile.top[to] = this.top[from];
      // Older files have grass there, too.
      tile.deep[to] = LandMesher.earth(this.deep[from]);
      tile.wet[to] = this.wet[from];
      tile.snow[to] = (this.flags[from] & 2) != 0;
      tile.biome[to] = this.biome[from];
      tile.leaves[to] = tile.step > 1 ? LandPlants.outside(this.leaves[from]) : this.leaves[from];
      tile.cover[to] = this.cover[from];
      if (isChorus && !drawn) {
         // Nor does the land below get anything of its color.
         tile.leaves[to] = null;
         tile.cover[to] = 0.0F;
      }

      tile.trunk[to] = null;
      tile.crown[to] = -32768;
      if (drawn && this.crown[from] > surface) {
         boolean coarse = tile.step > 4 || isChorus && tile.step > 1;
         tile.crown[to] = this.crown[from];
         tile.under[to] = (short)(coarse && this.under[from] - surface <= 24 ? surface + 1 : Math.clamp(this.under[from], surface + 1, this.crown[from]));
         tile.trunk[to] = coarse || isChorus || this.trunk[from] == null ? null : LandPlants.upright(this.trunk[from]);
         tile.endTrunk(to, tile.trunk[to] == null ? LandTile.NONE : this.trunkEnd(from));
         tile.snowyCrown[to] = (this.flags[from] & 4) != 0;
      }

      if (this.footing != null && this.footing.has(from)) {
         tile.footing().set(to, this.footing.y[from], this.footing.block[from]);
      } else if (tile.footing != null) {
         tile.footing.clear(to);
      }

      if (this.middle != null && this.middle.has(from)) {
         tile.middle().set(to, this.middle.column(from));
      } else if (tile.middle != null) {
         tile.middle.clear(to);
      }

      if (this.hollows != null && this.hollows.has(from)) {
         tile.hollows().set(to, this.hollows, from);
      } else if (tile.hollows != null) {
         tile.hollows.clear(to);
      }

      if (this.gaps != null && this.gaps.has(from)) {
         tile.gaps().set(to, this.gaps.column(from));
         tile.gaps.seaFirst(to, tile.hollows());
      } else if (tile.gaps != null) {
         tile.gaps.set(to, null);
      }

      if (tile.isOpen && this.islands != null && this.islands.has(from)) {
         tile.islands().set(to, this.islands, from);
      } else if (tile.isOpen) {
         tile.islands().guess(to, this.ground[from], this.hollows, from);
      }
   }

   /**
    * Branches are thin. A coarse column would be full of them or, by the rule for crowns, have none, so of all that have some only as many are shown as there is
    * chorus in them: a column by its place, the same from all pieces. Squares of an older version don't have the flag, they know a post below every flower.
    */
   private boolean showsChorus(int from, LandTile tile, int to) {
      if ((this.flags[from] & CHORUS) == 0 || tile.level > LandBlocks.LAST_LEVEL) {
         return false;
      }

      if (tile.level == 0) {
         return this.cover[from] > 0.0F;
      }

      int luck = tile.blockX(to / LandTile.WIDE - 1) / tile.step * 739982445 ^ tile.blockZ(to % LandTile.WIDE - 1) / tile.step * 695872825;
      luck = (luck ^ luck >>> 15) * 1531715373;
      return (luck >>> 13 & 0xFFFF) < this.cover[from] * 65536.0F;
   }
}
