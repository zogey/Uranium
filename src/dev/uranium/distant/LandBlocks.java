package dev.uranium.distant;

import it.unimi.dsi.fastutil.ints.Int2ShortOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

final class LandBlocks {
   static final int LAST_LEVEL = 2;
   static final int AROUND = 8;
   static final int DOWN = 12;
   static final int UP = 64;
   /** So deep one can look at a building, as deep as an ocean monument stands. */
   private static final int DEEP_VIEW = 48;
   private static final int REACH = 7;
   private static final int BITS = 4;
   // Together 11: air is high from 12 blocks on.
   private static final int[] HIGH = new int[]{1, 2, 4, 4};
   private final int words;
   final int height;
   final int minY;
   final long[] solid;
   final long[] plants;
   final long[] water;
   final long[] before;
   final long[] lit;
   final long[] open;
   // How much light from the sky there is, one bit of the number in each, and where it has got to so far.
   private final long[][] sky = new long[BITS][];
   private final long[] reached;
   private final long[] spread;
   private final long[] high;
   /** How much light from lamps there is, null for none at all. */
   private byte @Nullable [] glow;
   private byte @Nullable [] spareGlow;
   private final short[] kind;
   private final short[] lowest;
   /** Columns of water close to a building below it, the closer the larger, 0 for all others. One can look through them, however deep they are. */
   private final byte[] deepView;
   private boolean hasDeepView;
   /** Blocks that are drawn in their own shape, and those of them that keep the light out. They are not in solid. */
   final long[] shaped;
   private final long[] shut;
   boolean hasShapes;
   /** Columns in which an exact building has at least one block. */
   private final boolean[] building;
   private boolean hasBuilding;
   /** The blocks of buildings that stand too high or too deep for the list above, by cell. */
   private final Int2ShortOpenHashMap far = new Int2ShortOpenHashMap();
   /** For the kind of a hanging block: its lowest bits, below its height. */
   static final int KIND_BITS = 10;
   static final int KIND_MASK = (1 << KIND_BITS) - 1;
   private static final int HIGH_MASK = (1 << 22 - KIND_BITS) - 1;
   private BlockState[] kinds = new BlockState[256];
   private int kindCount;
   final @Nullable BlockState[] trunk;
   final short[] trunkTop;
   final short[] trunkBottom;
   private final short[] hollowFrom;
   private final short[] hollowTo;
   /** Light reaches these as well, see Gaps. */
   private final Gaps.Gap @Nullable [][] gaps;
   /** Light from RoofLight: column, lowest and highest place, light. */
   private final IntArrayList weak = new IntArrayList();
   private int level;
   /** Vines and the like: 5 bits x, 5 bits z, 14 how high above the bottom of the world, 8 which block. */
   int[] hanging = new int[64];
   int hangingCount;
   int wide;
   int margin;

   LandBlocks(int minY, int height) {
      int widest = 48;
      int columns = widest * widest;
      this.minY = minY;
      this.height = height;
      this.words = Math.ceilDiv(height, 64);
      this.solid = new long[columns * this.words];
      this.plants = new long[columns * this.words];
      this.water = new long[columns * this.words];
      this.before = new long[columns * this.words];
      this.lit = new long[columns * this.words];
      this.open = new long[columns * this.words];
      this.reached = new long[columns * this.words];
      this.high = new long[this.words];

      for (int bit = 0; bit < BITS; bit++) {
         this.sky[bit] = new long[columns * this.words];
      }

      this.spread = new long[columns * this.words];
      this.kind = new short[columns * 76];
      this.shaped = new long[Shapes.DRAWN ? columns * this.words : 0];
      this.shut = new long[this.shaped.length];
      this.lowest = new short[columns];
      this.deepView = new byte[columns];
      this.building = new boolean[columns];
      this.trunk = new BlockState[columns];
      this.trunkTop = new short[columns];
      this.trunkBottom = new short[columns];
      this.hollowFrom = new short[columns];
      this.hollowTo = new short[columns];
      this.gaps = new Gaps.Gap[columns][];
   }

   static int margin(int level) {
      return 8 >> level;
   }

