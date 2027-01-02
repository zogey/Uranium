package dev.uranium.distant;

import dev.uranium.mixin.UraniumMixinPlugin;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

final class BlockMesher {
   private static final int SIZE = 32;
   private static final long EMPTY = Long.MIN_VALUE;
   private static final int CRUST = 8;
   private static final int NO_CAVE = 64;
   private static final int SHADE = 8;
   private static final boolean CLOSED_CAVES = UraniumMixinPlugin.states().isOn("distant.closed_caves");
   /** Coarser land doesn't stand beside real chunks. */
   private static final int LAST_DEEP = 2;
   /** For each direction of a wall the side of the next block that lies on it. */
   private static final Direction[] BESIDE = new Direction[]{Direction.SOUTH, Direction.EAST, null, Direction.WEST, Direction.NORTH};
   private final LandTile tile;
   private final LandBlocks blocks;
   private final LandColors colors;
   private final LandQuads.Builder quads = new LandQuads.Builder();
   private final List<long[]> layers = new ArrayList<>();
   private int deepColumn = -1;
   private BlockState deep;
   private int count;
   private int[] tops = new int[32];
   private int[] bottoms = new int[32];
   private int[] paints = new int[32];
   private int[] looks = new int[32];

   private BlockMesher(LandTile tile, LandBlocks blocks, LandColors colors) {
      this.tile = tile;
      this.blocks = blocks;
      this.colors = colors;
   }

   static LandQuads mesh(LandTile tile, LandBlocks blocks, LandColors colors) {
      // Without the seed no plants grew, so the ground keeps its share of them as on the land of columns.
      colors.planted(tile.planted && !tile.alone);
      Shapes.keepWhole(tile, blocks, colors);
      blocks.light();
      blocks.glow(tile.lit && tile.level < 2 ? tile.lamps : null);
      blocks.clear(tile);
      BlockMesher mesher = new BlockMesher(tile, blocks, colors);
      mesher.flat(true);
      mesher.flat(false);
      mesher.surfaces();
      mesher.walls(0, 0, -1);
      mesher.walls(4, 0, 1);
      mesher.walls(1, -1, 0);
      mesher.walls(3, 1, 0);
      mesher.trunks();
      Seams seams = new Seams(mesher.quads, tile.level, (x, z, y, lowest, isOpen) -> blocks.below(blocks.open, blocks.index(x, z), y, lowest, isOpen));
      Beds.add(tile, blocks, colors, mesher.quads, seams);
      mesher.seams(seams, 0, 0, -1);
      mesher.seams(seams, 4, 0, 1);
      mesher.seams(seams, 1, -1, 0);
      mesher.seams(seams, 3, 1, 0);
      if (CLOSED_CAVES && tile.level <= LAST_DEEP) {
         mesher.deepSeams(seams, 0, 0, -1);
         mesher.deepSeams(seams, 4, 0, 1);
         mesher.deepSeams(seams, 1, -1, 0);
         mesher.deepSeams(seams, 3, 1, 0);
      }

      // After the seams: one can look through these, so they must not count as a wall that already covers something.
      Hangings.add(tile, blocks, colors, mesher.quads);
      Shapes.add(tile, blocks, colors, mesher.quads);
      mesher.quads.floor = blocks.floor();
      mesher.quads.shine(tile);
      mesher.quads.picture = tile.picture == null || tile.level > 0 ? tile.picture : Shading.withCorners(tile.picture, mesher::cornersOfWalls, (x, z) -> tile.ground[LandTile.index(x, z)]);
      return mesher.quads.build();
   }

   /** For each of the four walls below the top of a column, whether the land goes on beside it on the left and on the right: there it gets dark like a real block. */
   private int cornersOfWalls(int x, int z) {
      int y = this.tile.ground[LandTile.index(x, z)];
      int bits = 0;

      for (int side = 0; side < 4 && y != LandTile.NONE; side++) {
         int towardsX = LandMesher.AROUND[side][0];
         int towardsZ = LandMesher.AROUND[side][1];
         if (!this.blocks.isBody(this.blocks.index(x + towardsX, z + towardsZ), y)) {
            int alongX = towardsX == 0 ? 1 : 0;
            int alongZ = 1 - alongX;
            bits |= this.blocks.isBody(this.blocks.index(x + towardsX - alongX, z + towardsZ - alongZ), y) ? 1 << 2 * side : 0;
            bits |= this.blocks.isBody(this.blocks.index(x + towardsX + alongX, z + towardsZ + alongZ), y) ? 2 << 2 * side : 0;
         }
      }

      return bits;
   }

