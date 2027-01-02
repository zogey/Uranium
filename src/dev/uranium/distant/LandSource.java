package dev.uranium.distant;

import dev.uranium.Uranium;
import dev.uranium.generation.trees.FixedTrees;
import dev.uranium.mixin.UraniumMixinPlugin;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.biome.Climate.Sampler;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowyBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.densityfunction.ScopedDensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.generator.NoiseFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;
import net.minecraft.world.level.levelgen.material.MaterialSystem;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.OreVeinRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule.HolderHolder;
import org.jspecify.annotations.Nullable;

public final class LandSource {
   private static final boolean TREE_BIOMES = UraniumMixinPlugin.states().isOn("distant.tree_biomes");
   private static final int QUART = 4;
   private static final int ABOVE_GUESS = 32;
   private static final float CLEAR_AIR = -0.3F;
   private static final int NOODLE_TALL = 8;
   private static final int ALONE = 2;
   private static final int ROUGH = 3;
   private static final int FINEST = 9;
   private static final int FILLED = 5;
   private static final int NO_CAVE = 64;
   public static final int FIRST_PAINTED = 3;
   private static final int THIN = 8;
   private static final int DEEPEST_POOL = 8;
   private static final int DEEPEST_MUD = 8;
   private static final long MOST_NANOS_FOR_BUILDINGS = 5000000000L;
   private final RandomState state;
   private final NoiseGeneratorSettings settings;
   private final MaterialRule rule;
   private final BiomeSource biomes;
   private final DensitySampler guess;
   private final DensitySampler roughGuess;
   private final ThreadLocal<LandSource.Formulas> formulas;
   private final List<DensityFunction> climates;
   private final DensityFunction soil;
   private boolean hasPrograms;
   private @Nullable LandPrograms programs;
   private static final boolean LONE = !"false".equals(System.getProperty("uranium.distant.lone_columns"));
   /** How many lone columns were looked at, for tests. */
   static final java.util.concurrent.atomic.LongAdder LONES = new java.util.concurrent.atomic.LongAdder();
   private final LandCaves caves;
   private final @Nullable LandBuildings buildings;
   private final int minY;
   private final int height;
   private final int sea;
   private final BlockState fluid;
   /**
    * A world without a floor, whose islands are all looked for. Only the game's own End: in one that a mod builds from something else a piece took up to four times
    * as long, so there far land stays as it was, with one surface for each column.
    */
   private final boolean isOpen;
   private final BlockState rock;
   private final AtomicBoolean complained = new AtomicBoolean();
   private final Shading shading = new Shading(this::places);

   public LandSource(RandomState state, NoiseGeneratorSettings settings, BiomeSource biomes) {
      this(state, settings, biomes, null);
   }

   public LandSource(RandomState state, NoiseGeneratorSettings settings, BiomeSource biomes, @Nullable LandBuildings buildings) {
      this.buildings = buildings;
      if (buildings != null) {
         buildings.standOn(this);
      }

      this.state = state;
      this.settings = settings;
      this.rule = withoutVeins(settings.materialRule().value());
      this.biomes = biomes;
      NoiseRouter router = OuterIslands.in(state, settings);
      boolean keepsSamples = router != settings.noiseRouter() || Islands.anywhere && settings.defaultFluid().isAir();
      this.guess = state.getSampler(router.chunkSurfaceLevel());
      this.roughGuess = state.getSampler(notSmoothed(router.chunkSurfaceLevel()));
      this.minY = settings.noiseSettings().minY();
      this.height = settings.noiseSettings().height();
      this.sea = settings.seaLevel();
      this.fluid = settings.defaultFluid();
      this.rock = Blocks.STONE.defaultBlockState();
      Climates game = new Climates(state, settings);
      this.formulas = ThreadLocal.withInitial(() -> new LandSource.Formulas(state, game, settings.noiseRouter(), router, this.rule, this.minY, this.height, buildings == null ? 0 : buildings.top(), keepsSamples));
      this.isOpen = Islands.on && keepsSamples;
      this.climates = this.formulas.get().climate.flats();
      this.soil = new NoiseFunction(
         state.noises.getOrThrow(Noises.SURFACE), 1.0, 0.0, DensityFunctions.zero(), DensityFunctions.zero(), DensityFunctions.zero()
      );
      this.caves = new LandCaves(carvers(state, biomes), state.seed(), state.verticalAnchors(), this.sea);
   }

   public boolean isOpen() {
      return this.isOpen;
   }

   /** Gives back what only land being made needs. Costs nothing when there is nothing to give. */
   public void calm(long now) {
      this.caves.calm(now);
   }

   private static LandCaves.Carvers carvers(RandomState state, BiomeSource biomes) {
      List<List<WorldCarver>> all = biomes.possibleBiomes().stream().map(LandSource::carvers).distinct().toList();
      if (all.size() == 1) {
         return (chunkX, chunkZ) -> all.getFirst();
      }

      ThreadLocal<NoiseBiomeResolver> resolver = ThreadLocal.withInitial(() -> biomes.createResolver(state.createClimateSampler(SamplerContext.EMPTY_UNCACHED)));
      return (chunkX, chunkZ) -> carvers(resolver.get().getNoiseBiome(chunkX * 4, 0, chunkZ * 4));
   }

   private static List<WorldCarver> carvers(Holder<Biome> biome) {
      return StreamSupport.stream(biome.value().getGenerationSettings().getCarvers().spliterator(), false).map(Holder::value).toList();
   }

   private static MaterialRule withoutVeins(MaterialRule rule) {
      return switch (rule) {
         case HolderHolder(Holder<MaterialRule> holder) -> withoutVeins(holder.value());
         case SequenceRule(List<MaterialRule> rules) -> new SequenceRule(
            rules.stream().map(LandSource::withoutVeins).filter(part -> !(part instanceof OreVeinRule)).toList()
         );
         case ConditionRule(MaterialCondition condition, MaterialRule then) -> new ConditionRule(condition, withoutVeins(then));
         default -> rule;
      };
   }