   void reset(int level) {
      this.level = level;
      this.margin = margin(level);
      this.wide = 32 + 2 * this.margin;
      int columns = this.wide * this.wide;
      Arrays.fill(this.solid, 0, columns * this.words, 0L);
      Arrays.fill(this.plants, 0, columns * this.words, 0L);
      Arrays.fill(this.water, 0, columns * this.words, 0L);
      Arrays.fill(this.lowest, 0, columns, (short)-32768);
      Arrays.fill(this.trunk, 0, columns, null);
      Arrays.fill(this.hollowFrom, 0, columns, (short)0);
      Arrays.fill(this.hollowTo, 0, columns, (short)-1);
      Arrays.fill(this.gaps, 0, columns, null);
      this.weak.clear();
      this.kindCount = 1;
      this.hangingCount = 0;
      this.far.clear();
      if (this.hasDeepView) {
         Arrays.fill(this.deepView, (byte)0);
         this.hasDeepView = false;
      }

      if (this.hasBuilding) {
         Arrays.fill(this.building, false);
         this.hasBuilding = false;
      }

      if (this.hasShapes) {
         Arrays.fill(this.shaped, 0L);
         Arrays.fill(this.shut, 0L);
         this.hasShapes = false;
      }
   }

   int words() {
      return this.words;
   }

   int index(int x, int z) {
      return (x + this.margin) * this.wide + z + this.margin;
   }

   private int bit(int column, int y) {
      return column * this.words * 64 + y - this.minY;
   }

   private boolean isOutside(int y) {
      return y < this.minY || y >= this.minY + this.height;
   }

   boolean has(long[] bits, int column, int y) {
      if (!this.isOutside(y)) {
         int bit = this.bit(column, y);
         return (bits[bit >> 6] >>> bit & 1L) != 0L;
      } else {
         return y < this.minY && bits == this.solid;
      }
   }

   void set(long[] bits, int column, int y) {
      if (!this.isOutside(y)) {
         int bit = this.bit(column, y);
         bits[bit >> 6] = bits[bit >> 6] | 1L << bit;
      }
   }

   void clear(long[] bits, int column, int y) {
      if (!this.isOutside(y)) {
         int bit = this.bit(column, y);
         bits[bit >> 6] = bits[bit >> 6] & ~(1L << bit);
      }
   }

   void fill(long[] bits, int column, int from, int to, boolean value) {
      int first = Math.max(0, from - this.minY);
      int last = Math.min(this.words * 64 - 1, to - this.minY);

      for (int word = first >> 6; word <= last >> 6 && first <= last; word++) {
         long mask = (word == first >> 6 ? -1L << first : -1L) & (word == last >> 6 ? -1L >>> 63 - (last & 63) : -1L);
         int i = column * this.words + word;
         bits[i] = value ? bits[i] | mask : bits[i] & ~mask;
      }
   }

   int top(long[] bits, int column) {
      for (int word = this.words - 1; word >= 0; word--) {
         long here = bits[column * this.words + word];
         if (here != 0L) {
            return this.minY + word * 64 + 63 - Long.numberOfLeadingZeros(here);
         }
      }

      return -32768;
   }

   int rowUp(long[] bits, int column, int y, int most) {
      int count = 0;

      while (count < most && this.has(bits, column, y + count)) {
         count++;
      }

      return count;
   }

   /** The next block from y down that is in bits, or that isn't. One below lowest if there is none. */
   int below(long[] bits, int column, int y, int lowest, boolean isIn) {
      int at = Math.min(y - this.minY, this.words * 64 - 1);
      int last = Math.max(0, lowest - this.minY);

      while (at >= last) {
         long word = bits[column * this.words + (at >> 6)];
         word = (isIn ? word : ~word) & -1L >>> 63 - (at & 63);
         if (word != 0L) {
            int found = (at & ~63) + 63 - Long.numberOfLeadingZeros(word);
            return found >= last ? this.minY + found : lowest - 1;
         }

         at = (at & ~63) - 1;
      }

      return lowest - 1;
   }

   int rowDown(long[] bits, int column, int y, int most) {
      int count = 0;

      while (count < most && this.has(bits, column, y - count)) {
         count++;
      }

      return count;
   }

   void flood(int column, int highest) {
      int last = highest - this.minY;

      for (int word = 0; word <= last >> 6 && word < this.words; word++) {
         int i = column * this.words + word;
         this.water[i] = ~this.solid[i] & (word == last >> 6 ? -1L >>> 63 - (last & 63) : -1L);
      }
   }

   /** 0 if there is no room for another kind and none like it: then the block is left out. */
   int kindOf(BlockState block) {
      for (int i = 1; i < this.kindCount; i++) {
         if (this.kinds[i] == block) {
            return i;
         }
      }

      if (this.kindCount > Short.MAX_VALUE) {
         return Math.max(0, PlantWorld.alike(this.kinds, 1, this.kindCount, block));
      }

      if (this.kindCount == this.kinds.length) {
         this.kinds = Arrays.copyOf(this.kinds, 2 * this.kindCount);
      }

      this.kinds[this.kindCount] = block;
      return this.kindCount++;
   }

