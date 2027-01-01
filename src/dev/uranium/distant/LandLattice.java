package dev.uranium.distant;

import dev.uranium.mixin.UraniumMixinPlugin;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.Beardifier.Rigid;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.generator.SimpleDensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.UnaryFunction.Type;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction.Mode;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.jspecify.annotations.Nullable;

final class LandLattice {
   private static final boolean BUILDING_GROUND = UraniumMixinPlugin.states().isOn("distant.building_ground")
      && UraniumMixinPlugin.states().isOn("generation.beards");
   /** The game works out tunnels at places this far apart, whatever the ground does. */
   private static final int NOODLE_WIDE = 4;
   private static final int NOODLE_TALL = 8;
   private static final int ABOVE_GUESS = 32;
   static final float CLEAR_AIR = -0.62F;
   private static final int SURELY_CLEAR = 32;
   private static final int BELOW = 24;
   private static final int FILLED = 40;
   private static final int SLAB = 32;
   private static final float SOLID = 1.0F;
   private static final float AIR = -1.0F;
   private final LandFormula formula;
   private final LandLattice.Ground ground;
   private final DensitySampler whole;
   private final DensitySampler rock;
   private final DensitySampler quick;
   private final @Nullable Noodles noodles;
   private final DensitySampler[] noises;
   private final int minY;
   private final int height;
   private final int wide;
   private final int tall;
   private final int layers;
   private int side;
   private float[] density = new float[0];
   private float[][] noise = new float[0][];
   private final float[][] corners;
   private SamplerContext context;
   /** The world has no floor: air can be anywhere below the ground, and more ground anywhere above and below that. So every height is asked for. */
   private boolean open;
   private DensityVolume columns;
   private int cell;
   private int cellLayer;
   private boolean[] exact = new boolean[0];
   private int[] high = new int[0];
   private int[] low = new int[0];
   private int[] first = new int[0];
   private int[] queue = new int[0];
   private @Nullable DensityBuffer adjustments;

   LandLattice(RandomState state, NoiseRouter router, int minY, int height) {
      LandLattice.Ground ground = this.ground = LandLattice.Ground.of(router);
      this.minY = minY;
      this.height = height;
      this.wide = ground.wide;
      this.tall = ground.tall;
      this.layers = height / this.tall + 1;
      this.whole = ground.known ? null : state.getSampler(router.finalDensity());
      this.formula = new LandFormula(state, this.wide, this.tall, 0);
      this.rock = this.formula.exact(ground.rock);
      this.quick = this.formula.quick(ground.rock);
      this.noodles = ground.noodles;
      this.noises = this.noodles == null ? new DensitySampler[0] : this.noodles.inputs().stream().map(this.formula::exact).toArray(DensitySampler[]::new);
      this.corners = new float[this.noises.length][8];
   }

   private static DensityFunction inline(DensityFunction function) {
      DensityFunction inside = DfRewriteRule.INLINE_REFERENCE.rewrite(function);
      return inside == function ? function : inline(inside);
   }

   private static @Nullable DensityFunction squeezed(DensityFunction function) {
      return inline(function) instanceof UnaryFunction(Type type, DensityFunction input) && type == Type.SQUEEZE ? input : null;
   }

   /** The smoothing around the ground, if it is of a kind that can be worked out here. How far apart its samples are is up to the world. */
   private static @Nullable UpscaleFunction smoothed(DensityFunction original) {
      DensityFunction inside = squeezed(original);
      return inline(inside == null ? original : inside) instanceof UpscaleFunction upscale
            && isLinear(upscale)
            && upscale.x().cellSize() == upscale.z().cellSize()
            && (upscale.x().cellSize() == 4 || upscale.x().cellSize() == 8)
            && (upscale.y().cellSize() == 4 || upscale.y().cellSize() == 8)
         ? upscale
         : null;
   }

   private static boolean isLinear(UpscaleFunction upscale) {
      return Stream.of(upscale.x(), upscale.y(), upscale.z()).allMatch(axis -> axis.mode() == Mode.INTERPOLATE_LINEAR);
   }

   /** Asked for the noises of tunnels. */
   static boolean isOurs(UpscaleFunction upscale) {
      return isLinear(upscale)
         && upscale.x().cellSize() == NOODLE_WIDE
         && upscale.y().cellSize() == NOODLE_TALL
         && upscale.z().cellSize() == NOODLE_WIDE;
   }