   static DensityFunction notSmoothed(DensityFunction function) {
      return DfRewriteRule.INLINE_REFERENCE.rewrite(function) instanceof UpscaleFunction upscale ? upscale.input() : function;
   }

   private List<DensityFunction> numbers() {
      return Stream.concat(this.climates.stream(), Stream.of(this.soil)).toList();
   }

   public synchronized @Nullable LandPrograms programs() {
      if (!this.hasPrograms) {
         NoiseRouter router = this.settings.noiseRouter();
         this.hasPrograms = true;
         this.programs = LandPrograms.of(this.state, LandLattice.Ground.of(router), router.chunkSurfaceLevel(), this.numbers(), this.minY, this.height);
      }

      return this.programs;
   }

   public void fill(LandTile tile) {
      this.fill(tile, null);
   }

   public void fill(LandTile tile, @Nullable CardLand card) {
      if (this.buildings != null && !tile.isForBuilding) {
         // Before anything else, because each thread has only one place to work out ground.
         tile.buildings = this.buildings.standing(tile);
      }

      tile.byCard = card != null;
      tile.isOpen = this.isOpen;
      SamplerContext context = SamplerContext.builder().enableCaches().build();
      float[] guess = card == null ? this.guess(context, tile) : card.guess(tile);
      if (tile.level <= 2 && tile.quick && card != null) {
         card.copyTops(tile.ground, this.minY);
      } else if (tile.level <= 2) {
         this.findBlocks(context, tile, guess, card);
      } else if (card == null || this.isOpen) {
         // The card only knows the highest block, and below islands there is more to know.
         this.findGroundAlone(context, tile, guess);
      } else {
         card.copyGround(tile.ground);
      }

      if (LONE && tile.level > 2 && !this.isOpen) {
         this.lowerLone(tile);
      }

      this.findSurface(context, tile, guess, card);
   }

   /**
    * One place decides for a coarse column, and where that hits the only rock around, a needle stands there that is wider than the rock. So a column that is twice as high above all
    * beside it as it is wide gets the height that at least half of its blocks reach, as closer ones do. Never below those beside it: a piece beside this one doesn't know of it, and there would be a hole.
    */
   private void lowerLone(LandTile tile) {
      short[] before = null;

      for (int x = 0; x < LandTile.SIZE; x++) {
         for (int z = 0; z < LandTile.SIZE; z++) {
            int i = LandTile.index(x, z);
            short[] ground = before == null ? tile.ground : before;
            int lowest = ground[i] - 2 * tile.step;
            int beside = LandTile.NONE;

            for (int k = 0; k < 9 && beside <= lowest; k++) {
               beside = k == 4 ? beside : Math.max(beside, ground[LandTile.index(x + k / 3 - 1, z + k % 3 - 1)]);
            }

            if (ground[i] != LandTile.NONE && beside != LandTile.NONE && beside <= lowest) {
               before = before == null ? tile.ground.clone() : before;
               tile.ground[i] = (short)this.formulas.get().lattice.half(tile.x + x * tile.step, tile.z + z * tile.step, tile.step, beside, ground[i]);
               LONES.increment();
            }
         }
      }
   }

   /**
    * Only what the card works out itself, to compare it with the processor: the ground before caves and ravines are dug. Below the ground the processor leaves holes
    * out, the card doesn't, so a ravine can be deeper with the card. That is no mistake. Nor are the buildings, which the card isn't told about for a quick piece.
    */
   public void fillBare(LandTile tile, @Nullable CardLand card) {
      SamplerContext context = SamplerContext.builder().enableCaches().build();
      if (tile.level > 2) {
         if (card == null) {
            this.findGroundAlone(context, tile, this.guess(context, tile));
         } else {
            card.copyGround(tile.ground);
         }
      } else if (card != null) {
         card.copyTops(tile.ground, this.minY);
      } else {
         LandSource.Formulas formulas = this.formulas.get();
         LandBlocks blocks = formulas.blocks;
         blocks.reset(tile.level);
         formulas.lattice.fill(context, this.guess, tile, blocks, this.beard(tile));

         for (int x = -1; x <= 32; x++) {
            for (int z = -1; z <= 32; z++) {
               tile.ground[LandTile.index(x, z)] = (short)blocks.top(blocks.solid, blocks.index(x, z));
            }
         }
      }
   }

   private LandLattice.@Nullable Beard beard(LandTile tile) {
      return this.buildings != null && !tile.quick && tile.level <= 2 ? this.buildings.beard(tile, LandBlocks.margin(tile.level) * tile.step) : null;
   }

   /** Whether a piece that has been seen completely has buildings whose sides nobody has kept. */
   public boolean hasBuildings(LandTile tile) {
      return this.buildings != null && this.buildings.isNeeded(tile);
   }

   /** For a thread with nothing else in work, once all land is there: buildings that pieces wait for. It ends after some seconds even if there are more, so that nobody takes the thread for one that hangs. stopped: the world was left, then no further building is begun. */
   public void finishBuildings(BooleanSupplier stopped) {
      if (this.buildings != null) {
         long start = System.nanoTime();

         while (!stopped.getAsBoolean() && this.buildings.drawNext() && System.nanoTime() - start < MOST_NANOS_FOR_BUILDINGS) {
         }
      }
   }

   public float[] houses(LandTile tile) {
      LandLattice.Beard beard = this.beard(tile);
      return beard == null ? new float[0] : beard.numbers(LandPrograms.firstBlock(tile.level, tile.x), LandPrograms.firstBlock(tile.level, tile.z));
   }

   /** The blocks of this thread, for pieces of explored land without its ground (LandTile.showAlone). */
   LandBlocks blocks() {
      return this.formulas.get().blocks;
   }