   /** Whether this block has its number here or can still get one. Past Short.MAX_VALUE kinds, kindOf gives one that is alike: another block, another shape. */
   boolean hasKindFor(BlockState block) {
      if (this.kindCount <= Short.MAX_VALUE) {
         return true;
      }

      for (int i = 1; i < this.kindCount; i++) {
         if (this.kinds[i] == block) {
            return true;
         }
      }

      return false;
   }

   /** The height of an entry of hanging. */
   int hangingY(int entry) {
      return this.minY + (entry >>> KIND_BITS & HIGH_MASK);
   }

   BlockState kind(int number) {
      return this.kinds[number];
   }

   void hang(int x, int z, int y, BlockState block) {
      if (!this.isOutside(y)) {
         if (this.hangingCount == this.hanging.length) {
            this.hanging = Arrays.copyOf(this.hanging, 2 * this.hangingCount);
         }

         int kind = this.kindOf(block);
         if (kind > KIND_MASK) {
            kind = Math.max(0, PlantWorld.alike(this.kinds, 1, KIND_MASK + 1, block));
         }

         if (kind != 0) {
            this.hanging[this.hangingCount++] = x << 27 | z << 22 | y - this.minY << KIND_BITS | kind;
         }
      }
   }

   void startColumn(int column, int surface) {
      this.lowest[column] = (short)(surface - 12 + 1);
      Arrays.fill(this.kind, column * 76, (column + 1) * 76, (short)0);
   }

   void put(int column, int y, int kind, boolean plant) {
      int at = y - this.lowest[column];
      if (kind != 0 && this.lowest[column] != -32768 && at >= 0 && at < 76) {
         this.kind[column * 76 + at] = (short)kind;
         if (plant) {
            this.set(this.plants, column, y);
         } else {
            this.set(this.solid, column, y);
            this.clear(this.water, column, y);
         }
      }
   }

   /** Water that came with a building and is part of the water around it, not a block of its own as in a well. */
   void joinSea(int column, int y) {
      if (!this.isOutside(y)) {
         this.clear(this.solid, column, y);
         this.clear(this.plants, column, y);
         this.set(this.water, column, y);
         if (this.isNear(column, y)) {
            this.kind[column * 76 + y - this.lowest[column]] = 0;
         }
      }
   }

   /** Whether put has a place for a block here. */
   boolean isNear(int column, int y) {
      int at = y - this.lowest[column];
      return this.lowest[column] != -32768 && at >= 0 && at < 76;
   }

   /** A whole block again, see Shapes.keepWhole. */
   void unshape(int column, int y) {
      this.clear(this.shaped, column, y);
      this.clear(this.shut, column, y);
      this.set(this.solid, column, y);
   }

   /** A block of a building in its own shape, however high it stands. */
   void putShaped(int column, int y, BlockState block) {
      if (!this.isOutside(y)) {
         int kind = this.kindOf(block);
         if (kind == 0) {
            return;
         }

         if (this.isNear(column, y)) {
            this.kind[column * 76 + y - this.lowest[column]] = (short)kind;
         } else {
            this.far.put(this.cell(column, y), (short)kind);
         }

         this.clear(this.solid, column, y);
         this.clear(this.plants, column, y);
         if (block.getFluidState().isEmpty()) {
            this.clear(this.water, column, y);
         } else {
            this.set(this.water, column, y);
         }

         this.set(this.shaped, column, y);
         if (Shapes.isShut(block)) {
            this.set(this.shut, column, y);
         }

         this.hasShapes = true;
      }
   }

   /** Whether a block with a shape of its own hides this side of what is behind it. */
   boolean isCovered(int column, int y, Direction side) {
      return this.hasShapes && this.has(this.shut, column, y) && this.built(column, y) instanceof BlockState block && Shapes.covers(block, side);
   }

   /** The stairs of a roof keep the light out of the house, but stand in it themselves. */
   private void lightShapes() {
      int[] steps = new int[]{0, 0, this.wide, -this.wide, 1, -1};

      for (int x = 0; x < this.wide; x++) {
         for (int z = 0; z < this.wide; z++) {
            int column = x * this.wide + z;

            for (int word = 0; word < this.words; word++) {
               for (long bits = this.shut[column * this.words + word]; bits != 0L; bits &= bits - 1L) {
                  int y = this.minY + word * 64 + Long.numberOfTrailingZeros(bits);
                  int light = -1;

                  for (int side = 0; side < 6; side++) {
                     boolean isInside = side < 2 || (side == 2 ? x < this.wide - 1 : side == 3 ? x > 0 : side == 4 ? z < this.wide - 1 : z > 0);
                     int next = column + steps[side];
                     int nextY = side == 0 ? y + 1 : (side == 1 ? y - 1 : y);
                     if (isInside && !this.isOutside(nextY) && this.has(this.lit, next, nextY) && !this.has(this.shut, next, nextY)) {
                        light = Math.max(light, Math.max(0, this.light(this.sky, next, nextY) - (side == 0 ? 0 : 1)));
                     }
                  }

                  if (light >= 0) {
                     this.set(this.lit, column, y);

                     for (int bit = 0; bit < BITS; bit++) {
                        if ((light >> bit & 1) != 0) {
                           this.set(this.sky[bit], column, y);
                        } else {
                           this.clear(this.sky[bit], column, y);
                        }
                     }
                  }
               }
            }
         }
      }
   }