   private int at(int column, int layer) {
      return column * this.layers + layer;
   }

   /**
    * The height between these two that at least half of 64 blocks in this square reach. The game asks its formula only every few blocks and draws lines between, and so does this: the
    * formula itself has other values there.
    */
   int half(int blockX, int blockZ, int step, int lowest, int highest) {
      int parts = Math.clamp(step / this.wide, 1, 8);
      int side = parts + 1;
      DensityVolume columns = new DensityVolume(side, 1, side, blockX, 0, blockZ, step / parts, 1, step / parts);
      SamplerContext context = SamplerContext.builder().enableCaches().build();
      this.formula.prepare(context, columns);
      int first = Math.floorDiv(lowest - this.minY, this.tall);
      int samples = Math.floorDiv(highest - this.minY, this.tall) + 2 - first;
      float[] density = new float[side * side * samples];

      for (int i = 0; i < side * side; i++) {
         this.formula.goTo(i);

         for (int k = 0; k < samples; k++) {
            density[i * samples + k] = this.rock.sampleValue(context, columns.blockX(i / side), this.minY + (first + k) * this.tall, columns.blockZ(i % side));
         }
      }

      int[] tops = new int[64];

      for (int i = 0; i < tops.length; i++) {
         float x = i / 8 * parts / 8.0F;
         float z = i % 8 * parts / 8.0F;
         int corner = ((int)x * side + (int)z) * samples;
         x -= (int)x;
         z -= (int)z;
         int y = highest;

         for (; y > lowest; y--) {
            int up = y - this.minY - first * this.tall;
            int k = up / this.tall;
            float part = (float)(up % this.tall) / this.tall;
            float value = 0.0F;

            for (int c = 0; c < 4; c++) {
               int at = corner + (c / 2 * side + c % 2) * samples + k;
               value += (c / 2 == 0 ? 1.0F - x : x) * (c % 2 == 0 ? 1.0F - z : z) * (density[at] + (density[at + 1] - density[at]) * part);
            }

            if (value > 0.0F) {
               break;
            }
         }

         tops[i] = y;
      }

      Arrays.sort(tops);
      return tops[tops.length / 2];
   }

   void fill(SamplerContext context, DensitySampler guess, LandTile tile, LandBlocks blocks, LandLattice.@Nullable Beard beard) {
      this.open = tile.isOpen;
      if (!this.ground.known) {
         this.fillWhole(guess, tile, blocks, beard);
         return;
      }

      int side = blocks.wide * tile.step / this.wide + 1;
      DensityVolume columns = new DensityVolume(
         side, 1, side, tile.x - blocks.margin * tile.step, 0, tile.z - blocks.margin * tile.step, this.wide, 1, this.wide
      );
      this.resize(side);
      this.context = context;
      this.columns = columns;
      this.formula.prepare(context, columns);

      try (ScopedDensityBuffer buffer = context.acquireBuffer(columns)) {
         guess.sampleVolume(context, buffer, columns);

         for (int column = 0; column < side * side; column++) {
            this.findFirst(context, columns, column, (int)Math.floor(buffer.get(column)), beard);
         }
      }

      this.lookAbove(context, columns, beard);
      // Samples that far apart belong to floating islands. Without a look below their edges would reach down to the bottom of the world.
      this.lookBelow(context, columns, beard, BELOW / this.tall);
      this.sharpen(context, columns);
      this.build(tile, blocks, columns, beard);
   }

