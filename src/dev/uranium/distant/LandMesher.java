package dev.uranium.distant;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public final class LandMesher {
   private static final int SIZE = 32;
   static final int CRUST = 4;
   static final int SEAM = 8;
   private static final int LAST_SEAM = 2;
   static final int THIN = 16;
   private static final int SKIRT = 32;
   private static final int NOTHING = Integer.MIN_VALUE;
   static final int[][] AROUND = new int[][]{{0, -1}, {0, 1}, {-1, 0}, {1, 0}, {-1, -1}, {1, -1}, {-1, 1}, {1, 1}};
   private static final int IN_SHADE = 256;
   static final int DEEPEST = 15;
   private final LandTile tile;
   private final LandColors colors;
   private final @Nullable BlendedColors blended;
   private final LandQuads.Builder quads = new LandQuads.Builder();
   private final int[] surface = new int[1156];
   private final int[] ground = new int[1156];
   private final @Nullable Hollows hollows;
   private final @Nullable Islands islands;
   private final List<LandMesher.Run> runs = new ArrayList<>();
   private int used;
   private final int[] below;
   private final boolean[] low = new boolean[1156];
   private final @Nullable BlockState[] top;
   private final @Nullable BlockState[] deep;
   /** What each top shows with Calm Colors, null without them. */
   private final int @Nullable [] calm;
   private final boolean[] banded;
   private final int[] calmTops;
   private final int[] calmDeeps;
   private @Nullable Canopy lastCanopy;
   private @Nullable Holder<Biome> lastBiome;
   private boolean lastSnow;
   private int lastGround;
   private int lastMean;
   private @Nullable Canopy sideCanopy;
   private @Nullable Holder<Biome> sideBiome;
   private boolean sideSnow;
   private int sideMean;
   /** Of the walls at the edge of the tile, see sunk. */
   private LandMesher.Run inWater;
   private LandMesher.Run belowBed;
   /** Side by side, blocks darken each other's corners, and crowns are full of steps: so bright is a crown, from above and from the side. */
   private static final float CROWNS = 0.88F;
   /** Ground that is wholly covered by trees would be so much darker. The more of them, the darker what one still sees between them. */
   private static final float SHADE_OF_TREES = 0.4F;
   /** A layer of snow is the eighth part of a block high. */
   private static final float SNOW_ON_SIDES = 0.125F;

   private LandMesher(LandTile tile, LandColors colors, @Nullable BlendedColors blended) {
      this.tile = tile;
      this.blended = blended;
      this.colors = colors;
      boolean coarse = tile.level >= LandSource.FIRST_PAINTED;
      this.top = coarse ? Rocks.most(tile.top) : tile.top;
      this.deep = coarse ? Rocks.most(tile.deep) : tile.deep;
      this.islands = Islands.of(tile);
      this.hollows = this.islands == null ? tile.hollows : null;
      this.below = new int[this.hollows == null ? 0 : 1156];

      for (int i = 0; i < this.below.length; i++) {
         int highest = this.hollows.surface(i);
         this.below[i] = highest == -32768 ? Integer.MIN_VALUE : highest + 1;
      }

      for (int i = 0; i < this.surface.length; i++) {
         int highest = Math.max(tile.ground[i], tile.water[i]);
         this.ground[i] = highest == -32768 ? Integer.MIN_VALUE : highest + 1;
         boolean bush = tile.crown[i] != -32768 && tile.under[i] <= this.ground[i] && this.ground[i] != Integer.MIN_VALUE;
         this.surface[i] = bush ? tile.crown[i] + 1 : this.ground[i];
         this.low[i] = !bush && this.isWet(i) && tile.wet[i].getBlock() instanceof LiquidBlock;
      }

      this.banded = new boolean[coarse && tile.calm ? 1156 : 0];
      this.calm = coarse && tile.calm ? this.calm() : null;
      this.calmTops = new int[this.calm == null ? 0 : 1156];
      this.calmDeeps = new int[this.calm == null ? 0 : 1156];
   }

   public static LandQuads mesh(LandTile tile, LandColors colors) {
      BlendedColors blended = BlendedColors.of(tile);
      colors.blended(blended);
      if (tile.blocks != null) {
         return BlockMesher.mesh(tile, tile.blocks, colors);
      }

      colors.planted(false);
      LandMesher mesher = new LandMesher(tile, colors, blended);
      mesher.tops();
      if (mesher.islands == null) {
         mesher.walls(0, 0, -1);
         mesher.walls(4, 0, 1);
         mesher.walls(1, -1, 0);
         mesher.walls(3, 1, 0);
      } else {
         mesher.islandFlats();
         mesher.islandWalls(0, 0, -1);
         mesher.islandWalls(4, 0, 1);
         mesher.islandWalls(1, -1, 0);
         mesher.islandWalls(3, 1, 0);
      }

      mesher.crowns();
      if (mesher.hollows != null) {
         mesher.hollowFlats();
         mesher.hollowWalls(0, 0, -1);
         mesher.hollowWalls(4, 0, 1);
         mesher.hollowWalls(1, -1, 0);
         mesher.hollowWalls(3, 1, 0);
      }

      if (tile.level <= LAST_SEAM) {
         Seams seams = new Seams(mesher.quads, tile.level, mesher::belowInAir);
         Beds.add(tile, null, colors, mesher.quads, seams);
         mesher.seams(seams, 0, 0, -1);
         mesher.seams(seams, 4, 0, 1);
         mesher.seams(seams, 1, -1, 0);
         mesher.seams(seams, 3, 1, 0);
      }

      mesher.quads.floor = mesher.islands == null ? mesher.floor() : LandQuads.LOWEST;
      mesher.quads.shine(tile);
      // Shapes of explored land that were too far away: made again when one comes closer.
      mesher.quads.isPlain = tile.isPlain;
      // Pieces of single blocks always have the part for corners. This one doesn't know them.
      mesher.quads.picture = tile.picture == null || tile.level > 0 ? tile.picture : Shading.withCorners(tile.picture, (x, z) -> 0, (x, z) -> 0);
      return mesher.quads.build();
   }

   /** Then its color belongs to this column alone and not to its biome. */
   private boolean isBlended(int x, int z) {
      return this.blended != null && this.blended.isMixed(this.tile.blockX(x), this.tile.blockZ(z));
   }

   private boolean isHollow(int i) {
      return this.hollows != null && this.hollows.has(i);
   }

   private int beside(int i, int top) {
      return this.isHollow(i) && top <= this.hollows.roof[i] ? this.below[i] : this.surface[i];
   }

   /** See Seams.Air. Air is only known between a roof and the land below it. */
   private int belowInAir(int x, int z, int y, int lowest, boolean isOpen) {
      int i = LandTile.index(x, z);
      if (!this.isHollow(i)) {
         return isOpen ? lowest - 1 : y;
      }

      int roof = this.hollows.roof[i];
      int land = this.below[i];
      if (isOpen) {
         int highest = Math.min(y, roof - 1);
         return highest >= Math.max(land, lowest) ? highest : lowest - 1;
      } else {
         return y >= roof || y < land ? y : Math.max(land, lowest) - 1;
      }
   }

   private boolean isLowBelow(int i) {
      return this.hollows.isWet(i) && this.hollows.wet[i].getBlock() instanceof LiquidBlock;
   }

   private boolean isWet(int i) {
      return this.tile.water[i] != -32768 && this.tile.water[i] > this.tile.ground[i];
   }

   private boolean isBush(int i) {
      return this.surface[i] != this.ground[i];
   }

   private boolean isCrown(int i) {
      return this.tile.crown[i] != -32768 && this.ground[i] != Integer.MIN_VALUE && this.tile.under[i] > this.ground[i];
   }

   static boolean glows(@Nullable BlockState block) {
      return LandLight.glows(block);
   }

   private int crownColor(int x, int z) {
      int i = LandTile.index(x, z);
      return this.colors
         .top(this.tile.snowyCrown[i] ? Blocks.SNOW.defaultBlockState() : this.tile.leaves[i], this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
   }

   /**
    * What one sees of a column's area from above. For plants that is known: how much of such ground which leaves cover. The ground is only known in one place
    * out of 8 x 8 blocks or more, which is chance, so the eight columns around count as well, the nearer ones more. Water keeps its own color, so that
    * shores stay sharp, and so does what glows. Badlands are left out: one knows them by their bands, and those are closer to real land unmixed.
    */
   private int[] calm() {
      Holder<Biome> last = null;
      boolean banded = false;

      for (int i = 0; i < this.banded.length; i++) {
         Holder<Biome> biome = this.tile.biome[i];
         if (biome != last && biome != null) {
            last = biome;
            banded = biome.is(BiomeTags.IS_BADLANDS);
         }

         this.banded[i] = biome != null && banded;
      }

      int[] own = new int[1156];
      boolean[] land = new boolean[1156];

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            land[i] = !this.banded[i] && this.surface[i] != NOTHING && this.top[i] != null && (this.isBush(i) || !this.isWet(i)) && !glows(this.isBush(i) ? this.tile.leaves[i] : this.top[i]);
            own[i] = land[i] ? this.meanColor(x, z) : 0;
         }
      }

      int[] calm = own.clone();
      int[] near = new int[9];
      int[] shares = new int[9];

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = LandTile.index(x, z);
            if (land[i]) {
               int count = 0;
               boolean same = true;

               for (int dx = -1; dx <= 1; dx++) {
                  for (int dz = -1; dz <= 1; dz++) {
                     int at = i + dx * 34 + dz;
                     if (land[at]) {
                        near[count] = own[at];
                        shares[count++] = (2 - Math.abs(dx)) * (2 - Math.abs(dz));
                        same &= own[at] == own[i];
                     }
                  }
               }

               // Where all is the same, the ground keeps its texture.
               calm[i] = same ? own[i] : this.colors.mean(near, shares, count);
            } else if (this.surface[i] != NOTHING) {
               calm[i] = this.ownColor(x, z);
            }
         }
      }

      return calm;
   }

   private int meanColor(int x, int z) {
      int i = LandTile.index(x, z);
      Canopy canopy = this.canopy(i);
      if (canopy == null || canopy.leaves.length == 0) {
         return this.ownColor(x, z);
      }

      int ground = this.groundColor(x, z);
      if (this.isBlended(x, z)) {
         return this.leaves(canopy, x, z, true, ground);
      }

      if (canopy != this.lastCanopy || ground != this.lastGround || this.tile.biome[i] != this.lastBiome || this.tile.snow[i] != this.lastSnow) {
         this.lastCanopy = canopy;
         this.lastGround = ground;
         this.lastBiome = this.tile.biome[i];
         this.lastSnow = this.tile.snow[i];
         this.lastMean = this.leaves(canopy, x, z, true, ground);
      }

      return this.lastMean;
   }

   /** Null for land known from real chunks, which has its own trees. */
   private @Nullable Canopy canopy(int i) {
      return this.tile.canopy == null || this.tile.seen[i] || this.banded[i] ? null : this.tile.canopy[i];
   }

   /**
    * All leaves of a landscape in one color. From above the ground between them is in it as well, the side of a forest is leaves and as much of the trunks as one
    * really sees. Between trunks one looks at the leaves of the trees behind, so the shade there is a darker color of the leaves and not that of the bark.
    * The numbers were counted in real chunks of many kinds of forest.
    */
   private int leaves(Canopy canopy, int x, int z, boolean above, int ground) {
      int i = LandTile.index(x, z);
      int count = canopy.leaves.length;
      boolean snowy = this.tile.snow[i];
      int[] seen = new int[count + 2];
      float[] shares = new float[count + 2];
      int all = above ? canopy.ground : 0;

      for (int kind = 0; kind < count; kind++) {
         all += above ? canopy.shares[kind] : canopy.sides[kind];
      }

      float trunks = canopy.trunk == null ? 0.0F : canopy.trunks;
      float snow = snowy ? SNOW_ON_SIDES : 0.0F;
      float bright = above ? snowy ? 1.0F : CROWNS : CROWNS * (1.0F - trunks) * (1.0F - snow);

      for (int kind = 0; kind < count; kind++) {
         BlockState leaves = above && snowy ? Blocks.SNOW.defaultBlockState() : canopy.leaves[kind];
         seen[kind] = above
            ? this.colors.top(leaves, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z))
            : this.colors.side(leaves, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
         shares[kind] = bright * (above ? canopy.shares[kind] : canopy.sides[kind]) / all;
      }

      if (above) {
         seen[count] = ground;
         shares[count] = (1.0F - SHADE_OF_TREES * (all - canopy.ground) / all) * canopy.ground / all;
         return this.colors.together(seen, shares, count + 1);
      }

      if (trunks > 0.0F) {
         seen[count] = this.colors.side(canopy.trunk, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
         shares[count++] = CROWNS * trunks;
      }

      if (snowy) {
         seen[count] = this.colors.top(Blocks.SNOW.defaultBlockState(), this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
         shares[count++] = snow;
      }

      return this.colors.together(seen, shares, count) | (canopy.isLeafyBeside ? LandQuads.LEAFY : 0);
   }

   private int crownSide(int x, int z, int direction) {
      int i = LandTile.index(x, z);
      Canopy canopy = this.canopy(i);
      if (canopy == null || canopy.leaves.length == 0) {
         return this.colors.side(this.tile.leaves[i], this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z), direction);
      }

      if (this.isBlended(x, z)) {
         return this.leaves(canopy, x, z, false, 0);
      }

      if (canopy != this.sideCanopy || this.tile.biome[i] != this.sideBiome || this.tile.snow[i] != this.sideSnow) {
         this.sideCanopy = canopy;
         this.sideSnow = this.tile.snow[i];
         this.sideBiome = this.tile.biome[i];
         this.sideMean = this.leaves(canopy, x, z, false, 0);
      }

      return this.sideMean;
   }

   /** The side of a rock. With Calm Colors rock is mixed as it lies there, a lump in one of nine columns gives a ninth of the color. */
   private int rockSide(@Nullable BlockState[] mixed, int[] known, BlockState block, int x, int z, int direction) {
      int i = LandTile.index(x, z);
      if (this.calm == null || this.banded[i] || !Rocks.isRock(block)) {
         return this.colors.side(block, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z), direction);
      }

      if (known[i] == 0) {
         int[] near = new int[9];
         int[] shares = new int[9];
         int count = 0;
         boolean same = true;

         for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
               BlockState rock = mixed[i + dx * 34 + dz];
               if (rock != null && Rocks.isRock(rock)) {
                  near[count] = this.colors.side(rock, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z));
                  same &= near[count] == near[0];
                  shares[count++] = (2 - Math.abs(dx)) * (2 - Math.abs(dz));
               }
            }
         }

         known[i] = (same ? near[0] : this.colors.mean(near, shares, count)) + 1;
      }

      return known[i] - 1;
   }

   /** Water alone. The shader mixes in the ground below: mixed here, dark blue would be rounded to another color than that of the clear water beside it. */
   private int surfaceColor(BlockState wet, int x, int z) {
      return this.colors.clear(wet, this.tile.biome[LandTile.index(x, z)], this.tile.blockX(x), this.tile.blockZ(z));
   }

   private int topColor(int x, int z) {
      return this.calm == null ? this.ownColor(x, z) : this.calm[LandTile.index(x, z)];
   }

   private int ownColor(int x, int z) {
      int i = LandTile.index(x, z);
      if (this.isBush(i)) {
         return this.crownColor(x, z);
      }

      int color = this.groundColor(x, z);
      return this.tile.leaves[i] != null && this.tile.crown[i] == -32768 ? this.colors.mix(color, this.crownColor(x, z), this.tile.cover[i]) : color;
   }

   private int groundColor(int x, int z) {
      int i = LandTile.index(x, z);
      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      Holder<Biome> biome = this.tile.biome[i];
      BlockState top = this.tile.snow[i] ? Blocks.SNOW.defaultBlockState() : this.top[i];
      int ground = top == null ? 0 : this.colors.top(top, biome, blockX, blockZ);
      if (!this.isWet(i)) {
         return ground;
      }

      int depth = top == null ? 64 : this.tile.water[i] - this.tile.ground[i];
      return this.colors.water(this.tile.wet[i], biome, blockX, blockZ, depth, ground);
   }

   private int floor() {
      int lowest = Integer.MAX_VALUE;

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = LandTile.index(x, z);
            int height = this.isHollow(i) ? this.below[i] : this.surface[i];
            lowest = Math.min(lowest, height == Integer.MIN_VALUE ? -2048 : height - 1);
         }
      }

      return lowest;
   }

   private int bed(int x, int z, int i) {
      BlockState top = this.tile.snow[i] ? Blocks.SNOW.defaultBlockState() : this.top[i];
      return top == null
         ? DEEP_BED
         : bed(this.colors, this.tile.water[i] - this.tile.ground[i], this.colors.top(top, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z)));
   }

   /** How deep, up to 15, and how bright the ground is. In deep water all ground is equally bright, it can hardly be seen, and so the sea is one large rectangle. */
   static int bed(LandColors colors, int depth, int ground) {
      if (depth >= 15) {
         return DEEP_BED;
      }

      int plain = colors.mix(ground, ground, 0.0F);
      int bright = ((plain >> 10) * 2 + (plain >> 5 & 31) * 5 + (plain & 31)) / 16;
      return Math.max(1, depth) | Math.min(15, bright) << 4;
   }

   private static final int DEEP_BED = 15 | 9 << 4;

   private void tops() {
      long[] same = new long[1024];

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = LandTile.index(x, z);
            if (this.surface[i] == Integer.MIN_VALUE) {
               same[x * 32 + z] = Long.MIN_VALUE;
            } else {
               boolean glows = glows(this.isBush(i) ? this.tile.leaves[i] : (this.isWet(i) ? this.tile.wet[i] : this.top[i]));
               int dark = this.low[i] ? this.bed(x, z, i) : (!this.isWet(i) && !glows ? this.dark(this.surface, x, z) | this.leafy(i) | (this.isCrown(i) ? 256 : this.betweenTrees(i) << 8) : 0);
               same[x * 32 + z] = (long)this.surface[i] << 32 | (long)dark << 18 | (long)(this.low[i] ? this.surfaceColor(this.tile.wet[i], x, z) : this.topColor(x, z)) << 2 | (this.low[i] ? 2 : 0) | (glows ? 1 : 0);
            }
         }
      }

      this.flat(same);
   }

   private int leafy(int i) {
      Canopy canopy = this.calm == null || !this.isBush(i) || this.tile.snow[i] ? null : this.canopy(i);
      return canopy != null && canopy.isLeafyAbove ? LandQuads.LEAFY_CORNERS : 0;
   }

   /** With Distant Shading ground between trees gets less light, up to three levels. Finer land knows the light below leaves itself. */
   private int betweenTrees(int i) {
      if (!this.tile.shaded || this.tile.level < LandSource.FIRST_PAINTED || this.isBush(i)) {
         return 0;
      }

      int trees = 0;

      for (int side = 0; side < 4; side++) {
         int next = i + AROUND[side][0] * 34 + AROUND[side][1];
         trees += this.isBush(next) && this.surface[next] > this.surface[i] ? 1 : 0;
      }

      return Math.min(trees, 3);
   }

   private int dark(int[] heights, int x, int z) {
      int bits = 0;
      int here = heights[LandTile.index(x, z)];

      for (int i = 0; i < AROUND.length && this.tile.level == 0; i++) {
         int next = LandTile.index(x + AROUND[i][0], z + AROUND[i][1]);
         bits |= (heights == this.surface ? this.beside(next, here) : heights[next]) > here ? 1 << i : 0;
      }

      return bits;
   }

   private void flat(long[] same) {
      this.flat(same, true);
   }

   private void flat(long[] same, boolean up) {
      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            long key = same[x * 32 + z];
            if (key != Long.MIN_VALUE) {
               int sizeZ = 1;

               while (z + sizeZ < 32 && same[x * 32 + z + sizeZ] == key) {
                  sizeZ++;
               }

               int sizeX = 1;

               while (x + sizeX < 32 && isAll(same, (x + sizeX) * 32 + z, sizeZ, key)) {
                  sizeX++;
               }

               for (int i = 0; i < sizeX; i++) {
                  Arrays.fill(same, (x + i) * 32 + z, (x + i) * 32 + z + sizeZ, Long.MIN_VALUE);
               }

               int y = (int)(key >> 32);
               if (!up) {
                  this.quads.add(5, LandQuads.ceiling(x, z, sizeX, sizeZ, y, (int)(key >> 2) & 65535, (int)(key >> 18) & 8191, (key & 1L) != 0L), y, y + 1);
               } else {
                  this.quads
                     .add(
                        2,
                        LandQuads.flat(x, z, sizeX, sizeZ, y, (int)(key >> 2) & 65535, (int)(key >> 18) & 8191, (key & 2L) != 0L, (key & 1L) != 0L),
                        y - 1,
                        y
                     );
               }
            }
         }
      }
   }

   static boolean isAll(long[] values, int from, int count, long value) {
      for (int i = 0; i < count; i++) {
         if (values[from + i] != value) {
            return false;
         }
      }

      return true;
   }

   private void walls(int direction, int towardsX, int towardsZ) {
      this.inWater = new LandMesher.Run(direction, direction);
      this.belowBed = new LandMesher.Run(direction, direction);
      LandMesher.Run bush = new LandMesher.Run(direction, direction);
      LandMesher.Run crust = new LandMesher.Run(direction, direction);
      LandMesher.Run earth = new LandMesher.Run(direction, direction);
      LandMesher.Run rock = new LandMesher.Run(direction, direction);

      for (int line = 0; line < 32; line++) {
         for (int along = 0; along < 32; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int here = LandTile.index(x, z);
            int next = LandTile.index(x + towardsX, z + towardsZ);
            boolean edge = line == (towardsX + towardsZ < 0 ? 0 : 31);
            this.wall(direction, bush, crust, earth, rock, x, z, here, next, edge);
         }

         this.inWater.end(this.quads);
         this.belowBed.end(this.quads);
         bush.end(this.quads);
         crust.end(this.quads);
         earth.end(this.quads);
         rock.end(this.quads);
      }
   }

   private boolean isGentle(int next, int top, int bottom) {
      return this.tile.step >= 4 && top - Math.max(bottom, this.ground[next]) <= this.tile.step;
   }

   private boolean isStanding(int here, int next, int top, int bottom) {
      return this.tile.footing != null && this.top[here] != null && this.tile.footing.reaches(here, top - 1) && !this.isGentle(next, top, bottom);
   }

   /** The earth below the grass that something stands on, null for other ground. */
   private @Nullable BlockState turf(int here) {
      return this.tile.step <= 2 ? under(this.tile.footing.block[here]) : null;
   }

   /** The side of something that stands on the land: the block itself, then the ground below it, then the deep one. Nobody else needs bush there, unless there is a bush. */
   private void standing(int direction, LandMesher.Run bush, LandMesher.Run crust, LandMesher.Run earth, LandMesher.Run rock, int x, int z, int here, int top, int bottom, boolean stands) {
      Footing footing = this.tile.footing;
      Holder<Biome> biome = this.tile.biome[here];
      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      int foot = Math.max(bottom, footing.y[here] + 1);
      int middle = Math.max(bottom, footing.y[here] + 1 - Footing.CRUST);
      BlockState block = this.top[here];
      BlockState ground = footing.block[here];
      BlockState soil = this.turf(here);
      boolean hasEdge = soil != null && !this.isBush(here);
      (hasEdge ? bush : crust).add(this.quads, x, z, top, foot, this.colors.side(block, biome, blockX, blockZ, direction), false, stands && foot == bottom, glows(block));
      if (hasEdge) {
         int turf = Math.max(middle, foot - 1);
         if (foot > turf) {
            crust.add(this.quads, x, z, foot, turf, this.colors.side(ground, biome, blockX, blockZ, direction), false, stands && turf == bottom, glows(ground));
         } else {
            crust.end(this.quads);
         }

         foot = turf;
      }

      ground = soil == null ? ground : soil;
      if (foot > middle) {
         earth.add(this.quads, x, z, foot, middle, this.colors.side(ground, biome, blockX, blockZ, direction), false, stands && middle == bottom, glows(ground));
      } else {
         earth.end(this.quads);
      }

      if (middle > bottom) {
         BlockState deep = this.deep[here];
         rock.add(this.quads, x, z, middle, bottom, this.rockSide(this.tile.deep, this.calmDeeps, deep, x, z, direction), false, stands, glows(deep));
      } else {
         rock.end(this.quads);
      }
   }

   static int skirt(int lower, int step) {
      return Math.max(Math.floorDiv(lower - 32 - 6 * step, 32) * 32, -2048);
   }

   private void wall(int direction, LandMesher.Run bush, LandMesher.Run crust, LandMesher.Run earth, LandMesher.Run rock, int x, int z, int here, int next, boolean edge) {
      int top = this.surface[here];
      if (top == Integer.MIN_VALUE) {
         bush.end(this.quads);
         this.sunk(direction, x, z, here, next, 0, 0, false);
         crust.end(this.quads);
         earth.end(this.quads);
         rock.end(this.quads);
      } else {
         int bottom = this.surface[next] == Integer.MIN_VALUE ? top - 16 : this.surface[next];
         boolean wet = this.isWet(here);
         if (this.low[next] && (bottom < top || !this.low[here])) {
            bottom--;
         }

         boolean stands = this.tile.level == 0 && !edge && this.surface[next] != Integer.MIN_VALUE && !this.low[next];
         if (edge) {
            int beside = this.beside(next, top);
            bottom = beside == Integer.MIN_VALUE
               ? Math.min(bottom, top - 16)
               : skirt(Math.min(top, beside == this.surface[next] ? bottom : beside), this.tile.step);
         }

         if (edge && this.tile.isIceberg(here)) {
            bottom = Math.max(bottom, this.tile.sea - 8);
         }

         if (this.isHollow(here)) {
            bottom = Math.max(bottom, this.hollows.roof[here]);
         }

         int end = bottom;
         // Lava and ice keep their own side.
         if (edge && this.tile.level <= LAST_SEAM && (!wet || this.tile.isSea(here)) && this.tile.isSea(next) && !this.isBush(next) && !this.tile.isIceberg(here)) {
            // The water is drawn 1/9 block lower, so the block beside its surface is dry, unless it is the same water.
            int dry = this.ground[here] > this.ground[next] || !wet && this.ground[here] == this.ground[next] ? 1 : 0;
            bottom = Math.max(bottom, Math.min(this.ground[here], this.ground[next]) - dry);
         }

         int blockX = this.tile.blockX(x);
         int blockZ = this.tile.blockZ(z);
         if (this.isBush(here) && bottom < top) {
            BlockState leaves = this.tile.leaves[here];
            bush.add(
               this.quads,
               x,
               z,
               top,
               Math.max(bottom, this.ground[here]),
               this.calm == null ? this.colors.side(leaves, this.tile.biome[here], blockX, blockZ, direction) : this.crownSide(x, z, direction),
               false,
               stands && bottom >= this.ground[here],
               glows(leaves)
            );
            top = this.ground[here];
         } else if (bottom >= top || wet || !this.isStanding(here, next, top, bottom) || this.turf(here) == null) {
            bush.end(this.quads);
         }

         this.sunk(direction, x, z, here, next, bottom, end, bottom == top && this.low[here]);
         if (bottom >= top) {
            crust.end(this.quads);
            earth.end(this.quads);
            rock.end(this.quads);
         } else {
            BlockState block = this.top[here];
            int step = this.tile.step;
            if (!wet && block != null) {
               if (this.isStanding(here, next, top, bottom)) {
                  this.standing(direction, bush, crust, earth, rock, x, z, here, top, bottom, stands);
                  return;
               }

               boolean gentle = this.isGentle(next, top, bottom);
               BlockState soil = step <= 2 ? under(block) : null;
               int color = gentle
                  ? this.calm != null && !this.banded[here] && !this.isBush(here) ? this.calm[here] : this.colors.top(block, this.tile.biome[here], blockX, blockZ)
                  : this.rockSide(this.tile.top, this.calmTops, block, x, z, direction);
               int middle = gentle ? bottom : Math.max(bottom, top - 4);
               int turf = soil == null ? middle : Math.max(middle, top - 1);
               crust.add(this.quads, x, z, top, turf, color, false, stands && turf == bottom, glows(block));
               if (turf > middle) {
                  earth.add(
                     this.quads, x, z, turf, middle, this.colors.side(soil, this.tile.biome[here], blockX, blockZ, direction), false, stands && middle == bottom, false
                  );
               } else {
                  earth.end(this.quads);
               }

               if (middle > bottom) {
                  BlockState deep = this.deep[here];
                  rock.add(this.quads, x, z, middle, bottom, this.rockSide(this.tile.deep, this.calmDeeps, deep, x, z, direction), false, stands, glows(deep));
               } else {
                  rock.end(this.quads);
               }
            } else {
               int bed = this.isHollow(here) && block != null ? Math.max(bottom, this.tile.ground[here] + 1) : bottom;
               boolean sunken = edge && this.tile.isSea(here) && block != null && this.low[here] && this.low[next] && this.surface[next] == top;
               int color = sunken
                  ? this.colors.below(this.colors.top(block, this.tile.biome[here], blockX, blockZ), this.tile.water[here] - this.tile.ground[here])
                  : this.groundColor(x, z);
               crust.add(this.quads, x, z, top, bed, color, this.low[here], false, glows(this.tile.wet[here]));
               earth.end(this.quads);
               if (bed > bottom) {
                  BlockState deep = this.roofBlock(here);
                  rock.add(this.quads, x, z, bed, bottom, this.colors.side(deep, this.tile.biome[here], blockX, blockZ, direction), false, false, glows(deep));
               } else {
                  rock.end(this.quads);
               }
            }
         }
      }
   }

   /**
    * What of a wall at the edge of the tile lies below the water beside it. Real water can be there, and one looks through it: so it gets darker with the depth,
    * and below the bed it is as dark as that.
    */
   private void sunk(int direction, int x, int z, int here, int next, int top, int bottom, boolean isWaterTop) {
      if (top <= bottom) {
         this.inWater.end(this.quads);
         this.belowBed.end(this.quads);
         return;
      }

      BlockState block = this.isWet(here) ? this.top[here] : this.deep[here];
      block = block == null ? Blocks.STONE.defaultBlockState() : block;
      Holder<Biome> biome = this.tile.biome[here];
      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      int depth = this.tile.water[next] - this.tile.ground[next];
      if (this.isWet(here)) {
         int color = this.colors.below(this.colors.top(block, biome, blockX, blockZ), Math.clamp(this.tile.water[here] - this.tile.ground[here], 1, DEEPEST));
         this.inWater.add(this.quads, x, z, top, bottom, color, isWaterTop, false, false);
         this.belowBed.end(this.quads);
         return;
      }

      int bed = Math.clamp(this.tile.ground[next] + 1, bottom, top);
      int color = this.colors.side(block, biome, blockX, blockZ, direction);
      if (bed < top) {
         this.inWater.add(this.quads, x, z, top, bed, this.colors.below(color, Math.clamp((depth + 1) / 2, 1, DEEPEST)), false, false, false);
      } else {
         this.inWater.end(this.quads);
      }

      if (bottom < bed) {
         this.belowBed.add(this.quads, x, z, bed, bottom, this.colors.below(color, Math.clamp(depth, 1, DEEPEST)), false, false, false);
      } else {
         this.belowBed.end(this.quads);
      }
   }

   public static @Nullable BlockState under(BlockState top) {
      return top.getBlock() instanceof SnowyBlock ? Blocks.DIRT.defaultBlockState() : null;
   }

   /** What a wall shows further down: never the edge of grass again. */
   static @Nullable BlockState earth(@Nullable BlockState deep) {
      BlockState soil = deep == null ? null : under(deep);
      return soil == null ? deep : soil;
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

   private void seam(Seams seams, int direction, int x, int z, int here, int next) {
      int top = this.ground[here];
      BlockState block = this.top[here];
      if (top != Integer.MIN_VALUE && block != null) {
         int blockX = this.tile.blockX(x);
         int blockZ = this.tile.blockZ(z);
         if (this.isWet(here)) {
            int depth = this.tile.water[here] - this.tile.ground[here];
            int color = this.colors.below(this.colors.top(block, this.tile.biome[here], blockX, blockZ), depth);
            seams.begin(x, z, top, this.seamEnd(here, top - depth - 8), color, this.low[here], false);
         } else {
            int from = this.ground[next] == Integer.MIN_VALUE ? top : Math.min(top, this.ground[next]);
            BlockState deep = this.deep[here];
            int color = this.colors.side(deep, this.tile.biome[here], blockX, blockZ, direction);
            boolean isShore = this.tile.isSea(next);
            color = isShore ? this.colors.below(color, Math.clamp(this.tile.water[next] - this.tile.ground[next], 1, DEEPEST)) : color;
            seams.begin(x, z, from, this.seamEnd(here, from - 8), color, false, !isShore && glows(deep));
         }

         if (this.isHollow(here)) {
            belowSeam(seams, this.tile, this.colors, direction, x, z, here, next, this.beside(next, this.below[here]), false);
         }

         seams.done();
      } else {
         seams.end();
      }
   }

   private int islandTop(int i, int number) {
      return number == 0 ? this.tile.ground[i] + 1 : this.islands.top(i, number);
   }

   private int islandColor(int x, int z, BlockState block) {
      Holder<Biome> biome = this.tile.biome[LandTile.index(x, z)];
      return block.getBlock() instanceof LiquidBlock
         ? this.colors.water(block, biome, this.tile.blockX(x), this.tile.blockZ(z), 1, 0)
         : this.colors.top(block, biome, this.tile.blockX(x), this.tile.blockZ(z));
   }

   /** The undersides of all islands, and the tops of those with another one above them. */
   private void islandFlats() {
      long[] lands = new long[1024];
      long[] roofs = new long[1024];
      boolean some = true;

      for (int number = 0; number < Islands.MOST && some; number++) {
         some = false;
         Arrays.fill(lands, Long.MIN_VALUE);
         Arrays.fill(roofs, Long.MIN_VALUE);

         for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
               int i = LandTile.index(x, z);
               if (number < this.islands.count[i]) {
                  some = true;
                  BlockState rock = this.roofBlock(i);
                  int color = this.colors.side(rock, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z), LandQuads.DOWN);
                  roofs[x * 32 + z] = (long)this.islands.bottom(i, number) << 32 | (long)IN_SHADE << 18 | (long)color << 2 | (glows(rock) ? 1 : 0);
                  if (number > 0) {
                     BlockState block = Islands.orStone(this.islands.block(i, number));
                     boolean glows = glows(block);
                     lands[x * 32 + z] = (long)this.islands.top(i, number) << 32 | (long)(glows ? 0 : IN_SHADE) << 18 | (long)this.islandColor(x, z, block) << 2 | (glows ? 1 : 0);
                  }
               }
            }
         }

         this.flat(lands);
         this.flat(roofs, false);
      }
   }

   private static final int LEAVES = -2;
   private static final int WATER = -1;

   private void islandWalls(int direction, int towardsX, int towardsZ) {
      this.runs.clear();

      for (int line = 0; line < 32; line++) {
         boolean edge = line == (towardsX + towardsZ < 0 ? 0 : 31);

         for (int along = 0; along < 32; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int here = LandTile.index(x, z);
            // Beside another piece all of the side is there: that one may be coarser and end higher or lower. Nothing reaches below the island itself.
            int next = edge ? -1 : LandTile.index(x + towardsX, z + towardsZ);
            this.used = 0;
            if (this.surface[here] != NOTHING) {
               int land = this.tile.ground[here] == LandTile.NONE ? this.ground[here] - 1 : this.tile.ground[here] + 1;
               if (this.isBush(here)) {
                  this.islandSide(direction, x, z, here, next, LEAVES, this.surface[here], this.ground[here]);
               }

               if (this.ground[here] > land) {
                  this.islandSide(direction, x, z, here, next, WATER, this.ground[here], land);
               }

               for (int number = 0; number < this.islands.count[here]; number++) {
                  this.islandSide(direction, x, z, here, next, number, this.islandTop(here, number), this.islands.bottom(here, number));
               }
            }

            this.endRuns(this.used);
         }

         this.endRuns(0);
      }
   }

   private void endRuns(int from) {
      for (int i = from; i < this.runs.size(); i++) {
         this.runs.get(i).end(this.quads);
      }
   }

   /** Of one side the parts that no island of the next column hides. */
   private void islandSide(int direction, int x, int z, int here, int next, int kind, int top, int bottom) {
      for (int number = 0; next >= 0 && number < this.islands.count[next]; number++) {
         int from = this.islands.bottom(next, number);
         int to = number > 0 ? this.islands.top(next, number) : this.surface[next] - (this.low[next] ? 1 : 0);
         if (to <= bottom) {
            break;
         }

         if (from < top) {
            if (to < top) {
               this.islandWall(direction, x, z, here, kind, top, to, this.tile.level == 0 && !this.low[next], false);
            }

            top = from;
            if (top <= bottom) {
               return;
            }
         }
      }

      if (bottom < top) {
         this.islandWall(direction, x, z, here, kind, top, bottom, false, next < 0);
      }
   }

   private void islandWall(int direction, int x, int z, int here, int kind, int top, int bottom, boolean stands, boolean edge) {
      Holder<Biome> biome = this.tile.biome[here];
      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      if (kind == LEAVES) {
         BlockState leaves = this.tile.leaves[here];
         int color = this.calm == null ? this.colors.side(leaves, biome, blockX, blockZ, direction) : this.crownSide(x, z, direction);
         this.run(direction, x, z, top, bottom, color, false, stands, glows(leaves));
      } else if (kind == WATER) {
         this.run(direction, x, z, top, bottom, this.groundColor(x, z), this.low[here] && top == this.ground[here], false, glows(this.tile.wet[here]));
      } else {
         BlockState block = Islands.orStone(kind == 0 ? this.top[here] : this.islands.block(here, kind));
         BlockState soil = this.tile.step <= 2 ? under(block) : null;
         int highest = this.islandTop(here, kind);
         if (!edge && this.tile.step >= 4 && top == highest && top - bottom <= this.tile.step) {
            int color = kind == 0 && this.calm != null && !this.banded[here] && !this.isBush(here) ? this.calm[here] : this.islandColor(x, z, block);
            this.run(direction, x, z, top, bottom, color, false, stands, glows(block));
            return;
         }

         Footing footing = this.tile.footing;
         if (kind == 0 && footing != null && this.top[here] != null && footing.reaches(here, highest - 1)) {
            // Something stands on the island: the block itself, the ground below it, then the deep one.
            BlockState ground = footing.block[here];
            BlockState earth = this.turf(here);
            BlockState deep = this.deep[here];
            int foot = footing.y[here] + 1;
            this.islandPart(direction, x, z, top, bottom, highest, foot, this.colors.side(block, biome, blockX, blockZ, direction), stands, glows(block));
            this.islandPart(direction, x, z, top, bottom, foot, foot - (earth == null ? Footing.CRUST : 1), this.colors.side(ground, biome, blockX, blockZ, direction), stands, glows(ground));
            if (earth != null) {
               this.islandPart(direction, x, z, top, bottom, foot - 1, foot - Footing.CRUST, this.colors.side(earth, biome, blockX, blockZ, direction), stands, false);
            }

            this.islandPart(direction, x, z, top, bottom, foot - Footing.CRUST, bottom, this.rockSide(this.tile.deep, this.calmDeeps, deep, x, z, direction), stands, glows(deep));
            return;
         }

         int turf = Math.clamp(highest - (soil == null ? CRUST : 1), bottom, top);
         int middle = Math.clamp(highest - CRUST, bottom, turf);
         if (turf < top) {
            int color = kind == 0
               ? this.rockSide(this.tile.top, this.calmTops, block, x, z, direction)
               : (block.getBlock() instanceof LiquidBlock ? this.islandColor(x, z, block) : this.colors.side(block, biome, blockX, blockZ, direction));
            this.run(direction, x, z, top, turf, color, false, stands && turf == bottom, glows(block));
         }

         if (middle < turf) {
            this.run(direction, x, z, turf, middle, this.colors.side(soil, biome, blockX, blockZ, direction), false, stands && middle == bottom, false);
         }

         if (bottom < middle) {
            BlockState deep = this.roofBlock(here);
            this.run(direction, x, z, middle, bottom, this.rockSide(this.tile.deep, this.calmDeeps, deep, x, z, direction), false, stands, glows(deep));
         }
      }
   }

   /** Of the side from top to bottom what lies between two heights. */
   private void islandPart(int direction, int x, int z, int top, int bottom, int from, int to, int color, boolean stands, boolean glows) {
      int upper = Math.min(top, from);
      int lower = Math.max(bottom, to);
      if (lower < upper) {
         this.run(direction, x, z, upper, lower, color, false, stands && lower == bottom, glows);
      }
   }

   private void run(int direction, int x, int z, int top, int bottom, int color, boolean water, boolean stands, boolean glows) {
      if (this.used == this.runs.size()) {
         this.runs.add(new LandMesher.Run(direction, direction));
      }

      this.runs.get(this.used++).add(this.quads, x, z, top, bottom, color, water, stands, glows);
   }

   /** Below what hangs in the air there is nothing that a seam could belong to. */
   private int seamEnd(int here, int bottom) {
      if (this.islands != null) {
         return this.islands.has(here) ? Math.max(bottom, this.islands.bottom(here, 0)) : bottom;
      }

      return this.isHollow(here) ? Math.max(bottom, this.hollows.roof[here]) : bottom;
   }

   /**
    * The seam of the ground below the air of a column. end: one above the highest block of the land beside it. Beside water it is as dark as the bed there.
    * isClear: one looks into the sea, so its seam begins at the bed (Beds), or it would stand in the water as a wall.
    */
   static void belowSeam(Seams seams, LandTile tile, LandColors colors, int direction, int x, int z, int here, int next, int end, boolean isClear) {
      Hollows hollows = tile.hollows;
      BlockState block = hollows.top[here];
      if (block == null || hollows.ground[here] == LandTile.NONE) {
         return;
      }

      int top = hollows.surface(here) + 1;
      int gap = Gaps.roofBelow(tile.gaps, here, hollows.ground[here]);
      int blockX = tile.blockX(x);
      int blockZ = tile.blockZ(z);
      if (hollows.isWet(here)) {
         int depth = hollows.water[here] - hollows.ground[here];
         int color = colors.below(colors.top(block, tile.biome[here], blockX, blockZ), depth);
         if (isClear && Beds.isSeaBelow(hollows, here)) {
            seams.below(top - depth, Math.max(gap, top - depth - SEAM), depth >= LandBlocks.DARK_FROM ? BlockMesher.DARK_GROUND : color, false, false);
            return;
         }

         seams.below(top, Math.max(gap, top - depth - SEAM), color, hollows.wet[here].getBlock() instanceof LiquidBlock, false);
      } else {
         int from = end <= LandTile.NONE + 1 ? top : Math.min(top, end);
         BlockState deep = earth(block);
         int color = colors.side(deep, tile.biome[here], blockX, blockZ, direction);
         boolean isBelow = hollows.has(next) && hollows.surface(here) < hollows.roof[next];
         boolean isShore = isBelow ? Beds.isSeaBelow(hollows, next) : tile.isSea(next);
         if (isShore) {
            color = colors.below(color, Math.clamp(isBelow ? hollows.water[next] - hollows.ground[next] : tile.water[next] - tile.ground[next], 1, DEEPEST));
         }

         seams.below(from, Math.max(gap, from - SEAM), color, false, !isShore && glows(deep));
      }
   }

   private void crowns() {
      long[] same = new long[1024];
      int[] heights = new int[1156];

      for (int i = 0; i < heights.length; i++) {
         heights[i] = this.isCrown(i) ? this.tile.crown[i] + 1 : Integer.MIN_VALUE;
      }

      boolean some = false;

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = LandTile.index(x, z);
            boolean crown = this.isCrown(i);
            some |= crown;
            same[x * 32 + z] = crown
               ? (long)heights[i] << 32 | (long)this.dark(heights, x, z) << 18 | (long)this.crownColor(x, z) << 2 | (glows(this.tile.leaves[i]) ? 1 : 0)
               : Long.MIN_VALUE;
         }
      }

      if (some) {
         this.flat(same);
         this.crownWalls(0, 0, -1);
         this.crownWalls(4, 0, 1);
         this.crownWalls(1, -1, 0);
         this.crownWalls(3, 1, 0);
      }
   }

   private void crownWalls(int direction, int towardsX, int towardsZ) {
      LandMesher.Run upper = new LandMesher.Run(direction, direction);
      LandMesher.Run lower = new LandMesher.Run(direction, direction);

      for (int line = 0; line < 32; line++) {
         for (int along = 0; along < 32; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int here = LandTile.index(x, z);
            if (!this.isCrown(here)) {
               upper.end(this.quads);
               lower.end(this.quads);
            } else {
               int next = LandTile.index(x + towardsX, z + towardsZ);
               int blockX = this.tile.blockX(x);
               int blockZ = this.tile.blockZ(z);
               BlockState leaves = this.tile.leaves[here];
               BlockState stem = this.tile.trunk[here];
               int color = this.colors.side(leaves, this.tile.biome[here], blockX, blockZ, direction);
               int top = this.tile.crown[here] + 1;
               int bottom = Math.max(this.tile.under[here], this.beside(next, top));
               boolean edge = line == (towardsX + towardsZ < 0 ? 0 : 31);
               boolean beside = !edge && this.isCrown(next) && this.tile.crown[next] + 1 > bottom && this.tile.under[next] < top;
               int above = beside ? Math.max(bottom, this.tile.crown[next] + 1) : bottom;
               int below = beside ? Math.min(top, this.tile.under[next]) : bottom;
               if (above < top) {
                  upper.add(this.quads, x, z, top, above, color, false, false, glows(leaves));
               } else {
                  upper.end(this.quads);
               }

               if (bottom < below) {
                  lower.add(this.quads, x, z, below, bottom, color, false, false, glows(leaves));
               } else {
                  lower.end(this.quads);
               }

               int root = Math.max(Math.max(this.ground[here], this.surface[next]), this.tile.trunkEnd(here));
               if (stem != null && root < this.tile.under[here]) {
                  int under = this.tile.under[here];
                  this.quads
                     .add(
                        direction,
                        LandQuads.trunk(direction, x, z, under, root, this.colors.side(stem, this.tile.biome[here], blockX, blockZ, direction), glows(stem)),
                        root,
                        under
                     );
               }
            }
         }

         upper.end(this.quads);
         lower.end(this.quads);
      }
   }

   private int belowColor(int x, int z) {
      int i = LandTile.index(x, z);
      int blockX = this.tile.blockX(x);
      int blockZ = this.tile.blockZ(z);
      BlockState top = this.hollows.top[i];
      int ground = top == null ? 0 : this.colors.top(top, this.tile.biome[i], blockX, blockZ);
      return this.hollows.isWet(i)
         ? this.colors
            .water(this.hollows.wet[i], this.tile.biome[i], blockX, blockZ, top == null ? 64 : this.hollows.water[i] - this.hollows.ground[i], ground)
         : ground;
   }

   private void hollowFlats() {
      long[] lands = new long[1024];
      long[] roofs = new long[1024];
      Arrays.fill(lands, Long.MIN_VALUE);
      Arrays.fill(roofs, Long.MIN_VALUE);

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = LandTile.index(x, z);
            if (this.isHollow(i)) {
               // Water or ice with air below it has no ground of its own.
               boolean isWet = this.hollows.roof[i] > this.tile.ground[i] && this.isWet(i);
               BlockState rock = isWet ? this.tile.wet[i] : this.roofBlock(i);
               int color = isWet ? this.groundColor(x, z) : this.colors.side(rock, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z), LandQuads.DOWN);
               roofs[x * 32 + z] = (long)this.hollows.roof[i] << 32 | 67108864L | (long)color << 2 | (glows(rock) ? 1 : 0);
               if (this.below[i] != Integer.MIN_VALUE) {
                  boolean low = this.isLowBelow(i);
                  boolean glows = glows(this.hollows.isWet(i) ? this.hollows.wet[i] : this.hollows.top[i]);
                  int depth = this.hollows.water[i] - this.hollows.ground[i];
                  BlockState top = this.hollows.top[i];
                  int bed = !low ? 0 : top == null ? DEEP_BED : bed(this.colors, depth, this.colors.top(top, this.tile.biome[i], this.tile.blockX(x), this.tile.blockZ(z)));
                  int dark = bed | (glows ? 0 : 256);
                  lands[x * 32 + z] = (long)this.below[i] << 32 | (long)dark << 18 | (long)(low ? this.surfaceColor(this.hollows.wet[i], x, z) : this.belowColor(x, z)) << 2 | (low ? 2 : 0) | (glows ? 1 : 0);
               }
            }
         }
      }

      this.flat(lands);
      this.flat(roofs, false);
   }

   private BlockState roofBlock(int i) {
      BlockState deep = this.deep[i] == null ? this.top[i] : this.deep[i];
      if (deep == null) {
         return Blocks.STONE.defaultBlockState();
      }

      BlockState soil = under(deep);
      return soil == null ? deep : soil;
   }

   private void hollowWalls(int direction, int towardsX, int towardsZ) {
      LandMesher.Run beside = new LandMesher.Run(direction, direction);
      LandMesher.Run upper = new LandMesher.Run(direction, direction);
      LandMesher.Run lower = new LandMesher.Run(direction, direction);

      for (int line = 0; line < 32; line++) {
         boolean edge = line == (towardsX + towardsZ < 0 ? 0 : 31);

         for (int along = 0; along < 32; along++) {
            int x = towardsX == 0 ? along : line;
            int z = towardsX == 0 ? line : along;
            int here = LandTile.index(x, z);
            int next = LandTile.index(x + towardsX, z + towardsZ);
            this.besideHollow(direction, beside, x, z, here, next);
            if (this.isHollow(here) && this.below[here] != Integer.MIN_VALUE) {
               int top = this.below[here];
               int around = this.surface[next] == Integer.MIN_VALUE ? top - 16 : this.surface[next];
               if (edge) {
                  int land = this.beside(next, top);
                  this.belowWall(direction, upper, x, z, here, top, land == Integer.MIN_VALUE ? top - 16 : skirt(Math.min(top, land), this.tile.step));
                  lower.end(this.quads);
               } else {
                  if (this.low[next] && (around < top || !this.isLowBelow(here))) {
                     around--;
                  }

                  this.belowWall(direction, upper, x, z, here, top, around);
                  if (this.isHollow(next)) {
                     int land = this.below[next] == Integer.MIN_VALUE ? top - 16 : this.below[next];
                     if (this.below[next] != Integer.MIN_VALUE && this.isLowBelow(next) && (land < top || !this.isLowBelow(here))) {
                        land--;
                     }

                     this.belowWall(direction, lower, x, z, here, Math.min(top, this.hollows.roof[next]), land);
                  } else {
                     lower.end(this.quads);
                  }
               }
            } else {
               upper.end(this.quads);
               lower.end(this.quads);
            }
         }

         beside.end(this.quads);
         upper.end(this.quads);
         lower.end(this.quads);
      }
   }

   private void besideHollow(int direction, LandMesher.Run run, int x, int z, int here, int next) {
      if (this.isHollow(next) && this.ground[here] != Integer.MIN_VALUE) {
         int top = Math.min(this.ground[here], this.hollows.roof[next]);
         int bottom = this.below[next] == Integer.MIN_VALUE ? top - 16 : this.below[next] - (this.isLowBelow(next) ? 1 : 0);
         bottom = this.isHollow(here) ? Math.max(bottom, this.hollows.roof[here]) : bottom;
         if ((!this.low[here] || !this.isLowBelow(next) || this.ground[here] != this.below[next]) && bottom < top) {
            boolean wet = this.isWet(here) && top == this.ground[here];
            BlockState rock = this.roofBlock(here);
            int color = wet ? this.groundColor(x, z) : this.colors.side(rock, this.tile.biome[here], this.tile.blockX(x), this.tile.blockZ(z), direction);
            run.add(this.quads, x, z, top, bottom, color, wet && this.low[here], false, glows(wet ? this.tile.wet[here] : rock));
         } else {
            run.end(this.quads);
         }
      } else {
         run.end(this.quads);
      }
   }

   private void belowWall(int direction, LandMesher.Run run, int x, int z, int here, int top, int bottom) {
      if (bottom >= top) {
         run.end(this.quads);
      } else {
         boolean wet = this.hollows.isWet(here);
         BlockState block = wet ? this.hollows.wet[here] : this.hollows.top[here];
         BlockState soil = wet ? null : under(block);
         boolean flat = wet || this.tile.step >= 4 && top - bottom <= this.tile.step;
         int color = flat
            ? this.belowColor(x, z)
            : this.colors.side(soil == null ? block : soil, this.tile.biome[here], this.tile.blockX(x), this.tile.blockZ(z), direction);
         run.add(this.quads, x, z, top, bottom, color, this.isLowBelow(here), false, glows(block));
      }
   }

   static final class Run {
      private final int direction;
      private final int group;
      private int x;
      private int z;
      private int length;
      private int top;
      private int bottom;
      private int color;
      private boolean water;
      private boolean stands;
      private boolean glows;
      private int shade;

      Run(int direction, int group) {
         this.direction = direction;
         this.group = group;
      }

      void add(LandQuads.Builder quads, int x, int z, int top, int bottom, int color, boolean water, boolean stands, boolean glows) {
         this.add(quads, x, z, top, bottom, color, water, stands, LandLight.OPEN, glows);
      }

      void add(LandQuads.Builder quads, int x, int z, int top, int bottom, int color, boolean water, boolean stands, int shade, boolean glows) {
         if (!this.goesOn(top, bottom, color, water, stands, shade, glows)) {
            this.start(quads, x, z, top, bottom, color, water, stands, shade, glows);
         }
      }

      int top() {
         return this.top;
      }

      boolean goesOn(int top, int bottom, int color, boolean water, boolean stands, int shade, boolean glows) {
         if (this.length != 0
            && this.top == top
            && this.bottom == bottom
            && this.color == color
            && this.water == water
            && this.stands == stands
            && this.shade == shade
            && this.glows == glows) {
            this.length++;
            return true;
         } else {
            return false;
         }
      }

      void start(LandQuads.Builder quads, int x, int z, int top, int bottom, int color, boolean water, boolean stands, int shade, boolean glows) {
         this.end(quads);
         this.x = x;
         this.z = z;
         this.length = 1;
         this.top = top;
         this.bottom = bottom;
         this.color = color;
         this.water = water;
         this.stands = stands;
         this.glows = glows;
         this.shade = shade;
      }

      void end(LandQuads.Builder quads) {
         if (this.length != 0) {
            for (int top = this.top; top > this.bottom; top -= LandQuads.TALLEST) {
               int bottom = Math.max(this.bottom, top - LandQuads.TALLEST);
               quads.add(
                  this.group,
                  LandQuads.wall(
                     this.direction,
                     this.x,
                     this.z,
                     this.length,
                     top,
                     bottom,
                     this.color,
                     this.water && top == this.top,
                     this.stands && bottom == this.bottom,
                     this.shade,
                     this.glows
                  ),
                  bottom,
                  top
               );
            }

            this.length = 0;
         }
      }
   }
}