   private boolean isLiquid(int i) {
      return this.tile.wet[i] != null && this.tile.wet[i].getBlock() instanceof LiquidBlock;
   }

   private Gaps.@Nullable Gap gap(int i, int y) {
      return this.tile.gaps == null ? null : this.tile.gaps.above(i, y, this.tile.hollows);
   }

   private boolean isBelow(int i, int y) {
      return this.tile.hollows != null && this.tile.hollows.has(i) && y < this.tile.hollows.roof[i] || this.gap(i, y) != null;
   }

   private int groundAt(int i, int y) {
      Gaps.Gap gap = this.gap(i, y);
      return gap != null ? gap.ground() : this.isBelow(i, y) ? this.tile.hollows.ground[i] : this.tile.ground[i];
   }

   private int waterAt(int i, int y) {
      Gaps.Gap gap = this.gap(i, y);
      return gap != null ? gap.water() : this.isBelow(i, y) ? this.tile.hollows.water[i] : this.tile.water[i];
   }

   private @Nullable BlockState topAt(int i, int y) {
      Gaps.Gap gap = this.gap(i, y);
      return gap != null ? gap.top() : this.isBelow(i, y) ? this.tile.hollows.top[i] : this.tile.top[i];
   }

   private @Nullable BlockState wetAt(int i, int y) {
      Gaps.Gap gap = this.gap(i, y);
      return gap != null ? gap.wet() : this.isBelow(i, y) ? this.tile.hollows.wet[i] : this.tile.wet[i];
   }

   private boolean isWaterTop(int i, int column, int y) {
      BlockState wet = this.wetAt(i, y);
      return y == this.waterAt(i, y) && wet != null && wet.getBlock() instanceof LiquidBlock && this.blocks.has(this.blocks.water, column, y);
   }

   private BlockState ground(int x, int z, int i, int column, int y) {
      LandTile tile = this.tile;
      if (tile.simple[i]) {
         int below = this.groundAt(i, y) - y;
         BlockState top = this.topAt(i, y);
         BlockState soil = top == null ? null : LandMesher.under(top);
         BlockState known = tile.footing == null || this.isBelow(i, y) ? null : tile.footing.at(i, tile.ground[i], y, top, tile.deep[i], tile.isKnownDown(i));
         if (known != null) {
            return known;
         }

         BlockState block = below <= 0 ? top : (below >= 4 && this.gap(i, y) == null ? tile.deep[i] : (soil == null ? top : soil));
         return block == null ? Blocks.STONE.defaultBlockState() : block;
      }

      if (y == tile.ground[i] && tile.top[i] != null) {
         return tile.top[i];
      }

      int above = this.blocks.rowUp(this.blocks.before, column, y, 64);
      boolean isDeep = above > 8 && y > 8 && !isStriped(tile.biome[i]);
      if (isDeep && this.deepColumn == column) {
         return this.deep;
      }

      int below = this.blocks.rowDown(this.blocks.solid, column, y, 8);
      BlockState block = tile.rock
         .at(x, z, y, Math.max(1, above), below == 8 ? 64 : below, tile.water[i] != -32768 && y < tile.water[i] ? tile.water[i] + 1 : Integer.MIN_VALUE);
      block = block == null ? Blocks.STONE.defaultBlockState() : block;
      if (isDeep) {
         this.deepColumn = column;
         this.deep = block;
      }

      return block;
   }

   private static boolean isStriped(Holder<Biome> biome) {
      return biome.is(Biomes.BADLANDS) || biome.is(Biomes.WOODED_BADLANDS) || biome.is(Biomes.ERODED_BADLANDS);
   }

   private int color(BlockState block, int side, Holder<Biome> biome, int blockX, int blockZ) {
      if (block.getBlock() instanceof LiquidBlock) {
         return this.colors.water(block, biome, blockX, blockZ, 1, this.colors.top(Blocks.DIRT.defaultBlockState(), biome, blockX, blockZ));
      } else {
         return side == LandQuads.UP ? this.colors.top(block, biome, blockX, blockZ) : this.colors.side(block, biome, blockX, blockZ, side);
      }
   }