   /**
    * For worlds whose ground is put together in a way that is not known here: asks the game for every single block, as it does when it makes a chunk.
    * Slow, but right.
    */
   private void fillWhole(DensitySampler guess, LandTile tile, LandBlocks blocks, LandLattice.@Nullable Beard beard) {
      int wide = blocks.wide;
      int x = tile.x - blocks.margin * tile.step;
      int z = tile.z - blocks.margin * tile.step;
      ContextMap.Builder fields = ContextMap.builder();
      if (beard != null) {
         fields.set(Beardifier.CONTEXT_KEY, beard.shape);
      }

      SamplerContext context = SamplerContext.builder().setUserFields(fields.build()).build();
      DensityVolume columns = new DensityVolume(wide, 1, wide, x, 0, z, tile.step, 1, tile.step);
      float highest = this.minY;

      try (ScopedDensityBuffer buffer = context.acquireBuffer(columns)) {
         guess.sampleVolume(context, buffer, columns);

         for (int column = 0; column < columns.size(); column++) {
            highest = Math.max(highest, buffer.get(column));
         }
      }

      if (beard != null) {
         highest = Math.max(highest, beard.box.maxY());
      }

      int slabs = Math.ceilDiv(this.height, SLAB);
      int first = this.open ? slabs - 1 : Math.clamp((int)Math.floor(highest - this.minY + SLAB) / SLAB, 0, slabs - 1);

      for (int slab = first; slab < slabs && this.fillSlab(context, blocks, tile, x, z, slab); slab++) {
      }

      for (int slab = first - 1; slab >= 0; slab--) {
         this.fillSlab(context, blocks, tile, x, z, slab);
         if (this.open) {
            continue;
         }

         int lowest = Integer.MAX_VALUE;

         for (int column = 0; column < wide * wide; column++) {
            lowest = Math.min(lowest, blocks.top(blocks.solid, column));
         }

         if (lowest >= this.minY + slab * SLAB + BELOW) {
            for (int column = 0; column < wide * wide; column++) {
               blocks.fill(blocks.solid, column, this.minY, this.minY + slab * SLAB - 1, true);
            }

            return;
         }
      }
   }

   private boolean fillSlab(SamplerContext context, LandBlocks blocks, LandTile tile, int x, int z, int slab) {
      int wide = blocks.wide;
      // The world may end inside of the highest one.
      int tall = Math.min(SLAB, this.height - slab * SLAB);
      // All blocks of a wide column would take up to 16 times as long here. The one in its middle is the closest to what isMostlySolid finds.
      int middle = tile.step / 2;
      DensityVolume volume = new DensityVolume(wide, tall, wide, x + middle, this.minY + slab * SLAB, z + middle, tile.step, 1, tile.step);
      boolean some = false;

      try (ScopedDensityBuffer buffer = context.acquireBuffer(volume)) {
         this.whole.sampleVolume(context, buffer, volume);

         for (int column = 0; column < wide * wide; column++) {
            int from = volume.indexUnchecked(column / wide, 0, column % wide);
            long bits = 0L;

            for (int y = 0; y < tall; y++) {
               bits |= buffer.get(from + y) > 0.0F ? 1L << y : 0L;
            }

            blocks.solid[column * blocks.words() + (slab >> 1)] |= bits << (slab & 1) * SLAB;
            some |= bits != 0L;
         }
      }

      return some;
   }

   int top(SamplerContext context, int x, int z, int guess) {
      if (!this.ground.known) {
         return -32768;
      }

      int cornerX = Math.floorDiv(x, this.wide) * this.wide;
      int cornerZ = Math.floorDiv(z, this.wide) * this.wide;
      float alongX = (x - cornerX) / (float)this.wide;
      float alongZ = (z - cornerZ) / (float)this.wide;
      this.resize(2);
      this.context = context;
      this.columns = new DensityVolume(2, 1, 2, cornerX, 0, cornerZ, this.wide, 1, this.wide);
      this.formula.prepare(context, this.columns);
      int layer = Math.clamp(Math.ceilDiv(guess - this.minY + ABOVE_GUESS, this.tall), 1, this.layers - 1);

      for (int clear = this.isDense(layer) ? 0 : 1; clear < SURELY_CLEAR / this.tall && layer < this.layers - 1; clear = this.isDense(layer) ? 0 : clear + 1) {
         layer++;
      }

      this.cell = 0;
      float[] rock = new float[8];

      while (--layer >= 0) {
         this.isDense(layer);

         for (int corner = 0; corner < 8; corner++) {
            rock[corner] = this.density[this.at(0, layer, corner)];
         }

         float below = between(rock, 0, alongX, alongZ);
         float above = between(rock, 4, alongX, alongZ);
         if (!(below <= 0.0F) || !(above <= 0.0F)) {
            this.cellLayer = layer;
            boolean dug = this.noodles != null && this.noodles.isIn(this::corners);

            for (int i = this.tall - 1; i >= 0; i--) {
               float up = i / (float)this.tall;
               if (below + (above - below) * up > 0.0F && (!dug || this.noodles.isSolid(alongX, this.noodleUp(layer, i), alongZ))) {
                  return this.minY + layer * this.tall + i;
               }
            }
         }
      }

      return -32768;
   }