   void markBuilding(int column) {
      this.building[column] = true;
      this.hasBuilding = true;
   }

   /**
    * Whether a column of a building looks from above like what was really there when the player saw it. Only the highest places of seen land are known, so filling
    * it up from the ground would turn a house into a box. crown: the highest leaves or logs above that, or -32768.
    */
   boolean isAsSeen(int column, int ground, @Nullable BlockState top, int water, int crown) {
      if (!this.hasBuilding || !this.building[column] || top == null) {
         return false;
      }

      int step = 1 << this.level;
      boolean hasCrown = false;
      int highest = Math.max(this.top(this.solid, column), this.top(this.plants, column));
      if (this.hasShapes) {
         highest = Math.max(highest, this.top(this.shaped, column));
      }

      for (int y = highest; y > ground - step && !this.isOutside(y); y--) {
         BlockState block = this.built(column, y);
         if (block != null && SurfaceReader.isPlant(block)) {
            hasCrown = true;
         } else if (block == null ? this.has(this.solid, column, y) : SurfaceReader.isGround(block)) {
            boolean isWet = water > ground;
            return y < ground + step
               && (step > 1 || block != null && block.is(top.getBlock()) && hasCrown == crown > Math.max(ground, water))
               && isWet == this.has(this.water, column, Math.max(water, y + 1));
         }
      }

      return false;
   }

   boolean isDeepView(int column) {
      return this.hasDeepView && this.deepView[column] != 0;
   }

   /** How deep the water of such a column should look: half clear above the building, and closed like the water around it where the clear part ends. */
   int deepView(int column) {
      return 15 - (this.deepView[column] - 1) * 7 / Math.max(1, AROUND >> this.level);
   }

   /** Something was built under the water of this column. */
   void lookInto(int column) {
      int around = Math.max(1, AROUND >> this.level);
      int x = column / this.wide;
      int z = column % this.wide;
      this.hasDeepView = true;

      for (int nextX = Math.max(0, x - around); nextX <= Math.min(this.wide - 1, x + around); nextX++) {
         for (int nextZ = Math.max(0, z - around); nextZ <= Math.min(this.wide - 1, z + around); nextZ++) {
            int next = nextX * this.wide + nextZ;
            int near = around + 1 - Math.max(Math.abs(nextX - x), Math.abs(nextZ - z));
            this.deepView[next] = (byte)Math.max(this.deepView[next], near);
         }
      }
   }

   int cell(int column, int y) {
      return column * this.words * 64 + y - this.minY;
   }

   int column(int cell) {
      return cell / (this.words * 64);
   }

   int y(int cell) {
      return cell % (this.words * 64) + this.minY;
   }

   void putFar(int column, int y, int kind) {
      if (kind != 0 && !this.isOutside(y)) {
         this.far.put(this.cell(column, y), (short)kind);
         this.set(this.solid, column, y);
         this.clear(this.water, column, y);
      }
   }

   /**
    * A block that was seen between a footing and its top (Middle): air, a shape or a whole block. Ground without a shape of its own is whole, as the
    * highest one is. Where there is no kind left for it, it stays what the column draws.
    */
   void putMiddle(int column, int y, BlockState block) {
      if (this.isOutside(y)) {
         return;
      } else if (block.isAir() || !Shapes.isVisited(block) && !SurfaceReader.isGround(block)) {
         // Grass, a torch or a carpet below the arm of a fence would be a whole block.
         this.dig(column, y);
      } else if (!this.hasKindFor(block)) {
         return;
      } else if (Shapes.isVisited(block)) {
         this.putShaped(column, y, block);
      } else {
         int kind = this.kindOf(block);
         if (kind == 0) {
            return;
         }

         if (this.isNear(column, y)) {
            this.kind[column * 76 + y - this.lowest[column]] = (short)kind;
         } else {
            this.far.put(this.cell(column, y), (short)kind);
         }

         this.set(this.solid, column, y);
         this.clear(this.water, column, y);
      }
   }

   void dig(int column, int y) {
      this.clear(this.solid, column, y);
      this.clear(this.water, column, y);
   }