   private int sunken(int color, int depth) {
      return this.colors.below(color, Math.clamp(depth, 1, 15));
   }

   private int sunkenWall(int direction, int x, int z, int i, int column, int next, int nextI, int y) {
      LandTile tile = this.tile;
      if (this.blocks.has(this.blocks.water, column, y)) {
         // Ice has a side of its own, and so has lava all the way down.
         if (this.isLiquid(i) ? !tile.wet[i].is(Blocks.WATER) : y == tile.water[i]) {
            return this.paint(x, z, i, column, y, direction, true);
         }

         if (tile.water[i] - tile.ground[i] >= LandBlocks.DARK_FROM) {
            // At the border one looks at it through real water. Any darker than the flat floor above it, it would look like a hole.
            return DARK_GROUND << 1;
         }

         BlockState bed = this.topAt(i, y);
         return this.sunken(bed == null ? 0 : this.colors.top(bed, tile.biome[i], tile.blockX(x), tile.blockZ(z)), tile.water[i] - tile.ground[i]) << 1;
      } else {
         if (this.blocks.isDeepView(next) && this.blocks.built(column, y) != null) {
            // The side of a ship is as dark as the water where it is, not as at the bottom of the sea.
            int paint = this.paint(x, z, i, column, y, direction, true);
            return this.sunken(paint >> 1, tile.water[nextI] - y) << 1 | paint & 1;
         }

         int foot = this.blocks.rowDown(this.blocks.water, next, tile.water[nextI], 15);
         int depth = foot + Math.clamp(tile.water[nextI] - tile.ground[i], 0, foot);
         int paint = this.paint(x, z, i, column, y, direction, true);
         return this.sunken(paint >> 1, (depth + 1) / 2) << 1 | paint & 1;
      }
   }

   private int buriedWall(int direction, int x, int z, int i, int column, int nextI, int y) {
      int depth = this.tile.water[nextI] - this.tile.ground[nextI];
      return (depth >= LandBlocks.DARK_FROM ? DARK_GROUND : this.sunken(this.paint(x, z, i, column, y, direction, true) >> 1, depth)) << 1;
   }

   private int bed(int x, int z, int i, int y) {
      LandTile tile = this.tile;
      BlockState below = tile.snow[i] && !this.isBelow(i, y) ? Blocks.SNOW.defaultBlockState() : this.topAt(i, y);
      int depth = below == null ? 64 : this.waterAt(i, y) - this.groundAt(i, y);
      int bed = LandMesher.bed(
         this.colors,
         depth,
         below == null ? 0 : this.colors.top(below, tile.biome[i], tile.blockX(x), tile.blockZ(z))
      );
      int column = this.blocks.index(x, z);
      return this.blocks.isDeepView(column) && !this.isBelow(i, y) && this.blocks.deepView(column) < depth ? this.colors.bedAt(bed, this.blocks.deepView(column)) : bed;
   }