   private boolean isDense(int layer) {
      boolean dense = false;

      for (int column = 0; column < 4; column++) {
         this.formula.goTo(column);
         dense |= this.sample(this.context, this.columns, column, layer, true) > -0.62F;
      }

      return dense;
   }

   /** Samples of the ground can be closer above each other than those of tunnels. */
   private float noodleUp(int layer, int block) {
      return (layer * this.tall % NOODLE_TALL + block) / (float)NOODLE_TALL;
   }

   private void resize(int side) {
      int columns = side * side;
      this.side = side;
      if (this.high.length < columns) {
         this.density = new float[columns * this.layers];
         this.noise = new float[this.noises.length][columns * this.layers];
         this.exact = new boolean[columns * this.layers];
         this.high = new int[columns];
         this.low = new int[columns];
         this.first = new int[columns];
         this.queue = new int[columns * 2];
      }

      Arrays.fill(this.exact, 0, columns * this.layers, false);

      for (float[] noise : this.noise) {
         Arrays.fill(noise, 0, columns * this.layers, Float.NaN);
      }
   }

   private float sample(SamplerContext context, DensityVolume columns, int column, int layer, boolean exactly) {
      int x = columns.blockX(column / this.side);
      int y = this.minY + layer * this.tall;
      int z = columns.blockZ(column % this.side);
      int at = this.at(column, layer);
      boolean exact = exactly || layer * this.tall < FILLED;
      float value = (exact ? this.rock : this.quick).sampleValue(context, x, y, z);
      this.density[at] = value;
      this.exact[at] = exact || value > 0.0F;
      return value;
   }

   private boolean isChanged(DensityVolume columns, int column, LandLattice.@Nullable Beard beard) {
      return beard != null
         && beard.box
            .intersects(
               columns.blockX(column / this.side) - this.wide,
               columns.blockZ(column % this.side) - this.wide,
               columns.blockX(column / this.side) + this.wide,
               columns.blockZ(column % this.side) + this.wide
            );
   }

   private void findFirst(SamplerContext context, DensityVolume columns, int column, int guess, LandLattice.@Nullable Beard beard) {
      this.formula.goTo(column);
      boolean changed = this.isChanged(columns, column, beard);
      int start = Math.ceilDiv(guess - this.minY + ABOVE_GUESS, this.tall);
      if (changed) {
         start = Math.max(start, Math.ceilDiv(beard.box.maxY() - this.minY, this.tall));
      }

      int layer = this.open ? this.layers - 1 : Math.clamp(start, 1, this.layers - 1);
      int from = layer;
      float value = this.sample(context, columns, column, layer, changed);

      while (value > -0.62F && layer < this.layers - 1) {
         value = this.sample(context, columns, column, ++layer, changed);
      }

      this.high[column] = layer;
      Arrays.fill(this.density, this.at(column, layer) + 1, this.at(column + 1, 0), -1.0F);
      layer = from;

      while (layer > 0 && this.density[this.at(column, layer)] <= 0.0F) {
         this.sample(context, columns, column, --layer, changed);
      }

      this.low[column] = layer;
      this.first[column] = layer;
   }

   private void lookAbove(SamplerContext context, DensityVolume columns, LandLattice.@Nullable Beard beard) {
      int side = this.side;
      int waiting = 0;
      int column = 0;

      while (column < side * side) {
         this.queue[waiting++] = column++;
      }

      while (waiting > 0) {
         column = this.queue[--waiting];
         int x = column / side;
         int z = column % side;
         int found = this.first[column];

         for (int nextX = Math.max(0, x - 1); nextX <= Math.min(side - 1, x + 1); nextX++) {
            for (int nextZ = Math.max(0, z - 1); nextZ <= Math.min(side - 1, z + 1); nextZ++) {
               int next = nextX * side + nextZ;
               if (this.high[next] < found) {
                  this.formula.goTo(next);
                  boolean changed = this.isChanged(columns, next, beard);
                  int before = this.first[next];

                  while (this.high[next] < found) {
                     if (this.sample(context, columns, next, ++this.high[next], changed) > 0.0F) {
                        this.first[next] = this.high[next];
                     }
                  }

                  if (this.first[next] > before && waiting < this.queue.length) {
                     this.queue[waiting++] = next;
                  }
               }
            }
         }
      }
   }

