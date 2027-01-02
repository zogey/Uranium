package dev.uranium.distant;

import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public final class LandTile {
   public static final int SIZE = 32;
   public static final int WIDE = 34;
   public static final int NONE = -32768;
   public static final int DEEP = 5;
   static final int SAME = 1;
   static final int WET = 2;
   static final int EMPTY = 3;
   static final int BELOW = 16;
   public final int x;
   public final int z;
   public final int level;
   public final int step;
   public final boolean quick;
   final short[] ground = new short[1156];
   final short[] water = new short[1156];
   final @Nullable BlockState[] top = new BlockState[1156];
   final @Nullable BlockState[] deep;
   final int[] below = new int[1156];
   final boolean[] snow;
   final @Nullable BlockState[] wet;
   final @Nullable Holder<Biome>[] biome = new Holder[1156];
   /** Its ground is for lists of fixed trees, which look into it: also what is below the top block. */
   public boolean isForTrees;
   /** Only on ground for fixed trees: the block below the top one, and how many of them there are. A trunk on a slope looks into the side of the next column. */
   static final int LAYERS = 32;
   /** For trees: the 32 blocks below the top one of each column, as places in layerKinds. */
   byte @Nullable [] layers;
   /** Which row of layers a column has, where columns share them. Null: each has its own. */
   short @Nullable [] layerRows;
   BlockState @Nullable [] layerKinds;

   /** 1 is the block right below the top one. */
   @Nullable BlockState layer(int column, int deep) {
      return this.layers == null || deep > LAYERS ? null : this.layerKinds[this.layers[this.layerRow(column) * LAYERS + deep - 1] & 0xFF];
   }

   int layerRow(int column) {
      return this.layerRows == null ? column : this.layerRows[column];
   }
   final short[] crown;
   final short[] under;
   final @Nullable BlockState[] leaves;
   final float[] cover;
   final @Nullable BlockState[] trunk;
   /** Of explored land: the lowest block of a trunk that ends above the ground, or NONE, see Surface. */
   private short @Nullable [] trunkEnd;
   private long @Nullable [] crownAir;
   final boolean[] snowyCrown;
   @Nullable LandBlocks blocks;
   /** Nobody draws this one. Its ground is only for trees, so every second column may take the soil and biome of the one beside it. */
   boolean isRough;
   /** Only the ground of a building, so nothing asks which buildings stand on it. */
   boolean isForBuilding;
   /** The buildings that reach it, with distant.exact_buildings. */
   @Nullable List<Blueprint> buildings;
   /** Other land is still missing or guessed, so nothing that takes long may be started for this piece. */
   public boolean isEarly;
   /** Made without the exact buildings that may stand on it. It is made once more when nothing else is missing. */
   public boolean awaitsBuildings;
   /** Its trees grow as if it were the only piece, which is faster: nothing around it has to be known. Crowns can be cut at its border then. */
   public boolean isAlone;
   /** There is a finished piece in this place already. This one is only made for whole crowns or exact buildings, so it can be dropped at any time. */
   public boolean isRepair;
   /** A finished piece with whole crowns stands in this place, so this one may not come with cut ones. */
   public boolean stands;
   /** Made once more only for whole crowns, while other land is still missing. */
   public boolean isForCrowns;
   /** The graphics card works on it only when nothing else waits: a repair, or the ground for the lists of one. */
   public boolean canWait;
   /** With fixed trees, for the two finest levels: which of its lists are the exact ones. Null: all of them. */
   public @Nullable ExactLists exactLists;
   /** It was dropped, nothing of it may be shown. */
   public boolean isDropped;
   /** It is missing in the picture, or it is the ground for the trees of such a piece: it goes before everything else. Changes with the view, see LandWorkers.isFirst. */
   public boolean isFirst;
   /** The ground for its trees comes from the graphics card. If it went missing, the piece is made once more instead of taking other ground. */
   public boolean isPatient;
   /** What it replaces stays in the picture if the exact ground for a list got lost, and it is asked for once more. No thread works out dozens of them for one piece. */
   public boolean keepsOld;
   /** With Ultra Trees, close to the player: its trees are those of the real chunks, or it has none. It never grows alone and never guesses. */
   public boolean isNear;
   /** With Ultra Trees: only the ground, the water and the buildings. Its trees come later. */
   public boolean withoutTrees;
   /** Plants of the seed were asked for here, whether some grew or not. */
   public boolean isGrown;
   /** Something grew here that a neighbor could show in another way. */
   boolean hasTrees;
   /** The lists of trees for this piece and what is around it, as LandPlants.prepare finds them. */
   Groves.Grove @Nullable [] around;
   LandTile.@Nullable Rock rock;
   /** It gets its small plants in their real shape, see Sprouts. */
   public boolean planted;
   /** It gets its vines, moss and hanging roots, see Hangings. */
   public boolean hung;
   /** Some grew here: it has them, or it was not to get them. */
   public boolean hasHung;
   public boolean isBare;
   /** Its stairs, fences and the like have their real shape, see Shapes. Asked once, because the camera moves meanwhile. */
   final boolean shaped;
   /** The same for the highest blocks of explored land (Shapes.VISITED). */
   final boolean visited;
   /** Its blocks come from what was seen alone, not from the seed: no plants grew on it, see showAlone. */
   boolean alone;
   /** Some of them are there and have the simple one. */
   boolean isPlain;
   /** The ground that the seed made, before remembered land came over it. Only where plants stand on it. */
   @Nullable BlockState @Nullable [] madeTop;
   /** Columns of explored land where bamboo stands that a player saw. */
   @Nullable BitSet canes;
   /** Whether the graphics card worked out its ground. */
   public boolean byCard;
   /** The block that LandSource.mend put where an error had left none. */
   public @Nullable BlockState mended;
   final boolean[] simple;
   final boolean[] seen;
   /** Whether it is made with Calm Colors. Asked once, because the player can switch while a tile is being made. */
   public final boolean calm = CalmColors.isOn();
   /** The same for Blended Colors, see BlendedColors.now. */
   public final int blend;
   /** The biomes that real chunks take their colors from, which the game moves a little. Only with Blended Colors and where they can differ. */
   @Nullable Holder<Biome> @Nullable [] shown;
   /** The same for Distant Shading. */
   public final boolean shaded = Shading.isOn();
   /** How dark the shape of the land makes it, see Shading. */
   long @Nullable [] picture;
   /** Only with Calm Colors. */
   @Nullable Canopy @Nullable [] canopy;
   @Nullable Hollows hollows;
   @Nullable Gaps gaps;
   /** Only in worlds without a floor: where the ground of each column ends, and what lies below that. */
   @Nullable Islands islands;
   /** The seed's world has no floor. */
   boolean isOpen;
   /** Of explored land: the ground below what stands on it. */
   @Nullable Footing footing;
   /** Of explored land: what lies between the footing and the highest block, see Middle. */
   @Nullable Middle middle;
   // Icebergs count as ground up to their top. What is below them is only needed next to real chunks: where the ice ends and where the bed is.
   private short @Nullable [] iceBottom;
   private short @Nullable [] iceBed;
   int sea;
   /** The lights of its buildings, see Lamps. */
   @Nullable Lamps lamps;
   /** Whether they light up what is around them. */
   public final boolean lit = Lamps.isOn();

   int trunkEnd(int i) {
      return this.trunkEnd == null ? NONE : this.trunkEnd[i];
   }

   void endTrunk(int i, int y) {
      if (this.trunkEnd == null) {
         if (y == NONE) {
            return;
         }

         this.trunkEnd = new short[1156];
         Arrays.fill(this.trunkEnd, (short)NONE);
      }

      this.trunkEnd[i] = (short)y;
   }

   /** Whether it is darker somewhere below an overhang, because the sky is some blocks away there. Only its blocks know that. */
   public boolean hasWideRoof() {
      if (this.hollows == null || this.level > 2) {
         return false;
      }

      int far = Math.max(1, 3 >> this.level);

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            if (this.hollows.has(index(x, z)) && this.isBelowRoof(x - far, z) && this.isBelowRoof(x + far, z) && this.isBelowRoof(x, z - far) && this.isBelowRoof(x, z + far)) {
               return true;
            }
         }
      }

      return false;
   }

   private boolean isBelowRoof(int x, int z) {
      return this.hollows.has(index(Math.clamp(x, -1, 32), Math.clamp(z, -1, 32)));
   }

   /** Whether rings of explored crowns have air between them. Only blocks can show that. */
   public boolean hasRings() {
      return this.crownAir != null;
   }

   boolean isAir(int i, int y) {
      int down = this.crown[i] - y;
      return this.crownAir != null && down < 64 && (this.crownAir[i] >>> down & 1L) != 0L;
   }

   /** Explored leaves go on down to this height, but not onto the ground. air: see SeenCrowns.Ends. */
   void closeCrown(int i, int end, long air) {
      if (air != 0L) {
         this.crownAir = this.crownAir == null ? new long[1156] : this.crownAir;
         this.crownAir[i] = air;
      }

      int under = Math.max(end, Math.max(this.ground[i], this.water[i]) + 2);
      if (under < this.under[i]) {
         this.under[i] = (short)under;
         if (this.trunkEnd(i) >= under) {
            // A branch that is inside of the leaves now.
            this.trunk[i] = null;
            this.endTrunk(i, NONE);
         }
      }
   }

   void iceberg(int i, int bottom, int bed) {
      if (this.iceBottom == null) {
         this.iceBottom = new short[1156];
         this.iceBed = new short[1156];
         Arrays.fill(this.iceBottom, (short)-32768);
      }

      this.iceBottom[i] = (short)bottom;
      this.iceBed[i] = (short)bed;
   }

   boolean isIceberg(int i) {
      return this.iceBottom != null && this.iceBottom[i] != -32768 && this.iceBed[i] < this.ground[i];
   }

   int iceBottom(int i) {
      return this.iceBottom[i];
   }

   // The ground below water and ice.
   /** Water with ground below it that the game shows darker the deeper it is. Lava isn't, and neither is ice. */
   boolean isSea(int i) {
      return this.water[i] != NONE
         && this.ground[i] != NONE
         && this.water[i] > this.ground[i]
         && !this.isIceberg(i)
         && this.wet[i] != null
         && this.wet[i].is(Blocks.WATER);
   }

   int bed(int i) {
      return this.isIceberg(i) ? this.iceBed[i] : this.ground[i];
   }

   Footing footing() {
      if (this.footing == null) {
         this.footing = new Footing(1156);
      }

      return this.footing;
   }

   Middle middle() {
      if (this.middle == null) {
         this.middle = new Middle(1156);
      }

      return this.middle;
   }

   /**
    * Whether this column is known block for block down to its footing, as close by Middle draws it. Middle leaves out what is the same as the highest block, so
    * where it has nothing below a fence or a pane, there are only more of them, however high they stand.
    */
   boolean isKnownDown(int i) {
      return this.visited && this.footing != null && this.footing.has(i) && (this.middle != null && this.middle.has(i) || Middle.on && Shapes.isVisited(this.top[i]));
   }

   Gaps gaps() {
      if (this.gaps == null) {
         this.gaps = new Gaps(1156);
      }

      return this.gaps;
   }

   /** Whether a column of its own has more than one stretch of air. Only blocks can show that. */
   public boolean hasGaps() {
      for (int x = 0; this.gaps != null && x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            if (this.gaps.has(index(x, z))) {
               return true;
            }
         }
      }

      return false;
   }

   Hollows hollows() {
      if (this.hollows == null) {
         this.hollows = new Hollows(1156);
      }

      return this.hollows;
   }

   /** For pieces that only show what was seen before, the others learn it from their source. */
   public void setOpen(boolean isOpen) {
      this.isOpen = isOpen;
   }

   Islands islands() {
      if (this.islands == null) {
         this.islands = new Islands(1156);
      }

      return this.islands;
   }

   void closeCaves() {
      Hollows hollows = this.hollows;
      if (hollows != null) {
         int[] open = new int[1156];
         boolean[] done = new boolean[1156];
         int count = 0;

         for (int x = 0; x < 34; x++) {
            for (int z = 0; z < 34; z++) {
               int i = x * 34 + z;
               boolean edge = x == 0 || z == 0 || x == 33 || z == 33;
               if (hollows.has(i) && (edge || this.isOpen(i, i - 34) || this.isOpen(i, i + 34) || this.isOpen(i, i - 1) || this.isOpen(i, i + 1))) {
                  done[i] = true;
                  open[count++] = i;
               }
            }
         }

         while (count > 0) {
            int i = open[--count];

            for (int side = 0; side < 4; side++) {
               int next = i + (side == 0 ? -34 : (side == 1 ? 34 : (side == 2 ? -1 : 1)));
               boolean outside = next < 0 || next >= done.length || side >= 2 && next / 34 != i / 34;
               if (!outside
                  && !done[next]
                  && hollows.has(next)
                  && Math.max(hollows.surface(i), hollows.surface(next)) + 1 < Math.min(hollows.roof[i], hollows.roof[next])) {
                  done[next] = true;
                  open[count++] = next;
               }
            }
         }

         boolean some = false;

         for (int i = 0; i < done.length; i++) {
            some |= done[i];
            if (!done[i]) {
               hollows.clear(i);
            }
         }

         this.hollows = some ? hollows : null;
      }
   }

   private boolean isOpen(int i, int next) {
      return Math.max(this.ground[next], this.water[next]) + 1 < this.hollows.roof[i];
   }

   public void show(KnownLand known) {
      // Bamboo is thin on the finest level only, wider columns stay as they are.
      boolean isFine = Sprouts.ON && this.level == 0 && this.blocks != null;
      short[] madeGround = isFine ? this.ground.clone() : null;
      BlockState[] madeDeep = isFine ? this.deep.clone() : null;
      this.madeTop = this.planted || isFine ? this.top.clone() : null;
      known.show(this);

      for (int x = -1; x <= 32 && this.blocks != null; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = index(x, z);
            if (this.seen[i]) {
               BlockState highest = this.top[i];
               int top = this.ground[i];
               boolean isCane = isFine && Sprouts.isBamboo(highest) && this.findFoot(i, madeGround[i], madeDeep[i]);
               this.know(x, z, i);
               if (isCane && x >= 0 && z >= 0 && x < SIZE && z < SIZE) {
                  if (this.canes == null) {
                     this.canes = new BitSet();
                  }

                  this.canes.set(i);
                  Sprouts.plantSeen(this, x, z, this.ground[i], top, highest);
               }
            }
         }
      }

      known.showAround(this);
   }

   /** Whether a player saw bamboo in one of its own columns, so that show has to make it thin. */
   public boolean hasSeenBamboo() {
      for (int x = 0; Sprouts.ON && this.level == 0 && x < SIZE; x++) {
         for (int z = 0; z < SIZE; z++) {
            int i = index(x, z);
            if (this.seen[i] && Sprouts.isBamboo(this.top[i])) {
               return true;
            }
         }
      }

      return false;
   }

   /**
    * Remembered bamboo is ground as high as the plant. This puts the ground back below it: the footing that was seen, or for a high plant, which has none, the
    * ground from the seed. False if neither can be right, then the column stays as it is.
    */
   private boolean findFoot(int i, int made, @Nullable BlockState madeDeep) {
      boolean hasFooting = this.footing != null && this.footing.has(i);
      int foot = hasFooting ? this.footing.y[i] : made;
      BlockState block = hasFooting ? this.footing.block[i] : this.madeTop[i];
      if (foot == NONE || block == null || foot >= this.ground[i] || this.ground[i] - foot > Sprouts.TALLEST_BAMBOO || this.water[i] != NONE) {
         return false;
      }

      this.ground[i] = (short)foot;
      this.top[i] = block;
      this.deep[i] = madeDeep;
      if (this.footing != null) {
         this.footing.clear(i);
      }

      if (this.middle != null) {
         this.middle.clear(i);
      }

      return true;
   }

   /** One set of blocks for each thread that makes pieces without a seed. With one, those of the seed serve. */
   private static final ThreadLocal<LandBlocks> ALONE = new ThreadLocal<>();

   /**
    * Explored land whose blocks don't come from the seed: servers, flat worlds and worlds the seed can't follow, and pieces that a player has seen whole. Blocks
    * only for its shapes, filled from what was seen and nothing else: below a footing nothing is guessed, each column is what the file says. Asks for every
    * column of the piece and its border to be known, see LandWorkers.
    */
   public void showAlone(@Nullable LandSource source, @Nullable KnownLand known, int minY, int height) {
      LandBlocks blocks = source == null ? ALONE.get() : source.blocks();
      if (source == null && (blocks == null || blocks.minY != minY || blocks.height != height)) {
         blocks = new LandBlocks(minY, height);
         ALONE.set(blocks);
      }

      blocks.reset(this.level);
      this.blocks = blocks;
      this.alone = true;

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = index(x, z);
            if (this.seen[i]) {
               this.know(x, z, i);
            }
         }
      }

      // Light comes from further away than the border that is known. Left empty, those columns would let the sky in below every roof that goes on there.
      for (int x = -blocks.margin; x < 32 + blocks.margin; x++) {
         for (int z = -blocks.margin; z < 32 + blocks.margin; z++) {
            int nearX = Math.clamp(x, -1, 32);
            int nearZ = Math.clamp(z, -1, 32);
            if ((x != nearX || z != nearZ) && this.seen[index(nearX, nearZ)]) {
               blocks.goOn(blocks.index(nearX, nearZ), blocks.index(x, z));
            }
         }
      }

      if (known != null) {
         known.showAround(this);
      }

      // Nothing grew: all of it is land as it was before plants. Otherwise BlockMesher would close the edge with walls in front of every block beside it.
      System.arraycopy(blocks.solid, 0, blocks.before, 0, blocks.wide * blocks.wide * blocks.words());
   }

   /** Puts what a player saw of this column into its blocks, the highest block with its shape where it has one (Shapes.VISITED). */
   void know(int x, int z, int i) {
      int column = this.blocks.index(x, z);
      this.blocks.know(column, this, i);
      boolean shapedTop = false;
      if (Shapes.isVisited(this.top[i])) {
         if (this.visited && this.blocks.hasKindFor(this.top[i])) {
            // Only the highest block: below it the column stays as it was, its footing or, where there is none (a roof), the same block.
            this.blocks.putShaped(column, this.ground[i], this.top[i]);
            shapedTop = true;
            if (this.water[i] <= this.ground[i]) {
               // Full of water, but nobody saw water above it: drawn dry. Water closes a cell like a block, and a trapdoor or a fence would be whole again.
               this.blocks.clear(this.blocks.water, column, this.ground[i]);
            }
         } else if (!this.visited && this.level == 0 && x >= 0 && x < 32 && z >= 0 && z < 32) {
            this.isPlain = true;
         }
      }

      if (this.middle != null && this.isKnownDown(i)) {
         for (int depth = 1; depth <= this.middle.depth(i); depth++) {
            BlockState block = this.middle.at(i, depth);
            if (block != null) {
               this.blocks.putMiddle(column, this.ground[i] - depth, block);
            }
         }
      }

      if (shapedTop && Middle.on && this.footing != null && this.footing.reaches(i, this.ground[i], this.isKnownDown(i))
         && (this.hollows == null || !this.hollows.has(i))) {
         // What Middle doesn't name between the footing and the top is the top itself (SurfaceReader leaves out what is the same), so it has the top's
         // shape, not a whole block of its color: the fences of a lamp post below their highest one, where the block on them is a layer of its own.
         for (int y = this.footing.y[i] + 1; y < this.ground[i]; y++) {
            if (this.middle == null || this.middle.at(i, this.ground[i] - y) == null) {
               this.blocks.putShaped(column, y, this.top[i]);
               if (this.water[i] <= this.ground[i]) {
                  this.blocks.clear(this.blocks.water, column, y);
               }
            }
         }
      }
   }

   /** Whether what was worked out for this column stays, because it is a building that stands there just as the player saw it. */
   boolean isAsSeen(int i, int ground, @Nullable BlockState top, int water, int crown) {
      return this.blocks != null && this.blocks.isAsSeen(this.blocks.index(i / WIDE - 1, i % WIDE - 1), ground, top, water, crown);
   }

   /**
    * Explored land has no blocks of its own, only its surface. Where a lamp stands it needs them, so that the light finds its way around the houses, and where
    * the highest block of an explored column has its shape.
    */
   public boolean needsBlocks() {
      return this.lit && this.level < 2 && this.lamps != null || this.hasGaps() || this.hasVisitedShapes();
   }

   public boolean isShaped() {
      return this.shaped;
   }

   /**
    * Whether one of its own explored columns has a highest block with a shape, or blocks between its footing and its top (Middle). Far away it is marked plain
    * instead, so that it is made again when one comes closer.
    */
   public boolean hasVisitedShapes() {
      if (!Shapes.VISITED || this.level != 0) {
         return false;
      }

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int i = index(x, z);
            if (this.seen[i] && (Shapes.isVisited(this.top[i]) || this.middle != null && this.middle.has(i))) {
               if (this.visited) {
                  return true;
               }

               this.isPlain = true;
            }
         }
      }

      return false;
   }

   public LandTile(int level, int tileX, int tileZ) {
      this(level, tileX, tileZ, false);
   }

   public LandTile(int level, int tileX, int tileZ, boolean quick) {
      this(level, tileX, tileZ, quick, false);
   }

   /** Only the ground that trees grow on, see Floors. Dozens are made for one list, so all share what stays empty. Nobody may write into that. */
   static LandTile floor(int level, int tileX, int tileZ) {
      return new LandTile(level, tileX, tileZ, false, true);
   }

   private static final BlockState[] NO_BLOCKS = new BlockState[1156];
   private static final short[] NO_HEIGHTS = new short[1156];
   private static final short[] NO_CROWNS = new short[1156];
   private static final float[] NO_COVER = new float[1156];
   private static final boolean[] NOWHERE = new boolean[1156];

   static {
      Arrays.fill(NO_CROWNS, (short)-32768);
   }

   private LandTile(int level, int tileX, int tileZ, boolean quick, boolean isFloor) {
      this.deep = isFloor ? NO_BLOCKS : new BlockState[1156];
      this.wet = isFloor ? NO_BLOCKS : new BlockState[1156];
      this.leaves = isFloor ? NO_BLOCKS : new BlockState[1156];
      this.trunk = isFloor ? NO_BLOCKS : new BlockState[1156];
      this.crown = isFloor ? NO_CROWNS : NO_CROWNS.clone();
      this.under = isFloor ? NO_HEIGHTS : new short[1156];
      this.cover = isFloor ? NO_COVER : new float[1156];
      this.snow = isFloor ? NOWHERE : new boolean[1156];
      this.snowyCrown = isFloor ? NOWHERE : new boolean[1156];
      this.simple = isFloor ? NOWHERE : new boolean[1156];
      this.seen = isFloor ? NOWHERE : new boolean[1156];
      this.quick = quick && level <= 2;
      this.level = level;
      this.blend = BlendedColors.now(level);
      this.step = 1 << level;
      this.x = tileX * 32 << level;
      this.z = tileZ * 32 << level;
      this.shaped = Shapes.ON && level == 0 && Shapes.isClose(this.x, this.z, 1.0);
      this.visited = Shapes.VISITED && level == 0 && Shapes.isClose(this.x, this.z, 1.0);
      Arrays.fill(this.ground, (short)-32768);
      Arrays.fill(this.water, (short)-32768);
   }

   public boolean hasTrees() {
      return this.hasTrees;
   }

   public static int index(int x, int z) {
      return (x + 1) * 34 + z + 1;
   }

   public int blockX(int x) {
      return this.x + x * this.step + (this.step >= 8 ? this.step >> 1 : 0);
   }

   public int blockZ(int z) {
      return this.z + z * this.step + (this.step >= 8 ? this.step >> 1 : 0);
   }

   public int ground(int x, int z) {
      return this.ground[index(x, z)];
   }

   public int water(int x, int z) {
      return this.water[index(x, z)];
   }

   public @Nullable BlockState top(int x, int z) {
      return this.top[index(x, z)];
   }

   public @Nullable BlockState deep(int x, int z) {
      return this.deep[index(x, z)];
   }

   public @Nullable BlockState wet(int x, int z) {
      return this.wet[index(x, z)];
   }

   public boolean snow(int x, int z) {
      return this.snow[index(x, z)];
   }

   public int crown(int x, int z) {
      if (this.blocks == null) {
         return this.crown[index(x, z)];
      }

      int column = this.blocks.index(x, z);
      int highest = this.blocks.top(this.blocks.plants, column);
      return highest > this.blocks.top(this.blocks.solid, column) ? highest : -32768;
   }

   public @Nullable BlockState crownBlock(int x, int z) {
      int crown = this.crown(x, z);
      return crown == -32768 ? null : (this.blocks == null ? this.leaves(x, z) : this.blocks.built(this.blocks.index(x, z), crown));
   }

   public int highest(int x, int z) {
      int i = index(x, z);
      int ground = this.blocks == null ? this.ground[i] : this.blocks.top(this.blocks.solid, this.blocks.index(x, z));
      return Math.max(ground, Math.max(this.water[i], this.crown(x, z)));
   }

   public int under(int x, int z) {
      return this.under[index(x, z)];
   }

   public @Nullable BlockState leaves(int x, int z) {
      return this.leaves[index(x, z)];
   }

   public @Nullable Holder<Biome> biome(int x, int z) {
      return this.biome[index(x, z)];
   }

   interface Rock {
      @Nullable BlockState at(int var1, int var2, int var3, int var4, int var5, int var6);
   }
}