   private int paint(int x, int z, int i, int column, int y, int side, boolean underSky) {
      LandTile tile = this.tile;
      LandBlocks blocks = this.blocks;
      Holder<Biome> biome = tile.biome[i];
      int blockX = tile.blockX(x);
      int blockZ = tile.blockZ(z);
      boolean top = side == 2;
      BlockState block = blocks.built(column, y);
      if (block == null && blocks.has(blocks.water, column, y)) {
         BlockState wet = this.wetAt(i, y);
         // Below lava is more lava, and of explored land only the highest ice is known: what one sees below that beside air is more of it, water would have run away.
         boolean deep = wet != null && (wet.getBlock() instanceof LiquidBlock ? !wet.is(Blocks.WATER) : tile.simple[i]);
         block = wet != null && (deep || y == this.waterAt(i, y)) ? wet : Blocks.WATER.defaultBlockState();
         BlockState below = tile.snow[i] && !this.isBelow(i, y) ? Blocks.SNOW.defaultBlockState() : this.topAt(i, y);
         // From the side one looks through one block of falling water, not down to its ground.
         int depth = !top && block.is(Blocks.WATER) ? 1 : below == null ? 64 : Math.max(1, this.waterAt(i, y) - this.groundAt(i, y));
         int color = this.colors.water(block, biome, blockX, blockZ, depth, below == null ? 0 : this.colors.top(below, biome, blockX, blockZ));
         return color << 1 | (LandMesher.glows(block) ? 1 : 0);
      }

      if (block == null && !blocks.has(blocks.solid, column, y)) {
         // Air so far inside that the land ends here. It goes on as rock.
         BlockState rock = tile.simple[i] || tile.rock == null ? tile.deep[i] : tile.rock.at(x, z, y, 64, 64, Integer.MIN_VALUE);
         return this.color(rock == null ? Blocks.STONE.defaultBlockState() : rock, top ? LandQuads.NORTH : side, biome, blockX, blockZ) << 1;
      }

      boolean snowy = top && underSky && (block == null ? y == tile.ground[i] && tile.snow[i] : tile.snowyCrown[i]);
      if (snowy) {
         block = Blocks.SNOW.defaultBlockState();
      } else if (block == null) {
         block = this.ground(x, z, i, column, y);
      }

      if (!top) {
         // Grass only has its edge where nothing lies on it. A tree can bring podzol to a place where far land already has ground above it.
         BlockState soil = LandMesher.under(block);
         block = soil == null || side != LandQuads.DOWN && (!blocks.has(blocks.solid, column, y + 1) || this.isFooting(i, column, y)) ? block : soil;
      }

      return this.color(block, side, biome, blockX, blockZ) << 1 | (LandMesher.glows(block) ? 1 : 0);
   }

   /** Then the block is the one that was seen there. Grass keeps its edge below a fence or a chest until the game makes it earth. */
   private boolean isFooting(int i, int column, int y) {
      Footing footing = this.tile.footing;
      return footing != null && this.tile.simple[i] && footing.reaches(i, this.tile.ground[i], this.tile.isKnownDown(i)) && footing.y[i] == y && !this.isBelow(i, y) && this.blocks.built(column, y) == null;
   }