   private void lookBelow(SamplerContext context, DensityVolume columns, LandLattice.@Nullable Beard beard, int below) {
      int side = this.side;

      for (int column = 0; column < side * side; column++) {
         int x = column / side;
         int z = column % side;
         int lowest = this.first[column];

         for (int nextX = Math.max(0, x - 1); nextX <= Math.min(side - 1, x + 1) && below > 0; nextX++) {
            for (int nextZ = Math.max(0, z - 1); nextZ <= Math.min(side - 1, z + 1); nextZ++) {
               lowest = Math.min(lowest, this.first[nextX * side + nextZ]);
            }
         }

         boolean changed = this.isChanged(columns, column, beard);
         lowest = this.open ? 0 : Math.max(0, lowest - below);
         if (changed) {
            lowest = Math.min(lowest, Math.max(0, Math.floorDiv(beard.box.minY() - this.minY, this.tall)));
         }

         this.formula.goTo(column);

         while (this.low[column] > lowest) {
            this.sample(context, columns, column, --this.low[column], changed);
         }

         Arrays.fill(this.density, this.at(column, 0), this.at(column, this.low[column]), 1.0F);
         Arrays.fill(this.exact, this.at(column, 0), this.at(column, this.low[column]), true);
      }
   }

   private void sharpen(SamplerContext context, DensityVolume columns) {
      int side = this.side;

      for (int column = 0; column < side * side; column++) {
         int x = column / side;
         int z = column % side;
         boolean here = false;
         int highest = this.high[column];

         for (int nextX = Math.max(0, x - 1); nextX <= Math.min(side - 1, x + 1); nextX++) {
            for (int nextZ = Math.max(0, z - 1); nextZ <= Math.min(side - 1, z + 1); nextZ++) {
               highest = Math.max(highest, this.high[nextX * side + nextZ]);
            }
         }

         for (int layer = this.low[column]; layer <= highest; layer++) {
            if (!this.exact[this.at(column, layer)] && this.isNearGround(x, z, layer)) {
               if (!here) {
                  this.formula.goTo(column);
                  here = true;
               }

               this.sample(context, columns, column, layer, true);
            }
         }
      }
   }