   @Nullable BlockState built(int column, int y) {
      int at = y - this.lowest[column];
      if (this.lowest[column] != -32768 && at >= 0 && at < 76) {
         int kind = this.kind[column * 76 + at];
         return kind == 0 ? null : this.kinds[kind];
      } else {
         int kind = this.far.isEmpty() || this.isOutside(y) ? 0 : this.far.get(this.cell(column, y));
         return kind == 0 ? null : this.kinds[kind];
      }
   }

   // The same rules as in the game: straight down through air it stays as bright as it is, and every other step takes one away, also through leaves.
   void light() {
      if (this.hasShapes) {
         for (int i = 0; i < this.shut.length; i++) {
            this.solid[i] |= this.shut[i];
         }
      }

      this.lightAir();
      if (this.hasShapes) {
         for (int i = 0; i < this.shut.length; i++) {
            this.solid[i] &= ~this.shut[i];
         }

         this.lightShapes();
      }
   }

   private void lightAir() {
      int words = this.words;
      int columns = this.wide * this.wide;
      int minWord = words;
      int maxWord = -1;

      for (int column = 0; column < columns; column++) {
         int from = column * words;
         boolean open = true;
         boolean clear = true;

         for (int word = words - 1; word >= 0; word--) {
            int i = from + word;
            long roof = this.solid[i] | this.water[i];
            long all = roof | this.plants[i];
            long bright = clear ? above(all) : 0L;
            this.lit[i] = open ? above(roof) & ~this.plants[i] : 0L;
            this.reached[i] = bright;
            open &= roof == 0L;
            clear &= all == 0L;
            if ((~roof & ~bright) != 0L) {
               minWord = Math.min(minWord, word);
               maxWord = Math.max(maxWord, word);
            }
         }
      }

      int all = columns * words;

      for (long[] bits : this.sky) {
         System.arraycopy(this.reached, 0, bits, 0, all);
      }

      if (minWord <= maxWord) {
         int step = 1 << this.level;
         boolean changed = true;

         for (int blocks = step; blocks <= REACH && changed; blocks += step) {
            changed = this.spread(step, minWord, maxWord, 15 - blocks);
         }

         for (int column = 0; column < columns; column++) {
            for (int i = column * words + minWord; i <= column * words + maxWord; i++) {
               long free = ~(this.solid[i] | this.water[i]);
               this.lit[i] |= this.reached[i] & free & ~this.plants[i];
            }

            this.open(column);
         }
      }

      for (int i = 0; i < this.weak.size(); i += 4) {
         this.lightWeakly(this.weak.getInt(i), this.weak.getInt(i + 1), this.weak.getInt(i + 2), this.weak.getInt(i + 3));
      }

      for (int column = 0; column < columns; column++) {
         if (this.hollowFrom[column] <= this.hollowTo[column]) {
            this.fill(this.lit, column, this.hollowFrom[column], this.hollowTo[column], true);
         }

         for (int k = 0; this.gaps[column] != null && k < this.gaps[column].length; k++) {
            Gaps.Gap gap = this.gaps[column][k];
            this.fill(this.lit, column, Math.max(this.minY, gap.surface() + 1), gap.roof() - 1, true);
         }
      }
   }

   /** From the sky further away than REACH, for the air between these heights that has none yet. */
   void weakLight(int column, int from, int to, int light) {
      this.weak.add(column);
      this.weak.add(from);
      this.weak.add(to);
      this.weak.add(light);
   }

   private void lightWeakly(int column, int from, int to, int light) {
      int first = Math.max(0, from - this.minY);
      int last = Math.min(this.words * 64 - 1, to - this.minY);

      for (int word = first >> 6; word <= last >> 6 && first <= last; word++) {
         int i = column * this.words + word;
         long dark = ~(this.solid[i] | this.water[i] | this.reached[i]) & (word == first >> 6 ? -1L << first : -1L) & (word == last >> 6 ? -1L >>> 63 - (last & 63) : -1L);

         for (int bit = 0; bit < BITS; bit++) {
            this.sky[bit][i] |= (light >> bit & 1) == 0 ? 0L : dark;
         }
      }
   }