   private void flat(boolean up) {
      LandBlocks blocks = this.blocks;
      int words = blocks.words();
      int next = up ? 1 : -1;
      long[] open = up ? blocks.open : blocks.lit;

      for (long[] layer : this.layers) {
         Arrays.fill(layer, Long.MIN_VALUE);
      }

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int column = blocks.index(x, z);
            int i = LandTile.index(x, z);
            int layer = 0;

            for (int word = words - 1; word >= 0; word--) {
               int at = column * words + word;
               long lit = open[at];
               long beside = up ? lit >>> 1 | (word == words - 1 ? Long.MIN_VALUE : open[at + 1] << 63) : lit << 1 | (word == 0 ? 0L : open[at - 1] >>> 63);

               for (long faces = ~lit & beside; faces != 0L; faces &= ~Long.highestOneBit(faces)) {
                  int y = blocks.minY + word * 64 + 63 - Long.numberOfLeadingZeros(faces);
                  if (blocks.isCovered(column, y + next, up ? Direction.DOWN : Direction.UP)) {
                     continue;
                  }

                  boolean sunken = up && blocks.isClear(column, y + 1);
                  int shade = sunken ? LandLight.OPEN : (blocks.isDark(column, y) ? LandLight.DARK : blocks.shade(column, y + next));
                  int paint = this.paint(x, z, i, column, y, up ? 2 : 5, sunken || blocks.isUnderSky(column, y + next));
                  if (sunken) {
                     int depth = this.tile.water[i] - y;
                     // Where no light comes down any more, all ground looks the same and can be one rectangle.
                     paint = depth >= LandBlocks.DARK_FROM && (paint & 1) == 0 && blocks.built(column, y) == null ? DARK_GROUND << 1 : this.sunken(paint >> 1, depth) << 1 | paint & 1;
                  }

                  boolean water = up && this.isWaterTop(i, column, y);
                  boolean plain = water || sunken || (paint & 1) != 0;
                  if (water) {
                     // The shader mixes in the ground below.
                     paint = this.colors.clear(this.wetAt(i, y), this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z)) << 1 | paint & 1;
                  }

                  int dark = (water ? this.bed(x, z, i, y) : plain || !up ? 0 : this.dark(column, y + 1)) | shade << 8;
                  if (layer == this.layers.size()) {
                     long[] more = new long[1024];
                     Arrays.fill(more, Long.MIN_VALUE);
                     this.layers.add(more);
                  }

                  this.layers.get(layer++)[x * 32 + z] = (long)(up ? y + 1 : y) << 32
                     | (long)dark << 18
                     | (long)(paint >> 1) << 2
                     | (water ? 2 : 0)
                     | paint & 1;
               }
            }
         }
      }

      for (long[] layer : this.layers) {
         this.join(layer, up ? 2 : 5);
      }
   }

   /** As bright as what LandMesher.DEEP_BED stands for. */
   static final int DARK_GROUND = 2 << 10 | 2 << 5 | 2;

   /** Where the ground still gets light, one looks through the surface. Over deeper water it covers what is below, but only as a sheet: from the side one looks under it. */
   private void surfaces() {
      long[] same = new long[1024];
      Arrays.fill(same, Long.MIN_VALUE);
      long[] deep = new long[1024];
      Arrays.fill(deep, Long.MIN_VALUE);
      boolean anyDeep = false;
      boolean any = false;

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int column = this.blocks.index(x, z);
            int i = LandTile.index(x, z);
            int y = this.tile.water[i];
            if (y != -32768 && this.blocks.isClear(column, y)) {
               int dark = this.bed(x, z, i, y) | this.blocks.shade(column, y + 1) << 8;
               if (this.blocks.isDeep(column, y)) {
                  int paint = this.colors.clear(this.tile.wet[i], this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z)) << 1;
                  deep[x * 32 + z] = (long)(y + 1) << 32 | (long)dark << 18 | (long)(paint >> 1) << 2 | 2L | paint & 1;
                  anyDeep = true;
                  continue;
               }

               int color = this.colors.clear(this.tile.wet[i], this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
               same[x * 32 + z] = (long)(y + 1) << 32 | (long)dark << 18 | (long)color << 2 | 2L;
               any = true;
            }
         }
      }

      if (any) {
         this.join(same, 7);
      }

      if (anyDeep) {
         this.join(deep, 2);
      }
   }

   private int dark(int column, int y) {
      int bits = 0;

      for (int i = 0; i < LandMesher.AROUND.length && this.tile.level == 0; i++) {
         int next = column + LandMesher.AROUND[i][0] * this.blocks.wide + LandMesher.AROUND[i][1];
         bits |= this.blocks.isBody(next, y) ? 1 << i : 0;
      }

      return bits;
   }

   private void join(long[] same, int group) {
      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            long key = same[x * 32 + z];
            if (key != Long.MIN_VALUE) {
               int sizeZ = 1;

               while (z + sizeZ < 32 && same[x * 32 + z + sizeZ] == key) {
                  sizeZ++;
               }

               int sizeX = 1;

               while (x + sizeX < 32 && LandMesher.isAll(same, (x + sizeX) * 32 + z, sizeZ, key)) {
                  sizeX++;
               }

               for (int i = 0; i < sizeX; i++) {
                  Arrays.fill(same, (x + i) * 32 + z, (x + i) * 32 + z + sizeZ, Long.MIN_VALUE);
               }

               int y = (int)(key >> 32);
               int color = (int)(key >> 2) & 65535;
               int dark = (int)(key >> 18) & 8191;
               boolean glows = (key & 1L) != 0L;
               if (group != 5) {
                  this.quads.add(group, LandQuads.flat(x, z, sizeX, sizeZ, y, color, dark, (key & 2L) != 0L, glows), y - 1, y);
               } else {
                  this.quads.add(5, LandQuads.ceiling(x, z, sizeX, sizeZ, y, color, dark, glows), y, y + 1);
               }
            }
         }
      }
   }

   private void walls(int direction, int towardsX, int towardsZ) {
      List<LandMesher.Run> open = new ArrayList<>();
      List<LandMesher.Run> still = new ArrayList<>();
      List<LandMesher.Run> pool = new ArrayList<>();
      int last = towardsX + towardsZ < 0 ? 0 : 31;

      for (int line = 0; line < 32; line++) {
         for (int along = 0; along < 32; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            this.findWalls(direction, x, z, towardsX, towardsZ, line == last);
            int from = 0;

            for (int i = 0; i < this.count; i++) {
               int look = this.looks[i];
               boolean water = (look & 1) != 0;
               boolean stands = (look & 2) != 0;
               int shade = look >> 2;
               boolean glows = (this.paints[i] & 1) != 0;

               while (from < open.size() && open.get(from).top() > this.tops[i]) {
                  LandMesher.Run done = open.get(from++);
                  done.end(this.quads);
                  pool.add(done);
               }

               LandMesher.Run run;
               if (from < open.size() && open.get(from).goesOn(this.tops[i], this.bottoms[i], this.paints[i] >> 1, water, stands, shade, glows)) {
                  run = open.get(from++);
               } else {
                  run = pool.isEmpty() ? new LandMesher.Run(direction, direction) : pool.removeLast();
                  run.start(this.quads, x, z, this.tops[i], this.bottoms[i], this.paints[i] >> 1, water, stands, shade, glows);
               }

               still.add(run);
            }

            while (from < open.size()) {
               LandMesher.Run done = open.get(from);
               done.end(this.quads);
               pool.add(done);
               from++;
            }

            List<LandMesher.Run> old = open;
            open = still;
            still = old;
            still.clear();
         }

         for (LandMesher.Run run : open) {
            run.end(this.quads);
            pool.add(run);
         }

         open.clear();
      }
   }

   private void findWalls(int direction, int x, int z, int towardsX, int towardsZ, boolean edge) {
      LandBlocks blocks = this.blocks;
      int words = blocks.words();
      int column = blocks.index(x, z);
      int next = blocks.index(x + towardsX, z + towardsZ);
      int i = LandTile.index(x, z);
      int nextI = LandTile.index(x + towardsX, z + towardsZ);
      boolean ice = !this.isLiquid(i) && this.isLiquid(nextI);
      int from = Integer.MAX_VALUE;
      int to = Integer.MIN_VALUE;
      if (edge) {
         int here = this.end(column, i);
         int there = this.end(next, nextI);
         if (here != -32768) {
            to = there == -32768 ? here : Math.min(here, there);
            from = there == -32768 ? to - 16 : LandMesher.skirt(to + 1, this.tile.step);
            from = this.tile.isIceberg(i) ? Math.max(from, this.tile.sea - 8) : from;
         }
      }

      this.count = 0;
      int wall = -1;
      int lastY = Integer.MIN_VALUE;

      for (int word = words - 1; word >= 0; word--) {
         int here = column * words + word;
         int there = next * words + word;
         long faces = ~blocks.open[here] & blocks.open[there] | ~blocks.lit[here] & blocks.lit[there];
         long above = blocks.lit[there] >>> 1 | (word == words - 1 ? 0L : blocks.lit[there + 1] << 63);
         faces |= (ice ? blocks.solid[here] | blocks.water[here] : blocks.solid[here]) & blocks.water[there] & above;
         int lowest = blocks.minY + word * 64;
         if (from <= lowest + 63 && to >= lowest) {
            faces |= ~blocks.open[here] & -1L << Math.max(0, from - lowest) & -1L >>> 63 - Math.min(63, to - lowest);
         }

         if (edge) {
            long grown = blocks.plants[there] | blocks.solid[there] & ~blocks.before[there];
            faces |= (blocks.solid[here] | blocks.plants[here]) & grown;
         }

         for (; faces != 0L; faces &= ~Long.highestOneBit(faces)) {
            int y = lowest + 63 - Long.numberOfLeadingZeros(faces);
            if (blocks.isCovered(next, y, BESIDE[direction])) {
               continue;
            }

            boolean open = blocks.has(blocks.lit, next, y);
            // Water and lava are drawn 1/9 block lower, so the wall beside their highest block stands out of them and is dry.
            boolean dry = !open && this.isWaterTop(nextI, next, y) && blocks.has(blocks.lit, next, y + 1) && !this.isWaterTop(i, column, y);
            // What only closes the edge of a tile can stand in a cave that isn't drawn: no open sky there either.
            int shade = open || dry ? (blocks.isDark(column, y) ? LandLight.DARK : blocks.shade(next, dry ? y + 1 : y)) : blocks.isDark(next, y) ? LandLight.DARK : LandLight.OPEN;
            // At the edge there may be real water next to it, and one can look through that.
            boolean sunken = !dry && (blocks.isClear(next, y) || edge && blocks.has(blocks.water, next, y) && !this.isBelow(nextI, y));
            // Below the bed of the sea beside it one only looks at it where the game leaves out the bed, and there it is as dark as that.
            boolean buried = edge && !sunken && !dry && !open && y <= this.tile.ground[nextI] && this.tile.isSea(nextI) && !this.isBelow(nextI, y);
            int paint = buried
               ? this.buriedWall(direction, x, z, i, column, nextI, y)
               : sunken ? this.sunkenWall(direction, x, z, i, column, next, nextI, y) : this.paint(x, z, i, column, y, direction, true);
            boolean water = this.isWaterTop(i, column, y);
            if (wall >= 0 && y == lastY - 1 && this.paints[wall] == paint && this.looks[wall] >> 2 == shade && !water) {
               this.bottoms[wall] = y;
            } else {
               wall = this.addWall(y, paint, shade << 2 | (water ? 1 : 0));
            }

            lastY = y;
            if (open && !edge && this.tile.level == 0 && blocks.has(blocks.solid, next, y - 1)) {
               this.looks[wall] = this.looks[wall] | 2;
            }
         }
      }
   }

   private int end(int column, int i) {
      LandBlocks blocks = this.blocks;
      int ground = blocks.top(blocks.solid, column);
      return this.tile.water[i] != -32768 && blocks.isClear(column, this.tile.water[i]) ? Math.max(ground, this.tile.water[i] - blocks.darkFrom(column)) : Math.max(ground, blocks.top(blocks.water, column));
   }

   private int addWall(int y, int paint, int look) {
      int wall = this.count++;
      if (wall == this.tops.length) {
         this.tops = Arrays.copyOf(this.tops, wall * 2);
         this.bottoms = Arrays.copyOf(this.bottoms, wall * 2);
         this.paints = Arrays.copyOf(this.paints, wall * 2);
         this.looks = Arrays.copyOf(this.looks, wall * 2);
      }

      this.tops[wall] = y + 1;
      this.bottoms[wall] = y;
      this.paints[wall] = paint;
      this.looks[wall] = look;
      return wall;
   }

   private void seams(Seams seams, int direction, int towardsX, int towardsZ) {
      int chunk = 16 >> this.tile.level;
      seams.start(direction);

      for (int line = towardsX + towardsZ < 0 ? 0 : chunk - 1; line < 32; line += chunk) {
         for (int along = 0; along < 32; along++) {
            if (along % chunk == 0) {
               seams.end();
            }

            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            this.seam(seams, direction, x, z, LandTile.index(x, z), LandTile.index(x + towardsX, z + towardsZ));
         }

         seams.end();
      }
   }

   /** On a slope the feet of the seams would all be at another height, and the walls below them as many narrow strips. */
   private static int foot(int y) {
      return CLOSED_CAVES ? Math.floorDiv(y, CRUST) * CRUST : y;
   }

   private void seam(Seams seams, int direction, int x, int z, int here, int next) {
      LandTile tile = this.tile;
      int top = Math.max(tile.ground[here], tile.water[here]) + 1;
      BlockState block = tile.top[here];
      // Below what hangs in the air there is nothing that a seam could belong to.
      int end = tile.hollows != null && tile.hollows.has(here) ? tile.hollows.roof[here] : Integer.MIN_VALUE;
      // shortcut: the grounds of further gaps only get the dark seam of deepSeams, not the bright one of the largest. Add it if somebody sees that
      int gap = Gaps.roofBelow(tile.gaps, here, tile.ground[here]);
      if (tile.ground[here] != -32768 && block != null) {
         int blockX = tile.blockX(x);
         int blockZ = tile.blockZ(z);
         if (tile.water[here] > tile.ground[here]) {
            int depth = tile.water[here] - tile.ground[here];
            boolean clear = this.blocks.isClear(this.blocks.index(x, z), tile.water[here]);
            int color = this.colors.below(this.colors.top(block, tile.biome[here], blockX, blockZ), depth);
            if (clear) {
               seams.begin(x, z, tile.ground[here] + 1, Math.max(Math.max(end, gap), foot(tile.ground[here] + 1 - 8)), color, false, false);
            } else {
               seams.begin(x, z, top, Math.max(Math.max(end, gap), foot(top - depth - 8)), color, this.isLiquid(here), false);
            }
         } else {
            int beside = Math.max(tile.ground[next], tile.water[next]);
            int from = beside == -32768 ? top : Math.min(top, beside + 1);
            // Above a cave there may be air in that place, and air would get the block of a surface.
            // Where every block above the footing is known (Middle), the deep block is counted from the footing, as SurfaceReader counts it.
            int ground = tile.isKnownDown(here) ? Math.min(tile.ground[here], tile.footing.y[here]) : tile.ground[here];
            BlockState deep = LandMesher.earth(this.ground(x, z, here, this.blocks.index(x, z), ground - 5));
            int color = this.colors.side(deep, tile.biome[here], blockX, blockZ, direction);
            boolean isShore = tile.isSea(next);
            seams.begin(x, z, from, Math.max(Math.max(end, gap), foot(from - 8)), isShore ? this.sunken(color, tile.water[next] - tile.ground[next]) : color, false, !isShore && LandMesher.glows(deep));
         }

         if (end != Integer.MIN_VALUE) {
            int beside = tile.hollows.has(next) && tile.hollows.surface(here) < tile.hollows.roof[next] ? tile.hollows.surface(next) : Math.max(tile.ground[next], tile.water[next]);
            LandMesher.belowSeam(seams, tile, this.colors, direction, x, z, here, next, beside + 1, true);
         }

         seams.done();
      } else {
         seams.end();
      }
   }

   /**
    * A cave of real chunks can end where distant land begins. Distant land has only a crust there, and one looks below it at the land behind. So under the
    * seam a dark wall goes down to the bottom of the world, except where the air of distant land is open itself: that has its own walls, and nothing may
    * hang below an island in the air.
    */
   private void deepSeams(Seams seams, int direction, int towardsX, int towardsZ) {
      int chunk = 16 >> this.tile.level;
      int bottom = Math.max(this.blocks.minY, LandQuads.LOWEST);
      seams.start(direction);

      for (int line = towardsX + towardsZ < 0 ? 0 : chunk - 1; line < SIZE; line += chunk) {
         for (int along = 0; along < SIZE; along++) {
            if (along % chunk == 0) {
               seams.end();
            }

            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int i = LandTile.index(x, z);
            if (this.tile.ground[i] == LandTile.NONE) {
               seams.end();
               continue;
            }

            BlockState deep = this.tile.deep[i] == null ? Blocks.STONE.defaultBlockState() : this.tile.deep[i];
            seams.beginDeep(x, z, this.colors.side(deep, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z), direction));
            int column = this.blocks.index(x, z);
            int top = this.tile.ground[i] + 1;
            boolean isSea = this.tile.hollows != null && this.tile.hollows.has(i) && Beds.isSeaBelow(this.tile.hollows, i);

            while (top > bottom) {
               int next = this.blocks.below(this.blocks.open, column, top - 1, bottom, false);
               int end = this.blocks.below(this.blocks.open, column, next, bottom, true);
               if (next < bottom) {
                  break;
               }

               // As in the open sea it begins at the bed and not at the surface.
               Gaps.Gap gap = this.gap(i, next);
               boolean isGapSea = gap != null && next <= gap.water() && gap.wet() != null && gap.wet().is(Blocks.WATER);
               int first = isGapSea ? Math.min(next, gap.ground())
                  : isSea && gap == null && next <= this.tile.hollows.water[i] ? Math.min(next, this.tile.hollows.ground[i]) : next;
               seams.deep(first + 1, end + 1);
               top = end + 1;
            }

            seams.done();
         }

         seams.end();
      }
   }

   private void trunks() {
      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int column = this.blocks.index(x, z);
            BlockState trunk = this.blocks.trunk[column];
            int top = this.blocks.trunkTop[column];
            int bottom = this.blocks.trunkBottom[column];
            if (trunk != null && top > bottom) {
               for (int direction = 0; direction < 5; direction++) {
                  if (direction != 2) {
                     int color = this.colors.side(trunk, this.tile.biome[LandTile.index(x, z)], this.tile.blockX(x), this.tile.blockZ(z), direction);
                     this.quads.add(direction, LandQuads.trunk(direction, x, z, top, bottom, color, LandMesher.glows(trunk)), bottom, top);
                  }
               }
            }
         }
      }
   }
}