   private void findBlocks(SamplerContext context, LandTile tile, float[] guess, @Nullable CardLand card) {
      LandSource.Formulas formulas = this.formulas.get();
      LandBlocks blocks = tile.blocks = formulas.blocks;
      blocks.reset(tile.level);
      if (card == null) {
         formulas.lattice.fill(context, this.guess, tile, blocks, this.beard(tile));
      } else {
         card.copySolid(blocks.solid, blocks.words());
      }

      int columns = blocks.wide * blocks.wide;
      System.arraycopy(blocks.solid, 0, blocks.before, 0, columns * blocks.words());
      this.caves.dig(blocks, tile);
      LandPools pools = null;
      long[] pooled = null;
      boolean isLow = false;
      // The land that is drawn needs the same walls, or trees would stand above water.
      boolean hasWalls = tile.isForTrees || FixedTrees.isActive() && tile.level == 0 && !tile.quick;

      for (int column = 0; hasWalls && column < columns && !isLow; column++) {
         isLow = blocks.top(blocks.solid, column) < this.sea + LandTile.LAYERS;
      }

      if (isLow && !this.fluid.isAir()) {
         pools = LandPools.of(this.state, this.settings, context, tile);
         pooled = pools == null ? null : this.walls(tile, blocks, pools);
      }

      for (int column = 0; column < columns && pooled == null && !this.fluid.isAir(); column++) {
         int top = blocks.top(blocks.solid, column);
         if (top < this.sea - 1) {
            boolean carved = blocks.top(blocks.before, column) >= this.sea - 1;
            int x = column / blocks.wide - blocks.margin;
            int z = column % blocks.wide - blocks.margin;
            int water = carved ? -32768 : this.sea - 1;
            if (carved || !LandPools.isSea(guess[LandTile.index(Math.clamp(x, -1, 32), Math.clamp(z, -1, 32))], this.sea)) {
               pools = pools == null ? LandPools.of(this.state, this.settings, context, tile) : pools;
               water = pools == null ? water : pools.top(tile.blockX(x), tile.blockZ(z), top, carved);
            }

            if (water > top) {
               blocks.flood(column, water);
            }
         }
      }

      if (pooled != null) {
         System.arraycopy(pooled, 0, blocks.water, 0, columns * blocks.words());
      }

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            tile.ground[LandTile.index(x, z)] = (short)blocks.top(blocks.solid, blocks.index(x, z));
         }
      }
   }

   /**
    * For trees: which holes near the top are full of water, and where the game leaves a wall of rock between water and air. Gives all water.
    * A wall needs to know how close to rock a place is, which only the few that could be one are asked for.
    */
   private long[] walls(LandTile tile, LandBlocks blocks, LandPools pools) {
      int columns = blocks.wide * blocks.wide;
      long[] water = new long[columns * blocks.words()];
      Long2ObjectOpenHashMap<float[]> cells = new Long2ObjectOpenHashMap<>();
      DensitySampler density = this.formulas.get().whole;
      LandLattice.Beard beard = this.beard(tile);
      ContextMap.Builder fields = ContextMap.builder();
      if (beard != null) {
         fields.set(Beardifier.CONTEXT_KEY, beard.shape());
      }

      SamplerContext context = SamplerContext.builder().setUserFields(fields.build()).build();

      for (int column = 0; column < columns; column++) {
         int x = tile.blockX(column / blocks.wide - blocks.margin);
         int z = tile.blockZ(column % blocks.wide - blocks.margin);
         int last = Math.max(this.sea - 64, this.minY);
         int top = blocks.top(blocks.solid, column);
         last = top >= this.sea ? Math.max(last, top - LandTile.LAYERS - 1) : last;

         // A wall also rises a little above the water it holds.
         for (int y = this.sea + 8; y > last; y--) {
            if (blocks.has(blocks.solid, column, y)) {
               last = Math.max(last, y - LandTile.LAYERS - 1);
               continue;
            }

            BlockState block = pools.dug(x, y, z, 0.0);
            if (block == null && !blocks.has(blocks.before, column, y)) {
               int cellX = x >> 2;
               int cellY = y >> 3;
               int cellZ = z >> 2;
               float[] cell = cells.computeIfAbsent(BlockPos.asLong(cellX, cellY, cellZ), any -> {
                  DensityVolume volume = new DensityVolume(4, 8, 4, cellX << 2, cellY << 3, cellZ << 2, 1, 1, 1);
                  float[] all = new float[128];

                  try (ScopedDensityBuffer buffer = context.acquireBuffer(volume)) {
                     density.sampleVolume(context, buffer, volume);

                     for (int i = 0; i < 128; i++) {
                        all[i] = buffer.get(volume.indexUnchecked(i >> 5, i & 7, i >> 3 & 3));
                     }
                  }

                  return all;
               });
               block = pools.dug(x, y, z, cell[(x & 3) << 5 | (z & 3) << 3 | y & 7]);
               if (block == null) {
                  blocks.set(blocks.before, column, y);
               }
            }

            if (block == null) {
               blocks.set(blocks.solid, column, y);
               last = Math.max(last, y - LandTile.LAYERS - 1);
            } else if (block == this.fluid) {
               blocks.set(water, column, y);
            }
         }
      }

      return water;
   }

   private void findGroundAlone(SamplerContext context, LandTile tile, float[] guess) {
      this.findGroundAlone(context, columns(tile), guess, tile.ground, this.isOpen ? tile.islands() : null);
   }

   private void findGroundAlone(SamplerContext context, DensityVolume columns, float[] guess, short[] heights, @Nullable Islands islands) {
      LandSource.Ground ground = this.formulas.get().rough;
      ground.formula.prepare(context, columns);
      int tall = ground.tall;
      int cells = this.height / tall + 1;
      float[] density = new float[cells];

      for (int i = 0; i < guess.length; i++) {
         ground.formula.goTo(i);
         int x = columns.blockX(i / columns.sizeZ());
         int z = columns.blockZ(i % columns.sizeZ());
         if (islands != null) {
            heights[i] = (short)this.findIslands(context, ground, islands, i, x, z, density);
            continue;
         }

         int cell = Math.clamp(Math.ceilDiv((int)Math.floor(guess[i]) - this.minY + 32, tall), 1, cells - 1);
         int lowest = cell;
         float above = density[cell] = ground.quick.sampleValue(context, x, this.minY + cell * tall, z);

         while (above > ground.clear && cell < cells - 1) {
            above = density[++cell] = ground.quick.sampleValue(context, x, this.minY + cell * tall, z);
         }

         heights[i] = -32768;

         while (cell > 0) {
            int y = this.minY + --cell * tall;
            float below = cell >= lowest ? density[cell] : (cell * tall < 40 ? ground.density : ground.quick).sampleValue(context, x, y, z);
            if (below > 0.0F || above > 0.0F) {
               // The quick formula stops as soon as it is sure of air. A line between two samples needs both in full.
               if (above <= 0.0F) {
                  above = ground.density.sampleValue(context, x, y + tall, z);
               } else if (below <= 0.0F) {
                  below = ground.density.sampleValue(context, x, y, z);
               }

               int top = ground.top(context, x, this.minY, z, cell, below, above);
               if (top >= 0) {
                  heights[i] = (short)(y + top);
                  break;
               }
            }

            above = below;
         }
      }
   }

   /**
    * All ground of a column in a world without a floor: where each island ends, and where the next one begins. The surface that the world guesses doesn't help,
    * there can be more far above it. Every sample is asked for: also between two in clear air there can be an island.
    */
   private int findIslands(SamplerContext context, LandSource.Ground ground, Islands islands, int i, int x, int z, float[] samples) {
      int tall = ground.tall;
      int cell = samples.length - 1;
      int top = -1;
      Arrays.fill(samples, Float.NaN);
      float above = this.sample(context, ground, samples, cell, x, z);
      boolean exact = false;

      while (cell > 0) {
         float below = this.sample(context, ground, samples, --cell, x, z);
         int y = this.minY + cell * tall;
         long blocks = 0L;
         boolean known = below > 0.0F || above > 0.0F;
         if (known) {
            // The quick formula stops as soon as it is sure of air. A line between two samples needs both in full.
            if (above <= 0.0F && !exact) {
               above = ground.density.sampleValue(context, x, y + tall, z);
            } else if (below <= 0.0F) {
               below = ground.density.sampleValue(context, x, y, z);
            }

            blocks = ground.blocks(context, x, this.minY, z, cell, below, above);
         }

         for (int up = tall - 1; up >= 0 && (known || top >= 0); up--) {
            boolean solid = (blocks >>> up & 1L) != 0L;
            if (solid && top < 0) {
               top = cell * tall + up + 1;
            } else if (!solid && top >= 0) {
               islands.add(i, this.minY + top, y + up + 1, null);
               top = -1;
            }
         }

         above = below;
         exact = known;
      }

      if (top >= 0) {
         islands.add(i, this.minY + top, this.minY, null);
      }

      return islands.has(i) ? islands.top(i, 0) - 1 : LandTile.NONE;
   }

   private float sample(SamplerContext context, LandSource.Ground ground, float[] samples, int cell, int x, int z) {
      if (Float.isNaN(samples[cell])) {
         samples[cell] = (cell * ground.tall < 40 ? ground.density : ground.quick).sampleValue(context, x, this.minY + cell * ground.tall, z);
      }

      return samples[cell];
   }

   /** The heights of 8 x 8 places in a square of the world, for Shading. The same whoever asks, so that neighbors agree. */
   short[] places(int blockX, int blockZ, int apart) {
      SamplerContext context = SamplerContext.builder().enableCaches().build();
      DensityVolume columns = new DensityVolume(8, 1, 8, blockX, 0, blockZ, apart, 1, apart);
      float[] guess = new float[columns.size()];

      try (ScopedDensityBuffer buffer = context.acquireBuffer(columns)) {
         this.roughGuess.sampleVolume(context, buffer, columns);

         for (int i = 0; i < guess.length; i++) {
            guess[i] = buffer.get(i);
         }
      }

      short[] heights = new short[columns.size()];
      this.findGroundAlone(context, columns, guess, heights, null);

      for (int i = 0; i < heights.length && !this.fluid.isAir(); i++) {
         heights[i] = (short)Math.max(heights[i], this.sea - 1);
      }

      return heights;
   }

   /** Before it becomes rectangles. Nothing happens without Distant Shading. */
   public void shade(LandTile tile) {
      if (tile.shaded && tile.level <= Shading.LAST) {
         tile.picture = this.shading.picture(tile);
      }
   }

   private float[] guess(SamplerContext context, LandTile tile) {
      DensityVolume columns = columns(tile);
      float[] guess = new float[columns.size()];

      try (ScopedDensityBuffer buffer = context.acquireBuffer(columns)) {
         (tile.level < 3 ? this.guess : this.roughGuess).sampleVolume(context, buffer, columns);

         for (int i = 0; i < guess.length; i++) {
            guess[i] = buffer.get(i);
         }
      }

      return guess;
   }

   private static DensityVolume columns(LandTile tile) {
      return new DensityVolume(34, 1, 34, tile.blockX(-1), 0, tile.blockZ(-1), tile.step, 1, tile.step);
   }

   private byte[] depths(LandTile tile, @Nullable CardLand card) {
      MaterialSystem game = this.state.materialSystem();
      byte[] depths = new byte[1156];
      float[] noise = card != null && tile.blocks == null ? card.flat(tile, 1 + this.climates.size()) : null;

      for (int i = 0; i < depths.length; i++) {
         int x = tile.blockX(i / 34 - 1);
         int z = tile.blockZ(i % 34 - 1);
         if (noise == null) {
            depths[i] = (byte)game.getSurfaceDepth(x, z);
         } else {
            double depth = noise[i] * 2.75 + 3.0;
            depths[i] = (byte)((int)depth == (int)(depth + 0.25) ? depth : depth + game.noiseRandom.at(x, 0, z).nextDouble() * 0.25);
         }
      }

      return depths;
   }

   private void findSurface(SamplerContext context, LandTile tile, float[] guess, @Nullable CardLand card) {
      LandSource.Nearby nearby = new LandSource.Nearby(context, tile, card);
      SurfaceBook book = this.formulas.get().book;
      byte[] depths = this.depths(tile, card);
      Pillars pillars = new Pillars(this.state.materialSystem().surfaceExtensions(), this.minY, this.settings.noiseSettings().height(), this.sea, this.fluid);
      short[] raised = (short[])tile.ground.clone();
      LandBlocks blocks = tile.blocks;
      LandPools.Squares pools = null;
      if (blocks != null) {
         tile.rock = (x, z, yx, abovex, below, waterx) -> {
            int ix = LandTile.index(x, z);
            int blockXx = tile.blockX(x);
            int blockZx = tile.blockZ(z);
            book.column(blockXx, blockZx, slope(tile, x, z, 1, 0), slope(tile, x, z, 0, 1), depths[ix], guess[ix]);
            BlockState block = book.block(nearby.at(blockXx, yx, blockZx), yx, abovex, below, waterx);
            return block == null || block.isAir() ? this.rock : block;
         };
      }

      MutableBlockPos pos = new MutableBlockPos();
      if (tile.isForTrees) {
         tile.layers = new byte[1156 * LandTile.LAYERS];
         tile.layerKinds = new BlockState[]{this.rock};
      }

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            int ground = tile.ground[i];
            int blockX = tile.blockX(x);
            int blockZ = tile.blockZ(z);
            int column = blocks == null ? 0 : blocks.index(x, z);
            int water = blocks != null ? blocks.top(blocks.water, column) : (this.fluid.isAir() ? -32768 : this.sea - 1);
            // Low ground isn't always wet: near land the world's own water rules decide, as they do in findBlocks.
            if (blocks == null && tile.level <= LandPools.LAST && water > ground && ground != -32768 && !LandPools.isSea(guess[i], this.sea)) {
               pools = pools == null ? new LandPools.Squares(this.state, this.settings, context) : pools;
               water = pools.top(blockX, blockZ, ground);
            }

            boolean wet = water > ground;
            int highest = wet ? water : ground;
            if (tile.isRough) {
               int like = LandTile.index(x < 0 ? x : x & -2, z < 0 ? z : z & -2);
               if (like != i
                  && ground != -32768
                  && wet == tile.water[like] > tile.ground[like]
                  && Math.abs(tile.ground[like] - ground) <= 2
                  && raised[like] == tile.ground[like]
                  && !tile.isIceberg(like)) {
                  tile.biome[i] = tile.biome[like];
                  tile.top[i] = tile.top[like];
                  tile.water[i] = wet ? (short)highest : -32768;
                  continue;
               }
            }

            Holder<Biome> biome = nearby.at(blockX, Math.max(highest, this.minY), blockZ);
            tile.biome[i] = nearby.unmoved(blockX, Math.max(highest, this.minY), blockZ);
            if (nearby.moved != null) {
               tile.shown = tile.shown == null ? new Holder[1156] : tile.shown;
               tile.shown[i] = biome;
            }

            if (wet) {
               tile.water[i] = (short)highest;
               tile.wet[i] = Snow.falls(biome.value(), pos.set(blockX, highest, blockZ), this.sea) ? Blocks.ICE.defaultBlockState() : this.fluid;
            }

            if (pillars.iceberg(biome, blockX, blockZ, Math.max(highest, this.minY))) {
               raised[i] = (short)pillars.iceTop();
               tile.sea = this.sea - 1;
               tile.iceberg(i, Math.max(pillars.iceBottom(), ground + 1), ground);
               tile.top[i] = pillars.ice(0);
               tile.deep[i] = pillars.ice(5);
               tile.simple[i] = true;
            } else if (ground != -32768) {
               ground = pillars.badlands(biome, blockX, blockZ, ground, wet);
               raised[i] = (short)ground;
               wet &= ground < highest;
               boolean isExact = tile.isForTrees && blocks != null;
               int slopeX = isExact ? slopeInChunk(tile, blocks, x, z, 1, 0) : slope(tile, x, z, 1, 0);
               int slopeZ = isExact ? slopeInChunk(tile, blocks, x, z, 0, 1) : slope(tile, x, z, 0, 1);
               book.column(blockX, blockZ, slopeX, slopeZ, depths[i], guess[i]);
               int air = !wet || blocks != null && blocks.top(blocks.before, column) > highest ? Integer.MIN_VALUE : highest + 1;
               BlockState deep = null;
               BlockState top;
               if (blocks == null) {
                  top = book.block(biome, ground, 1, 64, air);
                  deep = book.block(biome, ground - 5, 6, 59, air);
               } else if (raised[i] != tile.ground[i]) {
                  top = book.block(nearby.at(blockX, ground, blockZ), ground, 1, 64, air);
                  deep = book.block(nearby.at(blockX, ground - 5, blockZ), ground - 5, 6, 59, air);
                  tile.simple[i] = true;
               } else {
                  int above = blocks.rowUp(blocks.before, column, ground, 64);
                  int below = blocks.rowDown(blocks.solid, column, ground, 8);
                  Holder<Biome> here = ground == Math.max(highest, this.minY) ? biome : nearby.at(blockX, ground, blockZ);
                  top = book.block(here, ground, above, below == 8 ? 64 : below, air);
                  if (above > 1 && top != null && top.is(Blocks.DIRT)) {
                     top = book.block(here, ground, 1, below == 8 ? 64 : below, air);
                  }
               }

               // Where the world's rules give water or air, the game takes the block away and asks for the next one below.
               int bed = ground;
               int filled = -32768;

               while (top != null && (top.getBlock() instanceof LiquidBlock || top.isAir()) && ground - bed < 8) {
                  boolean liquid = !top.isAir();
                  if (liquid && filled == -32768) {
                     filled = bed;
                  }

                  if (blocks != null) {
                     blocks.clear(blocks.solid, column, bed);
                     if (liquid) {
                        blocks.set(blocks.water, column, bed);
                     }
                  }

                  top = book.block(nearby.at(blockX, --bed, blockZ), bed, 1 + ground - bed, 64, air);
               }

               top = top != null && top.isAir() ? null : top;
               if (bed < ground) {
                  raised[i] = (short)bed;
                  if (!wet && filled != -32768) {
                     wet = true;
                     tile.water[i] = (short)filled;
                     tile.wet[i] = Snow.falls(biome.value(), pos.set(blockX, filled, blockZ), this.sea) ? Blocks.ICE.defaultBlockState() : this.fluid;
                  }
               }

               boolean snow = !wet && Snow.falls(biome.value(), pos.set(blockX, ground + 1, blockZ), this.sea);
               tile.snow[i] = snow;
               // The sides of grass are white below snow.
               tile.top[i] = top == null ? this.rock : snow && top.getBlock() instanceof SnowyBlock ? top.setValue(SnowyBlock.SNOWY, true) : top;
               if (blocks != null && tile.top[i].is(BlockTags.MANGROVE_ROOTS_CAN_GROW_THROUGH)) {
                  int above = ground - bed;

                  for (int down = 0; down < 16; down++) {
                     int y = bed - 1 - down;
                     if (!blocks.has(blocks.solid, column, y)) {
                        above = 0;
                        tile.below[i] = tile.below[i] | (blocks.has(blocks.water, column, y) ? 2 : 3) << 2 * down;
                     } else {
                        above++;
                        if (above > 8 || book.block(nearby.at(blockX, y, blockZ), y, 1 + above, 64, air) != top) {
                           break;
                        }

                        tile.below[i] = tile.below[i] | 1 << 2 * down;
                     }
                  }
               }

               tile.deep[i] = deep == null || deep.isAir() ? this.rock : deep;
               if (tile.isForTrees) {
                  this.layers(tile, book, nearby, blocks, column, i, blockX, blockZ, ground, bed);
               }

               if (tile.islands != null && blocks == null) {
                  for (int number = 1; number < tile.islands.count[i]; number++) {
                     int at = tile.islands.top(i, number) - 1;
                     BlockState lower = book.block(nearby.at(blockX, at, blockZ), at, 1, 64, Integer.MIN_VALUE);
                     tile.islands.block[i * Islands.MOST + number] = lower == null || lower.isAir() ? this.rock : lower;
                  }
               }
            }
         }
      }

      for (int i = 0; i < raised.length; i++) {
         if (blocks != null && raised[i] != tile.ground[i]) {
            int column = blocks.index(i / 34 - 1, i % 34 - 1);
            blocks.fill(blocks.solid, column, tile.ground[i] + 1, raised[i], true);
            blocks.fill(blocks.water, column, tile.ground[i] + 1, raised[i], false);
         }

         tile.ground[i] = raised[i];
         if (tile.islands != null) {
            tile.islands.raise(i, raised[i]);
         }

         if (raised[i] >= tile.water[i]) {
            tile.water[i] = -32768;
            tile.wet[i] = null;
         }
      }
   }

   /** The blocks below the top one as the game makes them: from the top down, with what is dug out of rock that was there before. */
   private void layers(
      LandTile tile,
      SurfaceBook book,
      LandSource.Nearby nearby,
      @Nullable LandBlocks blocks,
      int column,
      int i,
      int blockX,
      int blockZ,
      int ground,
      int bed
   ) {
      int above = 0;
      boolean dugTop = false;
      int old = tile.ground[i];
      int y = blocks == null ? ground : Math.max(ground, blocks.top(blocks.before, column));
      int water = blocks != null && blocks.has(blocks.water, column, y + 1) ? blocks.top(blocks.water, column) + 1 : Integer.MIN_VALUE;

      for (; y >= Math.max(bed - LandTile.LAYERS, this.minY); y--) {
         boolean isRaised = y <= ground && y > old;
         boolean before = blocks == null || isRaised || blocks.has(blocks.before, column, y);
         boolean solid = blocks == null || isRaised || y <= ground && y > bed || blocks.has(blocks.solid, column, y);
         BlockState block;
         if (!before) {
            boolean wet = blocks.has(blocks.water, column, y);
            // As in the game, only air makes a new top. Below water the count goes on.
            above = wet ? above : 0;
            dugTop = false;
            water = !wet ? Integer.MIN_VALUE : water == Integer.MIN_VALUE ? y + 1 : water;
            block = wet ? this.fluid : Blocks.AIR.defaultBlockState();
         } else {
            above++;
            if (!solid) {
               dugTop |= above == 1;
               block = blocks.has(blocks.water, column, y) ? this.fluid : Blocks.AIR.defaultBlockState();
            } else if (y > bed) {
               continue;
            } else {
               Holder<Biome> biome = nearby.column == null ? nearby.at(blockX, y, blockZ) : nearby.column.at(blockX, y, blockZ);
               int below = blocks == null || isRaised ? 8 : blocks.rowDown(blocks.before, column, y, 8);
               below = below == 8 ? 64 : below;
               block = book.block(biome, y, above, below, water);
               if (dugTop && block != null && block.is(Blocks.DIRT)) {
                  block = book.block(biome, y, 1, below, water);
               }

               dugTop = false;
               block = block == null ? this.rock : block;
            }
         }

         if (y == bed) {
            if (solid && !block.isAir() && !tile.top[i].is(block.getBlock())) {
               tile.top[i] = tile.snow[i] && block.getBlock() instanceof SnowyBlock ? block.setValue(SnowyBlock.SNOWY, true) : block;
            }
         } else if (y < bed) {
            int kind = 0;

            while (kind < tile.layerKinds.length && tile.layerKinds[kind] != block) {
               kind++;
            }

            if (kind == tile.layerKinds.length) {
               tile.layerKinds = java.util.Arrays.copyOf(tile.layerKinds, kind + 1);
               tile.layerKinds[kind] = block;
            }

            tile.layers[i * LandTile.LAYERS + bed - y - 1] = (byte)kind;
         }
      }
   }

   /**
    * After an error in the middle of a tile: ground without a block would be drawn black. The block that the world's rules give there without knowing the
    * biome is nearly always the right one, and stone is still better than a hole that looks like night.
    */
   public void mend(LandTile tile) {
      Holder<Biome> biome = this.anyBiome();
      BlockState block = null;

      for (int i = 0; i < tile.top.length; i++) {
         if (tile.ground[i] != -32768 && tile.top[i] == null) {
            if (block == null) {
               block = this.usual(biome, tile, i);
               tile.mended = block;
               // It would run into the same error.
               tile.rock = null;
            }

            tile.top[i] = block;
            tile.deep[i] = LandMesher.earth(tile.deep[i] == null ? block : tile.deep[i]);
            tile.biome[i] = tile.biome[i] == null ? biome : tile.biome[i];
         }
      }
   }

   private BlockState usual(Holder<Biome> biome, LandTile tile, int i) {
      try {
         SurfaceBook book = this.formulas.get().book;
         book.column(tile.blockX(i / 34 - 1), tile.blockZ(i % 34 - 1), 0, 0, 3, tile.ground[i]);
         BlockState block = book.block(biome, tile.ground[i], 1, 64, Integer.MIN_VALUE);
         return block == null || block.isAir() || block.getBlock() instanceof LiquidBlock ? this.rock : block;
      } catch (RuntimeException | LinkageError e) {
         return this.rock;
      }
   }

   private Holder<Biome> anyBiome() {
      return this.biomes.possibleBiomes().iterator().next();
   }

   /** As the game works it out: before anything is dug, and at the edge of a chunk without the one beside it. */
   private static int slopeInChunk(LandTile tile, LandBlocks blocks, int x, int z, int alongX, int alongZ) {
      int along = alongX == 0 ? tile.blockZ(z) & 15 : tile.blockX(x) & 15;
      int next = along == 15 ? 0 : 1;
      int last = along == 0 ? 0 : 1;
      return solidOrWater(blocks, x + next * alongX, z + next * alongZ) - solidOrWater(blocks, x - last * alongX, z - last * alongZ);
   }

   private static int solidOrWater(LandBlocks blocks, int x, int z) {
      int column = blocks.index(Math.clamp(x, -1, 32), Math.clamp(z, -1, 32));
      return Math.max(blocks.top(blocks.before, column), blocks.top(blocks.water, column));
   }

   private static int slope(LandTile tile, int x, int z, int alongX, int alongZ) {
      int next = height(tile, Math.min(x + alongX, 32), Math.min(z + alongZ, 32));
      int last = height(tile, Math.max(x - alongX, -1), Math.max(z - alongZ, -1));
      return next - last >> tile.level;
   }

   private static int height(LandTile tile, int x, int z) {
      int i = LandTile.index(x, z);
      return Math.max(tile.ground[i], tile.water[i]);
   }

   private static final class Formulas {
      private final LandLattice lattice;
      private final LandBlocks blocks;
      private final LandSource.Ground rough;
      private final LandFormula climate;
      private final Climates game;
      private final Map<DensityFunction, DensitySampler> climates = new IdentityHashMap<>();
      private final SurfaceBook book;
      private final DensitySampler whole;

      /** router: the game's, by whose functions it asks for the climate. ours: the same formulas, perhaps in a quicker way. */
      Formulas(RandomState state, Climates game, NoiseRouter router, NoiseRouter ours, MaterialRule rule, int minY, int height, int top, boolean keepsSamples) {
         this.book = new SurfaceBook(state, rule);
         this.whole = state.getSampler(router.finalDensity());
         this.lattice = new LandLattice(state, ours, minY, height);
         this.blocks = new LandBlocks(minY, Math.max(height, top - minY));
         this.rough = new LandSource.Ground(state, ours, 9, keepsSamples);
         this.climate = new LandFormula(state, 4, 1, 0);
         this.game = game;
         this.climate(router.temperature(), ours.temperature());
         this.climate(router.vegetation(), ours.vegetation());
         this.climate(router.continents(), ours.continents());
         this.climate(router.erosion(), ours.erosion());
         this.climate(router.depth(), ours.depth());
         this.climate(router.ridges(), ours.ridges());
      }

      private void climate(DensityFunction game, DensityFunction ours) {
         this.climates.computeIfAbsent(game, function -> this.climate.exact(ours));
      }

      Sampler climate(SamplerContext context) {
         return this.game.sampler(context, this.climates);
      }
   }

   private static final class Ground {
      private final LandFormula formula;
      private final DensitySampler density;
      private final DensitySampler quick;
      private final int tall;
      private final float clear;
      private final @Nullable Noodles noodles;
      private final DensitySampler[] noises;

      /** keepsSamples: a world without a floor. The game draws its lines between samples before it squeezes them and takes out the tunnels, so the samples here are from before that, too. */
      Ground(RandomState state, NoiseRouter router, int leftOut, boolean keepsSamples) {
         LandLattice.Ground ground = LandLattice.Ground.of(router);
         // Samples that are wider apart than the columns here have lines between them, which only the whole formula knows.
         boolean known = ground.known() && ground.wide() == 4;
         this.tall = ground.tall();
         this.clear = known ? LandLattice.CLEAR_AIR : CLEAR_AIR;
         this.formula = new LandFormula(state, 4, this.tall, leftOut);
         DensityFunction whole = keepsSamples ? Corners.in(router.finalDensity()) : router.finalDensity();
         this.density = this.formula.exact(known ? ground.rock() : whole);
         this.quick = this.formula.quick(known ? ground.rock() : whole);
         this.noodles = known ? ground.noodles() : null;
         this.noises = this.noodles == null ? new DensitySampler[0] : this.noodles.inputs().stream().map(this.formula::exact).toArray(DensitySampler[]::new);
      }

      /** All blocks between two samples, the lowest one in the lowest bit. */
      long blocks(SamplerContext context, int x, int minY, int z, int cell, float below, float above) {
         long blocks = 0L;

         if (this.noodles == null) {
            for (int y = 0; y < this.tall; y++) {
               blocks |= below + (above - below) * y / this.tall > 0.0F ? 1L << y : 0L;
            }
         } else {
            // The highest one again and again, with less left each time.
            for (int y = this.top(context, x, minY, z, cell, below, above, this.tall); y >= 0; y = this.top(context, x, minY, z, cell, below, above, y)) {
               blocks |= 1L << y;
            }
         }

         return blocks;
      }

      /** The highest block between two samples, or -1. */
      int top(SamplerContext context, int x, int minY, int z, int cell, float below, float above) {
         return this.top(context, x, minY, z, cell, below, above, this.tall);
      }

      private int top(SamplerContext context, int x, int minY, int z, int cell, float below, float above, int under) {
         int bottom = cell * this.tall / NOODLE_TALL * NOODLE_TALL;
         boolean dug = this.noodles != null && this.noodles.isIn(input -> {
            float[] corners = new float[8];
            Arrays.fill(corners, 0, 4, this.noises[input].sampleValue(context, x, minY + bottom, z));
            Arrays.fill(corners, 4, 8, this.noises[input].sampleValue(context, x, minY + bottom + NOODLE_TALL, z));
            return corners;
         });

         for (int y = under - 1; y >= 0; y--) {
            if (below + (above - below) * y / this.tall > 0.0F
               && (!dug || this.noodles.isSolid(0.0F, (cell * this.tall - bottom + y) / (float)NOODLE_TALL, 0.0F))) {
               return y;
            }
         }

         return -1;
      }
   }

   private final class Nearby {
      private static final int HEIGHTS = 8;
      private final NoiseBiomeResolver biomes;
      private final LandFormula climate;
      private final DensityVolume places;
      /** Several heights of each place: a block asks for two above each other, and its neighbor often for the same two. */
      private final Holder<Biome>[] found;
      private final int[] heights;
      private final @Nullable BiomeManager moved;
      private final @Nullable BiomeColumn column;
      private @Nullable Holder<Biome> instead;

      Nearby(SamplerContext context, LandTile tile, @Nullable CardLand card) {
         LandSource.Formulas formulas = LandSource.this.formulas.get();
         int step = Math.max(4, tile.step);
         int x = tile.level < 2 ? tile.blockX(-1) >> 2 << 2 : tile.blockX(-1);
         int z = tile.level < 2 ? tile.blockZ(-1) >> 2 << 2 : tile.blockZ(-1);
         this.places = new DensityVolume((tile.blockX(32) - x) / step + 1, 1, (tile.blockZ(32) - z) / step + 1, x, 0, z, step, 1, step);
         this.climate = formulas.climate;
         this.found = new Holder[HEIGHTS * this.places.size()];
         this.heights = new int[HEIGHTS * this.places.size()];
         SamplerContext own = tile.level < 2 ? SamplerContext.builder().enableCaches().build() : context;
         if (card == null) {
            this.climate.prepare(own, this.places);
         } else {
            int side = LandPrograms.side(tile.level);
            int first = (x - LandPrograms.firstBlock(tile.level, tile.x)) / step * side + (z - LandPrograms.firstBlock(tile.level, tile.z)) / step;
            this.climate.prepare(this.places.size(), (function, values) -> {
               int number = 1 + LandSource.this.climates.indexOf(function);

               for (int i = 0; i < this.places.size(); i++) {
                  values[i] = card.number(number, first + i / this.places.sizeZ() * side + i % this.places.sizeZ());
               }
            });
         }

         this.biomes = LandSource.this.biomes.createResolver(formulas.climate(own));
         if (tile.step < 4) {
            long seed = BiomeManager.obfuscateSeed(LandSource.this.state.seed());
            NoiseBiomeResolver source = this::find;
            this.moved = new BiomeManager(source, seed);
            this.column = TREE_BIOMES && tile.isForTrees ? new BiomeColumn(source, seed) : null;
         } else {
            this.moved = null;
            this.column = null;
         }
      }

      Holder<Biome> at(int blockX, int blockY, int blockZ) {
         return this.moved == null ? this.unmoved(blockX, blockY, blockZ) : this.moved.getBiome(blockX, blockY, blockZ);
      }

      Holder<Biome> unmoved(int blockX, int blockY, int blockZ) {
         return this.find(blockX, blockY >> 2, blockZ, blockX >> 2, blockZ >> 2);
      }

      private Holder<Biome> find(int quartX, int quartY, int quartZ) {
         return this.find(quartX << 2, quartY, quartZ << 2, quartX, quartZ);
      }

      private Holder<Biome> find(int blockX, int y, int blockZ, int quartX, int quartZ) {
         int place = (blockX - this.places.minBlockX()) / this.places.stepBlockX() * this.places.sizeZ()
            + (blockZ - this.places.minBlockZ()) / this.places.stepBlockZ();
         int known = HEIGHTS * place + (y & HEIGHTS - 1);
         Holder<Biome> biome = this.found[known];
         if (biome == null || this.heights[known] != y) {
            this.climate.goTo(place);
            this.found[known] = biome = this.instead == null ? this.ask(quartX, y, quartZ) : this.instead;
            this.heights[known] = y;
         }

         return biome;
      }

      // Biomes can come from other mods. Land with the wrong biome looks a little wrong, land without one can't be drawn at all.
      private Holder<Biome> ask(int quartX, int y, int quartZ) {
         try {
            return this.biomes.getNoiseBiome(quartX, y, quartZ);
         } catch (RuntimeException | LinkageError e) {
            this.instead = LandSource.this.anyBiome();
            if (!LandSource.this.complained.getAndSet(true)) {
               Uranium.LOGGER.error("The biome of distant land at {}, {} is not known. It looks like {} there", new Object[]{quartX << 2, quartZ << 2, this.instead.getRegisteredName(), e});
            }

            return this.instead;
         }
      }
   }

   /** Waits for a building that another thread is working out. */
   public boolean isWaitingForBuilding(Thread thread) {
      return this.buildings != null && this.buildings.isWaiting(thread);
   }

   public boolean isWorkingOutBuilding(Thread thread) {
      return this.buildings != null && this.buildings.isMaking(thread);
   }

   /** This thread hangs. Those who wait for its building go on without. */
   public void leaveBuilding(Thread thread) {
      if (this.buildings != null) {
         this.buildings.leave(thread);
      }
   }
}