   private boolean isNearGround(int x, int z, int layer) {
      for (int nextX = Math.max(0, x - 1); nextX <= Math.min(this.side - 1, x + 1); nextX++) {
         for (int nextZ = Math.max(0, z - 1); nextZ <= Math.min(this.side - 1, z + 1); nextZ++) {
            int column = nextX * this.side + nextZ;

            for (int next = Math.max(0, layer - 1); next <= Math.min(this.layers - 1, layer + 1); next++) {
               if (this.density[this.at(column, next)] > 0.0F) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   private int at(int cell, int layer, int corner) {
      return this.at(cell + ((corner & 1) == 0 ? 0 : this.side) + (corner >> 1 & 1), layer) + (corner >> 2);
   }

   private float[] corners(int input) {
      float[] result = this.corners[input];
      int apart = NOODLE_TALL / this.tall;
      int layer = this.cellLayer - this.cellLayer % apart;

      for (int corner = 0; corner < 8; corner++) {
         int at = this.at(this.cell, layer, corner & 3) + (corner >> 2) * apart;
         float value = this.noise[input][at];
         if (Float.isNaN(value)) {
            int column = at / this.layers;
            this.formula.goTo(column);
            value = this.noises[input]
               .sampleValue(this.context, this.columns.blockX(column / this.side), this.minY + at % this.layers * this.tall, this.columns.blockZ(column % this.side));
            this.noise[input][at] = value;
         }

         result[corner] = value;
      }

      return result;
   }

   float exactly(SamplerContext context, DensityVolume columns, int column, int layer) {
      this.formula.prepare(context, columns);
      this.formula.goTo(column);
      return this.rock.sampleValue(context, columns.blockX(column / columns.sizeZ()), this.minY + layer * this.tall, columns.blockZ(column % columns.sizeZ()));
   }

   /** One cell of the ground a building stands on. Each thread has its own lattice and can reuse the buffer for the next cell. */
   private DensityBuffer adjustments(Beardifier shape, int x, int y, int z) {
      DensityVolume cell = new DensityVolume(this.wide, this.tall, this.wide, x, y, z);
      if (this.adjustments == null) {
         this.adjustments = DensityBuffer.createUnpooled(cell.size());
      }

      shape.sampleVolume(SamplerContext.EMPTY_UNCACHED, this.adjustments, cell);
      return this.adjustments;
   }

   private void build(LandTile tile, LandBlocks blocks, DensityVolume columns, LandLattice.@Nullable Beard beard) {
      int part = this.wide / tile.step;
      boolean batch = BUILDING_GROUND && tile.isForBuilding && tile.step == 1;
      long all = (1L << this.tall) - 1L;
      float[] rock = new float[8];

      for (int x = 0; x < this.side - 1; x++) {
         for (int z = 0; z < this.side - 1; z++) {
            int a = x * this.side + z;
            int b = a + this.side;
            boolean changed = this.isChanged(columns, a, beard);
            int lowest = Math.min(Math.min(this.low[a], this.low[a + 1]), Math.min(this.low[b], this.low[b + 1]));
            int highest = Math.max(Math.max(this.high[a], this.high[a + 1]), Math.max(this.high[b], this.high[b + 1]));

            for (int layer = 0; layer < Math.min(highest + 1, this.layers - 1); layer++) {
               boolean solid = false;
               boolean air = false;

               for (int corner = 0; corner < 8; corner++) {
                  rock[corner] = this.density[this.at(a, layer, corner)];
                  solid |= rock[corner] > 0.0F;
                  air |= rock[corner] <= 0.0F;
               }

               int y = this.minY + layer * this.tall;
               boolean beside = changed && beard.box.minY() <= y + this.tall && beard.box.maxY() >= y;
               if (solid || beside) {
                  this.cell = a;
                  this.cellLayer = layer;
                  boolean dug = this.noodles != null && layer >= lowest && this.noodles.isIn(this::corners);
                  boolean full = !air && !dug && !beside;
                  DensityBuffer changes = beside && batch ? this.adjustments(beard.shape, columns.blockX(x), y, columns.blockZ(z)) : null;

                  for (int dx = 0; dx < part; dx++) {
                     for (int dz = 0; dz < part; dz++) {
                        int column = (x * part + dx) * blocks.wide + z * part + dz;
                        long bits = all;
                        if (!full) {
                           bits = 0L;

                           for (int i = 0; i < this.tall; i++) {
                              float more = 0.0F;
                              if (beside) {
                                 // DensityVolume keeps each column together, with Y first, then Z, then X.
                                 more = changes != null
                                    ? changes.get((dx * this.wide + dz) * this.tall + i)
                                    : this.ofBuildings(beard, columns.blockX(x) + dx * tile.step, y + i, columns.blockZ(z) + dz * tile.step, tile.step);
                              }

                              bits |= this.isMostlySolid(rock, dx * tile.step, dz * tile.step, tile.step, layer, i, dug, beside, more) ? 1L << i : 0L;
                           }
                        }

                        blocks.solid[column * blocks.words() + (layer * this.tall >> 6)] |= bits << (layer * this.tall & 63);
                     }
                  }
               }
            }
         }
      }
   }

   /** What buildings add in the middle of a cell, which lies between two blocks if it is more than one wide. In its corner the ground beside houses came out a block too low. */
   private float ofBuildings(LandLattice.Beard beard, int x, int y, int z, int side) {
      int low = (side - 1) / 2;
      float value = beard.shape.sampleValue(SamplerContext.EMPTY_UNCACHED, x + low, y, z + low);
      return side == 1 ? value : (value + beard.shape.sampleValue(SamplerContext.EMPTY_UNCACHED, x + side / 2, y, z + side / 2)) / 2.0F;
   }

   /**
    * Whether at least half of the blocks of a cell are ground, side x side of them beside each other. One block alone would miss thin rock, and make other rock too
    * thick. LandPrograms.blocks does the same. more: what buildings add, for all of the cell.
    */
   private boolean isMostlySolid(float[] rock, int fromX, int fromZ, int side, int layer, int block, boolean dug, boolean beside, float more) {
      int all = side * side;
      int missing = Math.max(1, all / 2);
      float up = block / (float)this.tall;

      for (int i = 0; i < all && all - i >= missing; i++) {
         float alongX = (fromX + i / side) / (float)this.wide;
         float alongZ = (fromZ + i % side) / (float)this.wide;
         float below = between(rock, 0, alongX, alongZ);
         float value = below + (between(rock, 4, alongX, alongZ) - below) * up;
         if (beside) {
            value = (this.ground.squeezed ? squeeze(value) : value) + more;
         }

         if (value > 0.0F && (!dug || this.noodles.isSolid(alongX, this.noodleUp(layer, block), alongZ)) && --missing == 0) {
            return true;
         }
      }

      return false;
   }

   static float between(float[] corners, int from, float alongX, float alongZ) {
      float first = corners[from] + (corners[from + 1] - corners[from]) * alongX;
      float second = corners[from + 2] + (corners[from + 3] - corners[from + 2]) * alongX;
      return first + (second - first) * alongZ;
   }

   private static float squeeze(float value) {
      float inside = Math.clamp(value, -1.0F, 1.0F);
      return inside / 2.0F - inside * inside * inside / 24.0F;
   }

   record Beard(List<Rigid> houses, List<JigsawJunction> paths, BoundingBox box, Beardifier shape) {
      static final int NUMBERS = 8;
      private static final int PATH = TerrainAdjustment.values().length;

      static LandLattice.Beard of(List<Rigid> houses, List<JigsawJunction> paths, BoundingBox box) {
         return new LandLattice.Beard(houses, paths, box, new Beardifier(houses, paths, box));
      }

      float[] numbers(int cornerX, int cornerZ) {
         float[] result = new float[(this.houses.size() + this.paths.size()) * 8];
         FloatBuffer out = FloatBuffer.wrap(result);

         for (Rigid house : this.houses) {
            BoundingBox box = house.box();
            out.put(box.minX() - cornerX).put(box.minZ() - cornerZ).put(box.maxX() - cornerX).put(box.maxZ() - cornerZ);
            out.put(box.minY()).put(box.minY() + house.groundLevelDelta()).put(box.maxY()).put(house.terrainAdjustment().ordinal());
         }

         for (JigsawJunction path : this.paths) {
            int x = path.getSourceX() - cornerX;
            int z = path.getSourceZ() - cornerZ;
            out.put(x).put(z).put(x).put(z).put(path.getSourceGroundY()).put(path.getSourceGroundY()).put(path.getSourceGroundY()).put(PATH);
         }

         return result;
      }
   }

   /**
    * The parts of a world's ground. Its samples are wide blocks apart to the sides and tall ones upwards, which every world decides for itself.
    * A ground that is put together in another way is not known, and only the game itself can tell its shape.
    */
   record Ground(DensityFunction rock, @Nullable Noodles noodles, int wide, int tall, boolean squeezed, boolean known) {
      static LandLattice.Ground of(NoiseRouter router) {
         DensityFunction ground = LandLattice.inline(router.finalDensity());
         if (ground instanceof BinaryFunction(net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction.Type type, DensityFunction left, DensityFunction right)
            && type == net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction.Type.ADD) {
            ground = LandLattice.inline(right) == SimpleDensityFunction.BEARDIFIER
               ? LandLattice.inline(left)
               : (LandLattice.inline(left) == SimpleDensityFunction.BEARDIFIER ? LandLattice.inline(right) : ground);
         }

         DensityFunction tunnels = null;
         if (ground instanceof BinaryFunction(net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction.Type type, DensityFunction left, DensityFunction right)
            && type == net.minecraft.world.level.levelgen.densityfunction.op.BinaryFunction.Type.MIN) {
            if (LandLattice.smoothed(left) != null) {
               ground = left;
               tunnels = right;
            } else if (LandLattice.smoothed(right) != null) {
               ground = right;
               tunnels = left;
            }
         }

         UpscaleFunction samples = LandLattice.smoothed(ground);
         Noodles noodles = tunnels == null ? null : Noodles.of(tunnels);
         if (samples == null || tunnels != null && (noodles == null || samples.x().cellSize() != NOODLE_WIDE)) {
            return new LandLattice.Ground(ground, null, 4, 8, false, false);
         }

         return new LandLattice.Ground(
            samples.input(), noodles, samples.x().cellSize(), samples.y().cellSize(), LandLattice.squeezed(ground) != null, true
         );
      }
   }
}