   /**
    * Air that is drawn however far it is from the light, so that no wall stands in the middle of an arch or hangs below an island: what is open to the
    * void below, and what is high. Only the column itself decides that, or two tiles would not agree at their border.
    */
   private void open(int column) {
      int from = column * this.words;
      boolean dark = false;

      for (int i = from; i < from + this.words; i++) {
         this.high[i - from] = ~(this.solid[i] | this.water[i] | this.plants[i]);
         dark |= (this.high[i - from] & ~this.lit[i]) != 0L;
      }

      if (dark) {
         for (int word = 0; word < this.words; word++) {
            long blocked = ~this.high[word];
            this.lit[from + word] |= blocked == 0L ? -1L : Long.lowestOneBit(blocked) - 1L;
            if (blocked != 0L) {
               break;
            }
         }

         // Where that much air begins, and from there up again.
         for (int step : HIGH) {
            for (int word = 0; word < this.words; word++) {
               this.high[word] &= this.high[word] >>> step | (word + 1 < this.words ? this.high[word + 1] << 64 - step : -1L << 64 - step);
            }
         }

         for (int step : HIGH) {
            for (int word = this.words - 1; word >= 0; word--) {
               this.high[word] |= this.high[word] << step | (word > 0 ? this.high[word - 1] >>> 64 - step : 0L);
            }
         }

         for (int word = 0; word < this.words; word++) {
            this.lit[from + word] |= this.high[word];
         }
      }
   }

   /** The light of lamps, as in the game: every step takes one away, and nothing goes through solid blocks. */
   void glow(@Nullable Lamps lamps) {
      this.glow = null;
      if (lamps == null) {
         return;
      }

      int tall = this.words * 64;
      int all = this.wide * this.wide * tall;
      if (this.spareGlow == null || this.spareGlow.length < all) {
         this.spareGlow = new byte[all];
      } else {
         Arrays.fill(this.spareGlow, 0, all, (byte)0);
      }

      this.glow = this.spareGlow;
      int step = 1 << this.level;
      IntArrayList[] cells = new IntArrayList[16];

      for (int light = 1; light < 16; light++) {
         cells[light] = new IntArrayList();
      }

      for (int i = 0; i < lamps.count(); i++) {
         long lamp = lamps.get(i);
         int y = Lamps.y(lamp);
         if (Lamps.shape(lamp) != Lamps.WINDOW && !this.isOutside(y)) {
            int x = Math.floorDiv(Lamps.x(lamp), step);
            int z = Math.floorDiv(Lamps.z(lamp), step);
            int nearX = Math.clamp(x, -this.margin, 31 + this.margin);
            int nearZ = Math.clamp(z, -this.margin, 31 + this.margin);
            // From further away it comes in at the edge, as weak as it is there. Otherwise it would end in a straight line between two tiles.
            int light = Lamps.light(lamp) - step * (Math.abs(x - nearX) + Math.abs(z - nearZ));
            int column = this.index(nearX, nearZ);
            if (light > 0 && (x == nearX && z == nearZ || !this.has(this.solid, column, y))) {
               this.brighten(cells, column * tall + y - this.minY, light);
            }
         }
      }

      for (int light = 15; light > 0; light--) {
         for (int i = 0; i < cells[light].size(); i++) {
            int cell = cells[light].getInt(i);
            if (this.glow[cell] == light) {
               int column = cell / tall;
               int y = cell % tall;
               int x = column / this.wide;
               int z = column % this.wide;
               this.shine(cells, cell - 1, y > 0, light - 1);
               this.shine(cells, cell + 1, y < tall - 1, light - 1);
               this.shine(cells, cell - this.wide * tall, x > 0, light - step);
               this.shine(cells, cell + this.wide * tall, x < this.wide - 1, light - step);
               this.shine(cells, cell - tall, z > 0, light - step);
               this.shine(cells, cell + tall, z < this.wide - 1, light - step);
            }
         }
      }
   }

   private void shine(IntArrayList[] cells, int cell, boolean isInside, int light) {
      if (isInside && light > 0 && (this.solid[cell >> 6] >>> cell & 1L) == 0L) {
         this.brighten(cells, cell, light);
      }
   }

   private void brighten(IntArrayList[] cells, int cell, int light) {
      if (this.glow[cell] < light) {
         this.glow[cell] = (byte)light;
         cells[light].add(cell);
      }
   }

   private static long above(long roof) {
      return roof == 0L ? -1L : ~(-1L >>> Long.numberOfLeadingZeros(roof));
   }

   /**
    * From this depth on the ground below water gets no light, and all of it looks the same. So deeper water has a flat floor here. As a body with sides it showed as
    * squares through the clear water next to it, and its real ground would be many rectangles that nobody sees.
    */
   static final int DARK_FROM = 15;
   /** Deeper where one can look at a building below. */
   int darkFrom(int column) {
      return this.isDeepView(column) ? DEEP_VIEW : DARK_FROM;
   }

   /** For a column one can look into: whether its surface hides the ground all the same. */
   boolean isDeep(int column, int top) {
      return this.rowDown(this.water, column, top, this.darkFrom(column)) == this.darkFrom(column);
   }

