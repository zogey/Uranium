package dev.uranium.distant;

import java.util.Arrays;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

// The ground below water that far land draws as a closed surface. Only next to real chunks can one look at it: through their water, or where the game
// leaves out their lowest sections. So it belongs to the seams, and costs nothing anywhere else.
final class Beds {
   private static final int SIZE = 32;
   private final LandTile tile;
   private final @Nullable LandBlocks blocks;
   private final LandColors colors;
   private final LandQuads.Builder quads;
   private final Seams seams;

   private Beds(LandTile tile, @Nullable LandBlocks blocks, LandColors colors, LandQuads.Builder quads, Seams seams) {
      this.tile = tile;
      this.blocks = blocks;
      this.colors = colors;
      this.quads = quads;
      this.seams = seams;
   }

   static void add(LandTile tile, @Nullable LandBlocks blocks, LandColors colors, LandQuads.Builder quads, Seams seams) {
      if (tile.level <= LandBlocks.LAST_LEVEL) {
         Beds beds = new Beds(tile, blocks, colors, quads, seams);
         beds.floor();
         if (isAnyWet(tile)) {
            beds.flats();
            beds.walls(LandQuads.NORTH, 0, -1);
            beds.walls(LandQuads.SOUTH, 0, 1);
            beds.walls(LandQuads.WEST, -1, 0);
            beds.walls(LandQuads.EAST, 1, 0);
         }
      }
   }

   private static boolean isAnyWet(LandTile tile) {
      for (int i = 0; i < tile.water.length; i++) {
         if (tile.water[i] != LandTile.NONE && tile.water[i] > tile.ground[i] || tile.isIceberg(i) || tile.hollows != null && tile.hollows.has(i) && isSeaBelow(tile.hollows, i)) {
            return true;
         }
      }

      return false;
   }

   /** Explored ice or water with air below it, or land that hangs in the air above water, like an island. The water below has the bed. */
   private boolean isBridge(int i) {
      Hollows hollows = this.tile.hollows;
      return hollows != null && hollows.has(i) && (hollows.roof[i] > this.tile.ground[i] && this.tile.water[i] > this.tile.ground[i] || this.tile.water[i] <= this.tile.ground[i] && isSeaBelow(hollows, i));
   }

   private int water(int i) {
      return this.isBridge(i) ? this.tile.hollows.water[i] : this.tile.water[i];
   }

   private int ground(int i) {
      return this.isBridge(i) ? this.tile.hollows.ground[i] : this.tile.ground[i];
   }

   private int bed(int i) {
      return this.isBridge(i) ? this.tile.hollows.ground[i] : this.tile.bed(i);
   }

   /** The ground of a column beside water: what hangs in the air above that water is no bank. */
   private int bank(int i, int sea) {
      Hollows hollows = this.tile.hollows;
      return hollows != null && hollows.has(i) && hollows.roof[i] > sea ? hollows.ground[i] : this.tile.bed(i);
   }

   private boolean isSea(int i) {
      return this.isBridge(i) ? isSeaBelow(this.tile.hollows, i) : this.tile.isSea(i);
   }

   /** Water below the air of a column. */
   static boolean isSeaBelow(Hollows hollows, int i) {
      return hollows.isWet(i) && hollows.ground[i] != LandTile.NONE && hollows.wet[i] != null && hollows.wet[i].is(Blocks.WATER);
   }

   private int sea(int i) {
      return this.tile.isIceberg(i) ? this.tile.sea : this.water(i);
   }

   // Water that one can look through has its bed among the other land.
   private boolean isHidden(int x, int z) {
      int i = LandTile.index(x, z);
      if (this.tile.isIceberg(i)) {
         return true;
      }

      int water = this.water(i);
      return water != LandTile.NONE
         && this.ground(i) != LandTile.NONE
         && water > this.ground(i)
         && (this.blocks == null || !this.blocks.isClear(this.blocks.index(x, z), water));
   }

   /**
    * Deep clear water has a flat dark floor instead of its bed, see LandBlocks.DARK_FROM. Where the game draws the section of that floor but not the one of the
    * bed, neither would be there, and one would look at the walls below the next tile.
    */
   private boolean isDeep(int x, int z) {
      int i = LandTile.index(x, z);
      if (this.blocks == null || !this.isSea(i)) {
         return false;
      }

      int water = this.water(i);
      int column = this.blocks.index(x, z);
      return this.ground(i) < water - this.blocks.darkFrom(column) && this.blocks.isClear(column, water) && this.blocks.isDeep(column, water);
   }

   /** side: a direction of LandQuads. */
   private int color(int x, int z, int depth, int side) {
      return this.color(x, z, depth, side, this.isBridge(LandTile.index(x, z)));
   }

   private int color(int x, int z, int depth, int side, boolean lower) {
      int i = LandTile.index(x, z);
      BlockState block = lower ? this.tile.hollows.top[i] : this.tile.top[i];
      if (block == null) {
         return 0;
      }

      if (this.blocks != null && depth >= LandBlocks.DARK_FROM && (lower ? isSeaBelow(this.tile.hollows, i) : this.tile.isSea(i))) {
         return BlockMesher.DARK_GROUND;
      }

      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      int color = side == LandQuads.UP
         ? this.colors.top(block, this.tile.biome[i], blockX, blockZ)
         : this.colors.side(block, this.tile.biome[i], blockX, blockZ, side);
      return this.colors.below(color, Math.clamp(depth, 1, LandMesher.DEEPEST));
   }

   private void flats() {
      long[] same = new long[SIZE * SIZE];

      for (int x = 0; x < SIZE; x++) {
         for (int z = 0; z < SIZE; z++) {
            int i = LandTile.index(x, z);
            int ground = this.bed(i);
            same[x * SIZE + z] = this.isHidden(x, z) || this.isDeep(x, z) ? (long)(ground + 1) << 32 | this.color(x, z, this.sea(i) - ground, LandQuads.UP) : Long.MIN_VALUE;
         }
      }

      this.join(same);
   }

   private void join(long[] same) {
      for (int x = 0; x < SIZE; x++) {
         for (int z = 0; z < SIZE; z++) {
            long key = same[x * SIZE + z];
            if (key != Long.MIN_VALUE) {
               int sizeZ = 1;

               while (z + sizeZ < SIZE && same[x * SIZE + z + sizeZ] == key) {
                  sizeZ++;
               }

               int sizeX = 1;

               while (x + sizeX < SIZE && LandMesher.isAll(same, (x + sizeX) * SIZE + z, sizeZ, key)) {
                  sizeX++;
               }

               for (int i = 0; i < sizeX; i++) {
                  Arrays.fill(same, (x + i) * SIZE + z, (x + i) * SIZE + z + sizeZ, Long.MIN_VALUE);
               }

               int y = (int)(key >> 32);
               this.quads.add(LandQuads.SEAM, LandQuads.flat(x, z, sizeX, sizeZ, y, (int)key, 0, false, false), y - 1, y);
            }
         }
      }
   }

   // From the bed of one column up to the ground of the next, also where that one stands on land.
   private void walls(int direction, int towardsX, int towardsZ) {
      this.seams.start(direction);

      for (int line = 0; line < SIZE; line++) {
         for (int along = 0; along < SIZE; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int here = LandTile.index(x, z);
            int next = LandTile.index(x + towardsX, z + towardsZ);
            boolean hidden = this.isHidden(x + towardsX, z + towardsZ);
            int bottom = this.bed(next) + 1;
            boolean drawn = hidden || this.isDeep(x + towardsX, z + towardsZ);
            int bank = drawn ? this.bank(here, this.sea(next)) : LandTile.NONE;
            int top = drawn ? Math.min(bank, this.sea(next)) + 1 : bottom;
            if (this.tile.ground[here] != LandTile.NONE && bank != LandTile.NONE && bottom < top) {
               this.seams.add(x, z, top, bottom, this.color(x, z, this.sea(next) + 1 - (top + bottom) / 2, direction, bank != this.tile.bed(here)), false, false);
            } else {
               this.seams.end();
            }

            if (hidden && this.tile.isIceberg(here) && !this.tile.isIceberg(next)) {
               this.ice(direction, x, z, here, next);
            }
         }

         this.seams.end();
      }
   }

   // The side of an iceberg gets as dark as the water around it.
   private void ice(int direction, int x, int z, int here, int next) {
      int sea = this.tile.sea;
      int end = Math.max(this.tile.iceBottom(here), this.tile.bed(next) + 1);

      for (int top = sea; top > end; top -= 5) {
         int depth = sea - top + 3;
         int bottom = depth >= LandMesher.DEEPEST ? end : Math.max(end, top - 5);
         this.seams.addAlone(x, z, top, bottom, this.color(x, z, depth, direction));
         if (bottom == end) {
            return;
         }
      }
   }

   // Whatever else is missing below real chunks, like the end of a cave, shows something dark and never the sky.
   private void floor() {
      int lowest = Integer.MAX_VALUE;

      for (int x = 0; x < SIZE; x++) {
         for (int z = 0; z < SIZE; z++) {
            int i = LandTile.index(x, z);
            int ground = this.tile.bed(i);
            // Below an island the floor belongs to the land it hangs over, or there would be none in a tile that lies below it as a whole.
            if (ground != LandTile.NONE && this.tile.hollows != null && this.tile.hollows.has(i) && this.tile.hollows.ground[i] != LandTile.NONE) {
               ground = Math.min(ground, this.tile.hollows.ground[i]);
            }

            if (ground == LandTile.NONE) {
               return;
            }

            lowest = Math.min(lowest, ground);
         }
      }

      int y = Math.max(lowest + 1 - LandMesher.SEAM, LandQuads.LOWEST);
      long[] same = new long[SIZE * SIZE];
      Arrays.fill(same, (long)y << 32);

      // Where the floor of a cave lies in the same place, that one closes it already.
      for (int i = 0; i < this.quads.count(LandQuads.UP); i++) {
         long quad = this.quads.quad(LandQuads.UP, i);
         if (LandQuads.y(quad) == y) {
            for (int x = LandQuads.x(quad); x < LandQuads.x(quad) + LandQuads.width(quad); x++) {
               int from = x * SIZE + LandQuads.z(quad);
               Arrays.fill(same, from, from + LandQuads.length(quad), Long.MIN_VALUE);
            }
         }
      }

      // Below a ledge it would be a dark plate in the open air, above the ground that is drawn there anyway.
      for (int x = 0; x < SIZE; x++) {
         for (int z = 0; z < SIZE; z++) {
            if (this.seams.isOpen(x, z, y - 1)) {
               same[x * SIZE + z] = Long.MIN_VALUE;
            }
         }
      }

      this.join(same);
   }
}