   void clear(LandTile tile) {
      System.arraycopy(this.lit, 0, this.open, 0, this.wide * this.wide * this.words);

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            int top = tile.water[i];
            int column = this.index(x, z);
            if (top != -32768
               && tile.wet[i] != null
               && tile.wet[i].is(Blocks.WATER)
               && (tile.hollows == null || !tile.hollows.has(i))
               && this.has(this.lit, column, top + 1)) {
               int depth = this.rowDown(this.water, column, top, this.darkFrom(column));
               if (depth > 0) {
                  this.fill(this.open, column, top - depth + 1, top, true);
               }

               if (this.isDeepView(column)) {
                  // Also below the deck of a ship, or its sides would be hidden by water that one can't look into.
                  for (int y = top - depth; y > top - DEEP_VIEW; y--) {
                     if (this.has(this.water, column, y) || this.hasShapes && this.has(this.shaped, column, y)) {
                        this.set(this.open, column, y);
                     }
                  }
               }
            }
         }
      }
   }

   boolean isClear(int column, int y) {
      return this.has(this.open, column, y) && !this.has(this.lit, column, y);
   }

   private boolean spread(int step, int minWord, int maxWord, int light) {
      int words = this.words;
      int wide = this.wide;
      int rowStride = wide * words;
      System.arraycopy(this.reached, 0, this.spread, 0, wide * rowStride);
      boolean changed = false;

      for (int x = 0; x < wide; x++) {
         int xBase = x * rowStride;

         for (int z = 0; z < wide; z++) {
            int from = xBase + z * words;

            for (int word = minWord; word <= maxWord; word++) {
               int i = from + word;
               long free = ~(this.solid[i] | this.water[i]);
               long here = this.spread[i];
               if ((free & ~here) != 0L) {
                  long next = here;

                  for (int k = 0; k < step; k++) {
                     next |= (next << 1 | next >>> 1) & free;
                  }

                  if (word > 0) {
                     next |= this.spread[i - 1] >>> 63;
                  }

                  if (word < words - 1) {
                     next |= this.spread[i + 1] << 63;
                  }

                  if (x > 0) {
                     next |= this.spread[i - rowStride];
                  }

                  if (x < wide - 1) {
                     next |= this.spread[i + rowStride];
                  }

                  if (z > 0) {
                     next |= this.spread[i - words];
                  }

                  if (z < wide - 1) {
                     next |= this.spread[i + words];
                  }

                  long added = next & free & ~here;
                  if (added != 0L) {
                     this.reached[i] = here | added;
                     changed = true;

                     for (int bit = 0; bit < BITS; bit++) {
                        if ((light >> bit & 1) != 0) {
                           this.sky[bit][i] |= added;
                        }
                     }
                  }
               }
            }
         }
      }

      return changed;
   }

   int floor() {
      int lowest = this.words * 64;

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int from = this.index(x, z) * this.words;

            for (int word = 0; word < this.words && word * 64 < lowest; word++) {
               if (this.open[from + word] != 0L) {
                  lowest = Math.min(lowest, word * 64 + Long.numberOfTrailingZeros(this.open[from + word]));
                  break;
               }
            }
         }
      }

      return this.minY + lowest - 1;
   }

   boolean isBody(int column, int y) {
      return !this.isOutside(y) && !this.has(this.lit, column, y);
   }

   boolean isUnderSky(int column, int y) {
      return this.isOutside(y) || this.light(this.sky, column, y) == 15;
   }

   /** Air that is too far inside to be drawn. */
   boolean isDark(int column, int y) {
      return !this.isOutside(y) && !this.has(this.lit, column, y) && !this.has(this.solid, column, y) && !this.has(this.water, column, y) && !this.has(this.plants, column, y);
   }

   /** The light in this place as a number of LandLight. */
   int shade(int column, int y) {
      return this.isOutside(y) ? LandLight.OPEN : LandLight.code(this.light(this.sky, column, y), this.glow == null ? 0 : this.glow[column * this.words * 64 + y - this.minY]);
   }

   private int light(long[][] bits, int column, int y) {
      int bit = this.bit(column, y);
      int light = 0;

      for (int i = 0; i < BITS; i++) {
         light |= (int)(bits[i][bit >> 6] >>> bit & 1L) << i;
      }

      return light;
   }

   /** Says that a column nobody knows, needed only for the light, has the same blocks as this one. */
   void goOn(int known, int column) {
      for (long[] bits : new long[][]{this.solid, this.plants, this.water}) {
         System.arraycopy(bits, known * this.words, bits, column * this.words, this.words);
      }
   }

   /** What was seen in a column beyond the border, only what the light needs. */
   void knowAround(int column, Surface seen, int i) {
      this.fill(this.solid, column, this.minY, this.minY + this.words * 64 - 1, false);
      this.fill(this.water, column, this.minY, this.minY + this.words * 64 - 1, false);
      if (seen.ground[i] != -32768) {
         this.fill(this.solid, column, this.minY, seen.ground[i], true);
      }

      if (seen.hollows != null && seen.hollows.has(i)) {
         int ground = Math.max(this.minY, seen.hollows.ground[i] + 1);
         this.fill(this.solid, column, ground, seen.hollows.roof[i] - 1, false);
         if (seen.hollows.isWet(i)) {
            this.fill(this.water, column, ground, seen.hollows.water[i], true);
         }
      }

      this.digGaps(column, seen.gaps, i);
      if (seen.water[i] > seen.ground[i]) {
         this.fill(this.water, column, Math.max(this.minY, seen.ground[i] + 1), seen.water[i], true);
      }
   }

   private void digGaps(int column, @Nullable Gaps gaps, int i) {
      Gaps.Gap[] all = gaps == null ? null : gaps.column(i);

      for (int k = 0; all != null && k < all.length; k++) {
         int from = Math.max(this.minY, all[k].ground() + 1);
         this.fill(this.solid, column, from, all[k].roof() - 1, false);
         if (all[k].water() > all[k].ground()) {
            this.fill(this.water, column, from, all[k].water(), true);
         }
      }
   }

   void know(int column, LandTile tile, int i) {
      this.fill(this.solid, column, this.minY, this.minY + this.words * 64 - 1, false);
      this.fill(this.plants, column, this.minY, this.minY + this.words * 64 - 1, false);
      this.fill(this.water, column, this.minY, this.minY + this.words * 64 - 1, false);
      if (this.hasShapes) {
         this.fill(this.shaped, column, this.minY, this.minY + this.words * 64 - 1, false);
         this.fill(this.shut, column, this.minY, this.minY + this.words * 64 - 1, false);
      }

      this.trunk[column] = null;
      this.lowest[column] = -32768;
      int ground = tile.ground[i];
      if (ground != -32768) {
         this.fill(this.solid, column, this.minY, ground, true);
      }

      Hollows hollows = tile.hollows;
      if (hollows != null && hollows.has(i)) {
         int below = hollows.surface(i);
         int from = below == -32768 ? this.minY : below + 1;
         this.fill(this.solid, column, Math.max(this.minY, hollows.ground[i] + 1), hollows.roof[i] - 1, false);
         this.hollowFrom[column] = (short)from;
         this.hollowTo[column] = (short)(hollows.roof[i] - 1);
         if (hollows.isWet(i)) {
            this.fill(this.water, column, Math.max(this.minY, hollows.ground[i] + 1), hollows.water[i], true);
         }

         if (tile.water[i] > ground) {
            this.fill(this.water, column, ground + 1, tile.water[i], true);
         }
      } else if (tile.water[i] != -32768) {
         this.flood(column, tile.water[i]);
      }

      this.digGaps(column, tile.gaps, i);
      this.gaps[column] = tile.gaps == null ? null : tile.gaps.column(i);
      if (tile.isOpen && (tile.islands == null || !tile.islands.has(i))) {
         tile.islands().guess(i, ground, hollows, i);
      }

      if (tile.islands != null && tile.islands.has(i)) {
         // Nothing hangs below an island, and the air between two of them stays open.
         int above = this.minY + this.words * 64;

         for (int number = 0; number < tile.islands.count[i]; number++) {
            this.fill(this.solid, column, number == 0 ? ground + 1 : tile.islands.top(i, number), above - 1, false);
            above = tile.islands.bottom(i, number);
         }

         this.fill(this.solid, column, this.minY, above - 1, false);
      }

      if (tile.crown[i] != -32768) {
         int surface = Math.max(ground, tile.water[i]);
         this.startColumn(column, surface);
         BlockState leaves = tile.leaves[i] == null ? Blocks.OAK_LEAVES.defaultBlockState() : tile.leaves[i];
         int kind = this.kindOf(leaves);

         for (int y = Math.max(tile.under[i], surface + 1); y <= tile.crown[i]; y++) {
            if (!tile.isAir(i, y)) {
               this.put(column, y, kind, true);
            }
         }

         if (tile.trunk[i] != null && tile.under[i] > surface + 1) {
            int end = Math.max(surface + 1, tile.trunkEnd(i));
            if (end > surface + 1 && tile.step == 1) {
               // A branch: its logs as they are, one can see them from below.
               int log = this.kindOf(tile.trunk[i]);

               for (int y = end; y < tile.under[i]; y++) {
                  this.put(column, y, log, true);
               }
            } else {
               this.trunk[column] = tile.trunk[i];
               this.trunkTop[column] = tile.under[i];
               this.trunkBottom[column] = (short)end;
            }
         }
      }
   }
}
