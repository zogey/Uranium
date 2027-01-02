package dev.uranium.distant;

import dev.uranium.Uranium;
import dev.uranium.generation.trees.FixedTrees;
import dev.uranium.mixin.UraniumMixinPlugin;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.FeatureSorter.StepFeatureData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.GenerationStep.Decoration;
import net.minecraft.world.level.levelgen.feature.AbstractHugeMushroomFeature;
import net.minecraft.world.level.levelgen.feature.BambooFeature;
import net.minecraft.world.level.levelgen.feature.ChorusPlantFeature;
import net.minecraft.world.level.levelgen.feature.DiskFeature;
import net.minecraft.world.level.levelgen.feature.EndGatewayFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.GeodeFeature;
import net.minecraft.world.level.levelgen.feature.IcebergFeature;
import net.minecraft.world.level.levelgen.feature.LakeFeature;
import net.minecraft.world.level.levelgen.feature.MultifaceGrowthFeature;
import net.minecraft.world.level.levelgen.feature.OreFeature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.SpikeFeature;
import net.minecraft.world.level.levelgen.feature.SnowAndFreezeFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.VegetationPatchFeature;
import net.minecraft.world.level.levelgen.placement.FeaturePlacer;
import net.minecraft.world.level.levelgen.placement.HeightmapPlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

public final class LandPlants {
   private static final int LAST_REAL = 2;
   static final int AROUND = 16;
   private static final int SAMPLE = 64;
   /** Blocks to a side of a list of trees. All levels take the same lists, so a tree stays the same one when the land around it gets finer. */
   private static final int LIST = 32;
   /** How much higher or lower than the ground of its list a tree may stand, times the width of the columns. A cave can be open there. */
   private static final int MOST_UP = 4;
   /** The widest pieces with exact trees in a world with fixed trees. */
   private static final int LAST_EXACT = Math.clamp(Integer.getInteger("uranium.distant.exact_level", 1), -1, LAST_REAL);
   /** The coarsest level whose pieces take their trees from the lists. */
   private static final int LAST_SHARED = Math.clamp(Integer.getInteger("uranium.distant.shared_level", 2), 0, LAST_REAL);
   private static final boolean SHARED = UraniumMixinPlugin.states().isOn("distant.shared_trees");
   static final boolean PACKED_TREE_GROUND = UraniumMixinPlugin.states().isOn("distant.packed_tree_ground");
   /** Chorus plants and gateways, only there in the End. */
   private static final boolean CHORUS = UraniumMixinPlugin.states().isOn("distant.end_plants");
   private static final float WOOD = 0.3F;
   private static final double SMALL = 0.35;
   /** So much of a wide column has to be built on. */
   private static final float COARSE_SHARE = 0.35F;
   /** Tall grass and sunflowers have two blocks. What is higher, such as bamboo or vines at a tree, isn't a small plant. */
   private static final int TALLEST_SMALL = 2;
   private final ServerLevel level;
   private final ChunkGenerator generator;
   private final int sea;
   /** Ends of data packs and mods stay as they were, also without the plants of the End. */
   private final boolean isGamesEnd;
   private final LandPlants.Plant[] plants;
   private final Map<Biome, BitSet> byBiome = new IdentityHashMap<>();
   /** Which of the plants are rocks. They don't grow in samples: all pieces that are missing in the picture wait for those. */
   private final BitSet rocks = new BitSet();
   /**
    * For fixed trees: also what the game plants after the trees. The next chunk finds it there, and a tree that wants to lay leaves where grass stands takes
    * other random numbers from then on, which moves all trees after it. Null in worlds without.
    */
   private final LandPlants.Plant @Nullable [] all;
   private final Map<Biome, BitSet> allByBiome = new IdentityHashMap<>();
   /** Grass, ferns and flowers, for Sprouts. Those that the game plants before a tree are in plants, too. */
   private final LandPlants.Plant[] small;
   /** Those that are in plants, and all others. The first ones have to find the ground without trees, as in the game. */
   private final Map<Biome, BitSet> earlyByBiome = new IdentityHashMap<>();
   private final Map<Biome, BitSet> lateByBiome = new IdentityHashMap<>();
   private final Map<LandPlants.Place, LandPlants.Sample[]> samples = new ConcurrentHashMap<>();
   private final ThreadLocal<PlantWorld> worlds;
   private final LandBuildings buildings;
   private final Neighbors neighbors = new Neighbors();
   private final Groves groves = new Groves();
   private final Floors floors = new Floors();
   private final GrownChunks chunks = new GrownChunks();
   private final Set<PlacedFeature> failed = ConcurrentHashMap.newKeySet();
   private final Map<Thread, PlantWorld> worldOf = new ConcurrentHashMap<>();
   /** A thread got stuck in these. They don't grow on distant land any more. */
   private final Set<PlacedFeature> stuck = ConcurrentHashMap.newKeySet();
   private final Map<BlockState, LandPlants.Form> forms = new ConcurrentHashMap<>();

   public LandPlants(ServerLevel level, ChunkGenerator generator, LandBuildings buildings) {
      this.buildings = buildings;
      this.level = level;
      this.generator = generator;
      this.sea = level.getSeaLevel();
      this.isGamesEnd = OuterIslands.isGames(generator);
      this.worlds = ThreadLocal.withInitial(() -> {
         PlantWorld world = new PlantWorld(level);
         this.worldOf.put(Thread.currentThread(), world);
         return world;
      });
      List<LandPlants.Plant> plants = new ArrayList<>();
      List<LandPlants.Plant> small = new ArrayList<>();
      List<LandPlants.Plant> all = new ArrayList<>();
      BitSet late = new BitSet();
      List<StepFeatureData> steps = generator.featuresPerStep.get();

      for (int step = 0; step < steps.size(); step++) {
         for (PlacedFeature feature : steps.get(step).features()) {
            boolean isKept = this.isTree(feature) || this.comesBefore(feature, step);
            if (Sprouts.ON && step == Decoration.VEGETAL_DECORATION.ordinal() && !this.isTree(feature) && isSmall(feature)) {
               late.set(small.size(), !isKept);
               small.add(new LandPlants.Plant(feature, steps.get(step).indexMapping().applyAsInt(feature), step, false, false));
            }

            if (FixedTrees.isActive() && (isKept || mayBeInTheWay(feature, step))) {
               all.add(new LandPlants.Plant(feature, steps.get(step).indexMapping().applyAsInt(feature), step, this.isTree(feature), isRare(feature)));
            }

            if (isKept) {
               this.rocks.set(plants.size(), isRock(feature, step));
               plants.add(new LandPlants.Plant(feature, steps.get(step).indexMapping().applyAsInt(feature), step, this.isTree(feature), isRare(feature)));
            }
         }
      }

      this.plants = plants.toArray(LandPlants.Plant[]::new);
      this.small = small.toArray(LandPlants.Plant[]::new);
      this.all = all.isEmpty() ? null : all.toArray(LandPlants.Plant[]::new);

      for (Holder<Biome> biome : generator.getBiomeSource().possibleBiomes()) {
         List<HolderSet<PlacedFeature>> features = generator.getBiomeGenerationSettings(biome).features();
         this.byBiome.put(biome.value(), growing(this.plants, features));
         if (this.all != null) {
            this.allByBiome.put(biome.value(), growing(this.all, features));
         }

         BitSet early = growing(this.small, features);
         BitSet lateHere = (BitSet)early.clone();
         lateHere.and(late);
         early.andNot(late);
         this.earlyByBiome.put(biome.value(), early);
         this.lateByBiome.put(biome.value(), lateHere);
      }
   }

   private static BitSet growing(LandPlants.Plant[] plants, List<HolderSet<PlacedFeature>> features) {
      BitSet here = new BitSet();

      for (int i = 0; i < plants.length; i++) {
         LandPlants.Plant plant = plants[i];
         if (plant.step < features.size() && features.get(plant.step).stream().anyMatch(holder -> holder.value() == plant.feature)) {
            here.set(i);
         }
      }

      return here;
   }

   /** Everything on the surface that can stand where a tree of a later chunk looks. What grows on the walls of caves isn't. */
   private static boolean mayBeInTheWay(PlacedFeature feature, int step) {
      if (step == Decoration.TOP_LAYER_MODIFICATION.ordinal()) {
         return feature.getFeatures().map(Holder::value).anyMatch(part -> part instanceof SnowAndFreezeFeature);
      }

      if (isEarth(feature)) {
         return true;
      }

      return step == Decoration.VEGETAL_DECORATION.ordinal()
         ? feature.getFeatures().map(Holder::value).noneMatch(part -> part instanceof MultifaceGrowthFeature)
         : step < Decoration.VEGETAL_DECORATION.ordinal() && feature.getFeatures().map(Holder::value).anyMatch(part -> part instanceof LakeFeature);
   }

   /** Lumps of dirt in the rock. Where rock is bare, trees stand on them. */
   private static boolean isEarth(PlacedFeature feature) {
      return feature.getFeatures()
         .map(Holder::value)
         .anyMatch(part -> part instanceof OreFeature ore && ore.targetStates().stream().anyMatch(target -> target.state().is(BlockTags.DIRT)));
   }

   private static boolean isSmall(PlacedFeature feature) {
      return feature.getFeatures().map(Holder::value).anyMatch(part -> part instanceof SimpleBlockFeature);
   }

   private boolean isTree(PlacedFeature feature) {
      return feature.getFeatures().map(Holder::value).anyMatch(part -> isLarge(part) && (this.isGamesEnd || !isOfEnd(part)));
   }

   private static boolean isOfEnd(Feature feature) {
      return feature instanceof ChorusPlantFeature || feature instanceof EndGatewayFeature;
   }

   /** Boulders: rocks that geodes make. */
   private static final boolean BOULDERS = UraniumMixinPlugin.states().isOn("distant.boulders");
   /** Cliffs and ponds. Off by itself: where there are many of them, it takes much longer after joining until distant land is finished. */
   private static final boolean CLIFFS = UraniumMixinPlugin.states().isOn("distant.cliffs");
   static final boolean ROCKS = BOULDERS || CLIFFS;

   /** What data packs lay before anything grows: cliffs, boulders and ponds. Those that don't ask for the height of the ground lie in caves, as the game's own geodes. */
   private static boolean isRock(PlacedFeature feature, int step) {
      return ROCKS
         && step < Decoration.UNDERGROUND_DECORATION.ordinal()
         && feature.placement().stream().anyMatch(place -> place instanceof HeightmapPlacement)
         && feature.getFeatures().map(Holder::value).anyMatch(part -> CLIFFS && part instanceof VegetationPatchFeature || BOULDERS && part instanceof GeodeFeature);
   }

   /** One in hundreds of chunks. In a sample that stands for all of a biome it would be everywhere. */
   private static boolean isRare(PlacedFeature feature) {
      return feature.getFeatures().map(Holder::value).anyMatch(part -> part instanceof EndGatewayFeature);
   }

   private boolean comesBefore(PlacedFeature feature, int step) {
      if (feature.getFeatures().map(Holder::value).anyMatch(part -> part instanceof DiskFeature)) {
         return step < Decoration.VEGETAL_DECORATION.ordinal();
      }

      // A tree doesn't stand on stone.
      if (isRock(feature, step)) {
         return true;
      }

      if (step == Decoration.VEGETAL_DECORATION.ordinal()
         && !feature.getFeatures().map(Holder::value).noneMatch(part -> part instanceof SimpleBlockFeature || part instanceof BambooFeature)) {
         for (Holder<Biome> biome : this.generator.getBiomeSource().possibleBiomes()) {
            List<HolderSet<PlacedFeature>> features = this.generator.getBiomeGenerationSettings(biome).features();
            boolean found = false;

            for (Holder<PlacedFeature> next : step < features.size() ? features.get(step) : List.<Holder<PlacedFeature>>of()) {
               if (found && this.isTree(next.value())) {
                  return true;
               }

               found |= next.value() == feature;
            }
         }

         return false;
      } else {
         return false;
      }
   }

   private static boolean isLarge(Feature feature) {
      return feature instanceof TreeFeature
         || feature instanceof AbstractHugeMushroomFeature
         || feature instanceof IcebergFeature
         || CHORUS && isOfEnd(feature)
         || feature instanceof SpikeFeature;
   }

   /** Whether finished pieces of this level can have the same trees as those beside them, and as finer ones in the same place. */
   public static boolean canShare(int level) {
      return SHARED && level <= LAST_SHARED;
   }

   /**
    * Whether the trees of this piece come from lists that grew in the order of fixed trees, as those of the real chunks. They take ten times as long, so wider pieces have trees as in any other
    * world. Which level a piece has follows from its size in the picture, in a zoom as well, and once one gets closer it is replaced by finer ones, that have the exact trees.
    */
   private static boolean isExact(LandTile tile) {
      return FixedTrees.isActive() && tile.level <= LAST_EXACT;
   }

   /** With Ultra Trees more lists of trees are kept, see Groves. */
   public static void keepMore(boolean keepsMore) {
      Groves.keepsMore = keepsMore;
   }

   /** Whether pieces of this level show the very trees that the real chunks get. Only in a world with fixed trees. */
   public static boolean hasExact(int level) {
      return FixedTrees.isActive() && level <= LAST_EXACT && canShare(level);
   }

   /** The same for one of its lists. While real trees take the place of guessed ones, a piece at the edge has both kinds, see ExactLists. */
   private static boolean isExact(LandTile tile, int x, int z) {
      return isExact(tile) && (tile.exactLists == null || tile.exactLists.has(x, z));
   }

   /** With Ultra Trees: the exact list isn't shown yet in this place, and nothing stands in for it. */
   private static boolean isEmpty(LandTile tile, int x, int z) {
      return tile.isNear && tile.exactLists != null && !tile.exactLists.has(x, z);
   }

   private static boolean isShared(LandTile tile) {
      return canShare(tile.level) && !tile.quick && !tile.isAlone && !tile.withoutTrees;
   }

   /** The same, and what this piece takes next isn't thrown away before. */
   private boolean has(LandTile tile, int x, int z) {
      boolean isExact = isExact(tile, x, z);
      return this.groves.has(x, z, isExact) || !isExact(tile) && FixedTrees.isActive() && this.groves.has(x, z, true);
   }

   /** Whether there is a list that this piece takes for this place. */
   private boolean isThere(LandTile tile, int x, int z) {
      boolean isExact = isExact(tile, x, z);
      return this.groves.isThere(x, z, isExact) || !isExact(tile) && FixedTrees.isActive() && this.groves.isThere(x, z, true);
   }

   /** The corner of the first list whose trees can reach this piece, and how many there are to a side. */
   private static int firstList(int corner) {
      return Math.floorDiv(corner, LIST) - 1;
   }

   private static int lists(LandTile tile) {
      return tile.step + 2;
   }

   /**
    * Finds the trees of this piece and around it, or lets them grow. This comes before the ground of the piece itself, because each thread has only one
    * place to work out ground. False if the ground for a list went missing on the way, then the trees of this piece grow alone once more, or if the piece is dropped.
    */
   public boolean prepare(LandTile tile, LandSource source, BooleanSupplier isDropped) {
      if (!isShared(tile)) {
         return true;
      }

      int wide = lists(tile);
      Groves.Grove[] around = new Groves.Grove[wide * wide];

      // First what no other thread grows right now, so that several threads share the work instead of waiting for each other.
      for (int round = 0; round < 2 * around.length; round++) {
         int i = round % around.length;
         if (around[i] == null && FixedTrees.isActive() && !isExact(tile)) {
            // Next to a finer piece its lists are there. With the same ones no crown is cut where the two meet.
            around[i] = this.groves.peek(firstList(tile.x) + i / wide, firstList(tile.z) + i % wide, true);
         }

         if (around[i] == null) {
            int x = firstList(tile.x) + i / wide;
            int z = firstList(tile.z) + i % wide;
            if (isEmpty(tile, x, z)) {
               continue;
            }

            if (isDropped.getAsBoolean()) {
               tile.isDropped = true;
               return false;
            }

            boolean isExact = isExact(tile, x, z);
            boolean[] isLost = new boolean[1];
            around[i] = this.groves.get(x, z, isExact, round >= around.length, () -> {
               int ring = floorsAround(isExact);
               int side = 2 * ring + 1;
               boolean ordered = ring != 0 && this.all != null;
               Floors.Floor[] packed = ordered && PACKED_TREE_GROUND ? new Floors.Floor[side * side] : null;
               LandTile[] land = packed == null ? new LandTile[side * side] : null;

               for (int k = 0; k < side * side; k++) {
                  int landX = x + k / side - ring;
                  int landZ = z + k % side - ring;
                  Floors.Floor floor = this.floors.get(landX, landZ, isExact);
                  if (floor == null) {
                     if (tile.isPatient || isExact && tile.keepsOld) {
                        isLost[0] = true;
                        return null;
                     }

                     LandTile next = floorTile(landX, landZ, isExact);
                     source.fill(next);
                     floor = this.floors.keep(next);
                  }

                  if (packed == null) {
                     land[k] = floor.tile(0, landX, landZ);
                  } else {
                     packed[k] = floor;
                  }
               }

               // The list keeps the middle piece's own ground and water, including its border.
               LandTile middle = packed == null ? land[land.length / 2] : packed[packed.length / 2].tile(0, x, z);
               return ordered ? this.growInOrder(middle, land, packed) : this.growAlone(middle);
            });
            if (isLost[0]) {
               tile.isDropped = !tile.isPatient;
               tile.isAlone = tile.isPatient;
               return false;
            }
         }
      }

      tile.around = around;
      return true;
   }

   /**
    * How many lists around one have to give their ground, too. With fixed trees a chunk knows what came before it, up to two chunks away, and those
    * look a little further.
    */
   private static int floorsAround(boolean isExact) {
      return isExact ? 2 : 0;
   }

   /**
    * The ground for a list is always the same quick one, whatever the graphics card has worked out in that place for other reasons. Fixed trees need the
    * finished one, with caves, holes and what villages level, because one tree that looks different moves all that come after it.
    */
   private static LandTile floorTile(int x, int z, boolean isExact) {
      LandTile floor = new LandTile(0, x, z, !isExact);
      floor.isForTrees = isExact;
      return floor;
   }

   /** The ground for the lists of this piece that nobody has asked for yet. Whoever calls this has to give each of them to keep. */
   public List<LandTile> missing(LandTile tile) {
      if (!isShared(tile)) {
         return List.of();
      }

      List<LandTile> missing = new ArrayList<>();
      int wide = lists(tile);

      for (int i = 0; i < wide * wide; i++) {
         int x = firstList(tile.x) + i / wide;
         int z = firstList(tile.z) + i % wide;
         if (!isEmpty(tile, x, z) && !this.has(tile, x, z)) {
            boolean isExact = isExact(tile, x, z);
            int ring = floorsAround(isExact);

            for (int nextX = x - ring; nextX <= x + ring; nextX++) {
               for (int nextZ = z - ring; nextZ <= z + ring; nextZ++) {
                  if (this.floors.want(nextX, nextZ, isExact)) {
                     missing.add(floorTile(nextX, nextZ, isExact));
                  }
               }
            }
         }
      }

      return missing;
   }

   /** Whether all lists of this piece are there already, so that its trees can be whole without any work. Changes nothing. */
   public boolean hasLists(LandTile tile) {
      int wide = lists(tile);

      for (int i = 0; i < wide * wide; i++) {
         if (!isEmpty(tile, firstList(tile.x) + i / wide, firstList(tile.z) + i % wide) && !this.isThere(tile, firstList(tile.x) + i / wide, firstList(tile.z) + i % wide)) {
            return false;
         }
      }

      return true;
   }

   /** Whether this piece waits for this ground: one of its lists grows on it, or beside it with fixed trees. The same places as in isWaiting. */
   public static boolean needs(LandTile tile, LandTile floor) {
      int ring = floorsAround(isExact(tile));
      int x = (floor.x >> 5) - firstList(tile.x);
      int z = (floor.z >> 5) - firstList(tile.z);
      if (isExact(tile) && tile.exactLists != null) {
         ring = floorsAround(floor.isForTrees);
         if (!isShared(tile)) {
            return false;
         }

         for (int i = 0; i < lists(tile) * lists(tile); i++) {
            int listX = i / lists(tile);
            int listZ = i % lists(tile);
            if (Math.max(Math.abs(listX - x), Math.abs(listZ - z)) <= ring && !isEmpty(tile, firstList(tile.x) + listX, firstList(tile.z) + listZ) && isExact(tile, firstList(tile.x) + listX, firstList(tile.z) + listZ) == floor.isForTrees) {
               return true;
            }
         }

         return false;
      }

      return isShared(tile) && isExact(tile) == floor.isForTrees && Math.min(x, z) >= -ring && Math.max(x, z) < lists(tile) + ring;
   }

   /** True while this piece has to wait for the ground of one of its lists. */
   public boolean isWaiting(LandTile tile) {
      if (isExact(tile) && tile.exactLists != null) {
         int wide = lists(tile);

         for (int i = 0; isShared(tile) && i < wide * wide; i++) {
            int x = firstList(tile.x) + i / wide;
            int z = firstList(tile.z) + i % wide;
            boolean isExact = isExact(tile, x, z);
            int ring = floorsAround(isExact);
            if (!isEmpty(tile, x, z) && !this.has(tile, x, z) && this.floors.isComing(x - ring, z - ring, 2 * ring + 1, isExact)) {
               return true;
            }
         }

         return false;
      }

      int ring = floorsAround(isExact(tile));
      return isShared(tile) && this.floors.isComing(firstList(tile.x) - ring, firstList(tile.z) - ring, lists(tile) + 2 * ring, isExact(tile));
   }

   /** Whether one of its lists has yet to grow around a building that isn't worked out. That can take seconds. */
   public boolean lacksBuildings(LandTile tile) {
      if (!isShared(tile)) {
         return false;
      }

      int wide = lists(tile);

      for (int i = 0; i < wide * wide; i++) {
         int x = firstList(tile.x) + i / wide;
         int z = firstList(tile.z) + i % wide;
         if (!isEmpty(tile, x, z) && !this.has(tile, x, z) && this.buildings.isLacking(x * LIST - AROUND, z * LIST - AROUND, (x + 1) * LIST + AROUND - 1, (z + 1) * LIST + AROUND - 1)) {
            return true;
         }
      }

      return false;
   }

   /** The ground of this piece can't be worked out. */
   public void giveUp(LandTile floor) {
      this.floors.giveUp(floor);
   }

   /** Keeps the ground of a list until its trees grow. */
   public void keep(LandTile floor) {
      this.floors.keep(floor);
   }

   /** The trees of one piece of the finest level, on its own ground and as if nothing grew around it. */
   private Groves.Grove growAlone(LandTile tile) {
      PlantWorld world = this.worlds.get();
      world.reset(tile.x - AROUND, tile.z - AROUND, tile.step * 32 + 2 * AROUND);
      cover(world, tile, new Neighbors.Land[]{null, null, null, null, Neighbors.Land.of(tile), null, null, null, null});
      this.buildings.build(world, null, false);
      world.startRecord();

      for (int x = AROUND; x < world.size() - AROUND; x += 16) {
         for (int z = AROUND; z < world.size() - AROUND; z += 16) {
            this.growChunk(world, x, z, this.plants, this.byBiome);
         }
      }

      // Only the two upper blocks of bamboo count as large. The stalk and the block with small leaves are needed for Sprouts.
      return world.endRecord(tile, block -> this.form(block) != LandPlants.Form.NOTHING || Sprouts.ON && Sprouts.isBamboo(block));
   }

   /**
    * The same in a world with fixed trees: chunk after chunk as the game does it there, first those around that come before one of the four in the middle.
    * The 5 x 5 pieces of ground are either packed or already made into tiles.
    */
   private Groves.Grove growInOrder(LandTile tile, LandTile @Nullable [] land, Floors.Floor @Nullable [] packed) {
      int around = LIST + AROUND;
      PlantWorld world = this.worlds.get();
      world.reset(tile.x - around, tile.z - around, LIST + 2 * around);
      try {
         world.cover(land, packed);
         this.buildings.build(world, null, false);
         world.startRecord();
         this.growChunks(world, around);
      } finally {
         world.releaseGround();
      }

      return world.endRecord(tile, block -> this.form(block) != LandPlants.Form.NOTHING || Sprouts.ON && Sprouts.is(block));
   }

   private void growChunks(PlantWorld world, int around) {
      boolean[] needed = NEEDED;

      for (int turn = 0; turn < FixedTrees.TURNS; turn++) {
         for (int i = 0; i < needed.length; i++) {
            int chunkX = i / CHUNKS;
            int chunkZ = i % CHUNKS;
            if (needed[i] && FixedTrees.turn(chunkX - 1, chunkZ - 1) == turn) {
               int x = chunkX * 16;
               int z = chunkZ * 16;
               world.startChunk(x, z, x >= around && z >= around && x < around + LIST && z < around + LIST);
               int placeX = world.minX() + x >> 4;
               int placeZ = world.minZ() + z >> 4;
               GrownChunks.Row row = this.chunks.get(placeX, placeZ);
               if (row != null) {
                  world.lay(row);
                  continue;
               }

               world.startRow();
               this.growChunk(world, x, z, this.all, this.allByBiome);
               row = world.endRow();
               if (row != null) {
                  this.chunks.keep(placeX, placeZ, row);
               }
            }
         }
      }

      world.putWaiting();
   }

   /** All chunks that growInOrder has room for, to a side: four around the two of the list, and one more at each end where nothing grows. */
   private static final int CHUNKS = 2 + 2 * (LIST + AROUND) / 16;
   private static final boolean[] NEEDED = needed();

   /** Which of them come before one of the four in the middle, or are one. It is the same for all lists, because each begins with an even chunk. */
   private static boolean[] needed() {
      boolean[] needed = new boolean[CHUNKS * CHUNKS];

      for (int own = 0; own < 4; own++) {
         boolean[] planted = FixedTrees.planted(own / 2, own % 2, 0);
         int wide = 2 * FixedTrees.REACH + 3;

         for (int i = 0; i < planted.length; i++) {
            if (planted[i]) {
               int x = own / 2 + i / wide - wide / 2 + (LIST + AROUND) / 16;
               int z = own % 2 + i % wide - wide / 2 + (LIST + AROUND) / 16;
               needed[x * CHUNKS + z] = true;
            }
         }
      }

      return needed;
   }

   private void growShared(LandTile tile) {
      int wide = lists(tile);
      int firstX = firstList(tile.x);
      int firstZ = firstList(tile.z);
      PlantWorld world = this.worlds.get();
      world.reset(tile.x - AROUND, tile.z - AROUND, tile.step * 32 + 2 * AROUND);
      cover(world, tile, new Neighbors.Land[]{null, null, null, null, Neighbors.Land.of(tile), null, null, null, null});
      coverAround(world, tile, tile.around, wide);
      this.buildings.build(world, tile.buildings, tile.isEarly);
      this.growSmall(world, tile, this.earlyByBiome);
      world.startPlanting(tile.around);

      for (int rank = 0; rank < 4; rank++) {
         for (int i = 0; i < tile.around.length; i++) {
            if (tile.around[i] != null && Groves.rank(firstX + i / wide, firstZ + i % wide) == rank) {
               boolean own = i / wide > 0 && i % wide > 0 && i / wide < wide - 1 && i % wide < wide - 1;
               world.plant(tile.around[i], own, MOST_UP * tile.step, this.isGamesEnd ? Thinning.of(tile.around[i], tile.level) : null);
            }
         }
      }

      tile.around = null;
      this.growSmall(world, tile, this.lateByBiome);
      this.harvest(world, tile, AROUND);
      this.raise(tile, tile.blocks.margin);
   }

   /** The real height of the land around the piece. All pieces must see the same tree stand below the same crown. */
   private static void coverAround(PlantWorld world, LandTile tile, Groves.Grove[] lists, int listsWide) {
      int size = world.size();
      int level = tile.level;
      int wide = tile.step * 32;
      // Coarse columns from one before the edge to one after it, those between blocks at the edge.
      int cellsAround = (AROUND >> level) + 1;
      int cells = 32 + 2 * cellsAround;
      short[] heights = new short[cells * cells];
      Arrays.fill(heights, Short.MAX_VALUE);

      for (int x = 0; x < size; x++) {
         int blockX = x - AROUND;
         boolean isBeside = blockX >= 0 && blockX < wide;

         for (int z = 0; z < size; z++) {
            if (isBeside && z == AROUND) {
               z += wide;
            }

            int blockZ = z - AROUND;
            int columnX = blockX >> level;
            int columnZ = blockZ >> level;
            int own = (columnX + cellsAround) * cells + columnZ + cellsAround;
            int ground = height(heights, own, tile, lists, listsWide, columnX, columnZ);
            if (level > 0) {
               int firstX = before(blockX, level);
               int firstZ = before(blockZ, level);
               int first = (firstX + cellsAround) * cells + firstZ + cellsAround;
               ground = between(
                  ground,
                  height(heights, first, tile, lists, listsWide, firstX, firstZ),
                  height(heights, first + cells, tile, lists, listsWide, firstX + 1, firstZ),
                  height(heights, first + 1, tile, lists, listsWide, firstX, firstZ + 1),
                  height(heights, first + cells + 1, tile, lists, listsWide, firstX + 1, firstZ + 1),
                  level,
                  past(blockX, level),
                  past(blockZ, level)
               );
            }

            LandBlocks blocks = tile.blocks;
            int water;
            if (isKnown(blocks, columnX, columnZ)) {
               water = blocks.top(blocks.water, blocks.index(columnX, columnZ));
            } else {
               Groves.Grove grove = list(lists, listsWide, blockX, blockZ);
               water = grove == null || grove.water() == null ? -32768 : grove.water()[LandTile.index(blockX & LIST - 1, blockZ & LIST - 1)];
            }

            int to = x * size + z;
            world.ground[to] = (short)ground;
            world.surface[to] = (short)Math.max(ground, water);
         }
      }
   }

   private static boolean isKnown(@Nullable LandBlocks blocks, int x, int z) {
      return blocks != null && Math.min(x, z) >= -blocks.margin && Math.max(x, z) < 32 + blocks.margin;
   }

   private static Groves.@Nullable Grove list(Groves.Grove[] lists, int listsWide, int x, int z) {
      return lists[(Math.floorDiv(x, LIST) + 1) * listsWide + Math.floorDiv(z, LIST) + 1];
   }

   /**
    * The height of one coarse column. Beyond the blocks of this piece it comes from the ground of a list, by the same rule as in LandLattice.isMostlySolid, so that
    * the piece over there, which has the blocks, finds the same one. Without a list no tree stands there either, so nobody asks.
    */
   private static int height(short[] heights, int at, LandTile tile, Groves.Grove[] lists, int listsWide, int x, int z) {
      int known = heights[at];
      if (known != Short.MAX_VALUE) {
         return known;
      }

      LandBlocks blocks = tile.blocks;
      int height = -32768;
      if (isKnown(blocks, x, z)) {
         height = blocks.top(blocks.solid, blocks.index(x, z));
      } else {
         int step = tile.step;
         Groves.Grove grove = list(lists, listsWide, x * step, z * step);
         if (grove != null) {
            short[] all = new short[step * step];

            for (int i = 0; i < all.length; i++) {
               all[i] = grove.ground()[LandTile.index((x * step & LIST - 1) + i / step, (z * step & LIST - 1) + i % step)];
            }

            Arrays.sort(all);
            height = all[all.length - Math.max(1, all.length / 2)];
         }
      }

      heights[at] = (short)height;
      return height;
   }

   /** The last column whose middle isn't after this block. */
   private static int before(int block, int level) {
      return 2 * block + 1 - (1 << level) >> level + 1;
   }

   /** How far behind that middle the block is, in halves of a block. */
   private static int past(int block, int level) {
      return 2 * block + 1 - (1 << level) & (2 << level) - 1;
   }

   /** The ground of a block between coarse columns. Each has the height of the middle of its blocks, so that is where it counts in full. */
   private static int between(int own, int first, int nextX, int nextZ, int both, int level, int pastX, int pastZ) {
      if (first == nextX && first == nextZ && first == both) {
         return first;
      }

      if (own == -32768 || first == -32768 || nextX == -32768 || nextZ == -32768 || both == -32768) {
         return own;
      }

      int apart = 2 << level;
      int sum = (first * (apart - pastX) + nextX * pastX) * (apart - pastZ) + (nextZ * (apart - pastX) + both * pastX) * pastZ;
      return Math.floorDiv(sum + apart * apart / 2, apart * apart);
   }

   public String report() {
      return (SHARED ? "; %s, ground for them %.1f MB".formatted(this.groves.report(), this.floors.bytes() / 1048576.0) + (FixedTrees.isActive() ? ", " + this.chunks.report() : "") : "") + this.buildings.report() + (LandBuildings.EXACT ? ", waited %.1f s for lists".formatted(this.groves.waitedNanos() / 1.0E9) : "");
   }

   /** How many bytes the kept trees take. */
   public long treeBytes() {
      return this.groves.bytes() + this.floors.bytes() + this.chunks.bytes();
   }

   public void grow(LandTile tile) {
      if (tile.around != null) {
         this.growShared(tile);
      } else if (tile.withoutTrees && (tile.quick || tile.level > LAST_REAL)) {
         this.raiseCoarse(tile);
      } else if (tile.level <= 2 && !tile.quick) {
         PlantWorld world = this.worlds.get();
         int around = tile.level < 2 ? 16 : 0;
         world.reset(tile.x - around, tile.z - around, tile.step * 32 + 2 * around);
         cover(
            world,
            tile,
            around == 0 ? new Neighbors.Land[]{null, null, null, null, Neighbors.Land.of(tile), null, null, null, null} : this.neighbors.around(tile)
         );
         this.buildings.build(world, tile.buildings, tile.isEarly);
         if (!tile.withoutTrees) {
            this.growAll(world);
         }

         this.growSmall(world, tile, this.lateByBiome);
         this.harvest(world, tile, around);
         this.raise(tile, Math.min(tile.blocks.margin, around / tile.step));
      } else {
         this.guess(tile);
         this.raiseCoarse(tile);
      }
   }

   /** Buildings on columns that are wider than their rooms: a column is as high as what stands on it, where that is enough of it. */
   private void raiseCoarse(LandTile tile) {
      if (tile.level <= LAST_REAL || tile.buildings == null || tile.buildings.isEmpty()) {
         return;
      }

      int step = tile.step;
      int wide = LandTile.WIDE * step;
      int minX = tile.x - step;
      int minZ = tile.z - step;
      short[] tops = new short[wide * wide];
      short[] bottoms = new short[wide * wide];
      BlockState[] blocks = new BlockState[wide * wide];
      Arrays.fill(tops, (short)LandTile.NONE);
      Arrays.fill(bottoms, Short.MAX_VALUE);

      for (Blueprint building : tile.buildings) {
         building.each(minX, minZ, minX + wide - 1, minZ + wide - 1, (x, y, z, block) -> {
            int i = (x - minX) * wide + z - minZ;
            if (this.form(block) == LandPlants.Form.SOLID) {
               bottoms[i] = (short)Math.min(bottoms[i], y);
               if (y >= tops[i]) {
                  tops[i] = (short)y;
                  blocks[i] = block;
               }
            }
         });
      }

      Map<BlockState, Integer> counts = new IdentityHashMap<>();

      for (int i = 0; i < tile.ground.length; i++) {
         int surface = Math.max(tile.ground[i], tile.water[i]);
         int from = i / LandTile.WIDE * step * wide + i % LandTile.WIDE * step;
         int count = 0;
         int sum = 0;
         int bottom = Short.MAX_VALUE;
         BlockState most = null;
         counts.clear();

         for (int k = 0; k < step * step; k++) {
            int at = from + k / step * wide + k % step;
            // Paths and fields are no higher than the ground.
            if (blocks[at] != null && tops[at] > surface + 1) {
               count++;
               sum += tops[at];
               bottom = Math.min(bottom, bottoms[at]);
               int same = counts.merge(blocks[at], 1, Integer::sum);
               most = most == null || same > counts.get(most) ? blocks[at] : most;
            }
         }

         if (count >= COARSE_SHARE * step * step && surface != LandTile.NONE) {
            tile.crown[i] = (short)Math.round((float)sum / count);
            // A ship or a bridge of the End hangs in the air. What nearly reaches the ground stands on it.
            tile.under[i] = (short)(tile.isOpen && bottom > surface + step ? Math.min(bottom, tile.crown[i]) : surface + 1);
            tile.leaves[i] = most;
            tile.cover[i] = 1.0F;
            tile.trunk[i] = null;
            tile.snowyCrown[i] = tile.snow[i];
            if (tile.canopy != null) {
               tile.canopy[i] = null;
            }
         }
      }
   }

   private static void cover(PlantWorld world, LandTile tile, Neighbors.@Nullable Land[] around) {
      int size = world.size();
      int step = tile.step;
      int level = tile.level;
      int wide = step * 32;
      int own = tile.x - world.minX();
      {
         Neighbors.Land land = around[4];
         short[] heights = land.ground();
         short[] waters = land.water();
         BlockState[] tops = land.top();
         int[] belows = land.below();
         Holder<Biome>[] biomes = land.biome();
         BlockState stone = Blocks.STONE.defaultBlockState();

         for (int x = 0; x < wide; x++) {
            int columnX = x >> level;
            int partX = x & step - 1;
            int beforeX = before(x, level);
            int pastX = past(x, level);
            int rowBase = (own + x) * size + own;

            for (int z = 0; z < wide; z++) {
               int columnZ = z >> level;
               int i = LandTile.index(columnX, columnZ);
               int ground = heights[i];
               if (level > 0) {
                  int first = LandTile.index(beforeX, before(z, level));
                  ground = between(ground, heights[first], heights[first + 34], heights[first + 1], heights[first + 35], level, pastX, past(z, level));
               }

               int to = rowBase + z;
               world.ground[to] = (short)ground;
               world.surface[to] = (short)Math.max(ground, waters[i]);
            }

            // Only the height changes from block to block, everything else is the same in all of a column.
            if (partX > 0) {
               System.arraycopy(world.soil, rowBase - size, world.soil, rowBase, wide);
               System.arraycopy(world.below, rowBase - size, world.below, rowBase, wide);
               System.arraycopy(world.biomes, rowBase - size, world.biomes, rowBase, wide);
            } else {
               for (int columnZ = 0; columnZ < 32; columnZ++) {
                  int i = LandTile.index(columnX, columnZ);
                  int to = rowBase + (columnZ << level);
                  Arrays.fill(world.soil, to, to + step, tops[i] == null ? stone : tops[i]);
                  Arrays.fill(world.below, to, to + step, belows[i]);
                  Arrays.fill(world.biomes, to, to + step, biomes[i]);
               }
            }
         }
      }

      if (own > 0) {
         boolean isAlone = true;

         for (int i = 0; i < 9; i++) {
            isAlone &= i == 4 || around[i] == null;
         }

         for (int x = 0; x < size; x++) {
            int blockX = world.minX() + x - tile.x;
            int sideX = Math.floorDiv(blockX, wide);
            // Beyond its last column the land goes on as it ends.
            if (isAlone && x > 0 && (blockX <= -step || blockX >= wide + step)) {
               System.arraycopy(world.ground, (x - 1) * size, world.ground, x * size, size);
               System.arraycopy(world.surface, (x - 1) * size, world.surface, x * size, size);
               System.arraycopy(world.soil, (x - 1) * size, world.soil, x * size, size);
               System.arraycopy(world.below, (x - 1) * size, world.below, x * size, size);
               System.arraycopy(world.biomes, (x - 1) * size, world.biomes, x * size, size);
               continue;
            }

            for (int z = 0; z < size; z++) {
               if (sideX == 0 && z == own) {
                  z += wide;
               }

               int blockZ = world.minZ() + z - tile.z;
               int sideZ = Math.floorDiv(blockZ, wide);
               Neighbors.Land land = around[(sideX + 1) * 3 + sideZ + 1];
               int landX = blockX - sideX * wide;
               int landZ = blockZ - sideZ * wide;
               if (land == null) {
                  land = around[4];
                  landX = Math.clamp(blockX, -step, wide + step - 1);
                  landZ = Math.clamp(blockZ, -step, wide + step - 1);
               }

               int columnX = landX >> level;
               int columnZ = landZ >> level;
               int i = LandTile.index(columnX, columnZ);
               int to = x * size + z;
               short[] heights = land.ground();
               int ground = heights[i];
               int beforeX = before(landX, level);
               int beforeZ = before(landZ, level);
               if (level > 0 && Math.min(beforeX, beforeZ) >= -1 && Math.max(beforeX, beforeZ) < 32) {
                  int first = LandTile.index(beforeX, beforeZ);
                  ground = between(
                     ground, heights[first], heights[first + 34], heights[first + 1], heights[first + 35], level, past(landX, level), past(landZ, level)
                  );
               }

               world.ground[to] = (short)ground;
               world.surface[to] = (short)Math.max(ground, land.water()[i]);
               world.soil[to] = land.top()[i] == null ? Blocks.STONE.defaultBlockState() : land.top()[i];
               world.below[to] = land.below()[i];
               world.biomes[to] = land.biome()[i];
            }
         }
      }
   }

   private void growAll(PlantWorld world) {
      for (int chunkX = 0; chunkX < world.size(); chunkX += 16) {
         for (int chunkZ = 0; chunkZ < world.size(); chunkZ += 16) {
            this.growChunk(world, chunkX, chunkZ, this.plants, this.byBiome);
         }
      }
   }

   /** The game starts with new random numbers for each kind of plant in each chunk. So these stand in the same places, whatever grew before them. */
   private void growSmall(PlantWorld world, LandTile tile, Map<Biome, BitSet> byBiome) {
      // With fixed trees they are in the lists.
      if (tile.planted && tile.level == 0 && this.all == null) {
         for (int chunkX = 0; chunkX < world.size(); chunkX += 16) {
            for (int chunkZ = 0; chunkZ < world.size(); chunkZ += 16) {
               this.growChunk(world, chunkX, chunkZ, this.small, byBiome);
            }
         }
      }
   }

   private void growChunk(PlantWorld world, int chunkX, int chunkZ, LandPlants.Plant[] kinds, Map<Biome, BitSet> byBiome) {
      // A new one for each chunk, as in the game: it keeps half a pair of Gaussian numbers when it gets a new seed.
      WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(0L));
      BitSet here = world.growHere;
      int size = world.size();
      here.clear();
      Biome last = null;

      for (int x = Math.max(chunkX - 2, 2); x < Math.min(chunkX + 20, size); x += 4) {
         for (int z = Math.max(chunkZ - 2, 2); z < Math.min(chunkZ + 20, size); z += 4) {
            Biome biome = world.biomes[x * size + z].value();
            if (biome != last) {
               last = biome;
               BitSet plants = byBiome.get(biome);
               if (plants != null) {
                  here.or(plants);
               }
            }
         }
      }

      if (world.isSample()) {
         here.andNot(this.rocks);
      }

      if (!here.isEmpty()) {
         FeaturePlacer placer = new FeaturePlacer(world, this.generator);
         BlockPos origin = new BlockPos(world.minX() + chunkX, this.level.getMinY(), world.minZ() + chunkZ);
         long seed = random.setDecorationSeed(this.level.getSeed(), origin.getX(), origin.getZ());
         world.startRandom(origin.getX(), origin.getZ());

         for (int i = here.nextSetBit(0); i >= 0; i = here.nextSetBit(i + 1)) {
            LandPlants.Plant plant = kinds[i];
            if (this.stuck.contains(plant.feature) || plant.isRare && world.isSample()) {
               continue;
            }

            random.setFeatureSeed(seed, plant.index, plant.step);
            world.nextPlant(plant.isTree);
            // Not a tree that a data pack puts into the last step.
            boolean isHidden = !plant.isTree && (plant.step == Decoration.TOP_LAYER_MODIFICATION.ordinal() || plant.step == Decoration.UNDERGROUND_ORES.ordinal() && isEarth(plant.feature));
            // Snow is only there for the next chunk, and lumps of dirt for the trees. Far land draws none of this.
            boolean wasRecording = isHidden && world.stopRecord();

            world.setGrowing(plant.feature);

            try {
               placer.placeWithBiomeCheck(plant.feature, random, origin);
            } catch (RuntimeException | LinkageError e) {
               this.complain(plant.feature, e);
               placer = new FeaturePlacer(world, this.generator);
            }

            if (isHidden) {
               world.goOnRecording(wasRecording);
            }
         }

         world.setGrowing(null);
      }
   }

   /** True while this thread only waits for trees that another one grows. */
   public boolean isWaiting(Thread thread) {
      return this.groves.isWaiting(thread);
   }

   /** This thread doesn't come back: others may do what it was at, without the plant that it hangs in. Gives the name of that plant, or null if it was none. */
   public @Nullable String leave(Thread thread) {
      PlantWorld world = this.worldOf.remove(thread);
      PlacedFeature feature = world == null ? null : world.growing();
      if (feature != null) {
         this.stuck.add(feature);
      }

      this.groves.leave(thread);
      if (feature == null) {
         return null;
      }

      Identifier name = this.level.registryAccess().lookupOrThrow(Registries.PLACED_FEATURE).getKey(feature);
      return name == null ? feature.toString() : name.toString();
   }

   private void complain(PlacedFeature feature, Throwable e) {
      if (this.failed.add(feature)) {
         Uranium.LOGGER
            .error(
               "Could not let {} grow on distant land. It may be missing there",
               this.level.registryAccess().lookupOrThrow(Registries.PLACED_FEATURE).getKey(feature),
               e
            );
      }
   }

   private boolean isCold(Holder<Biome> biome, int x, int y, int z) {
      return Snow.falls(biome.value(), new BlockPos(x, y, z), this.sea);
   }

   private LandPlants.Form form(BlockState block) {
      return this.forms.computeIfAbsent(block, any -> {
         if (block.is(BlockTags.LEAVES) || isStem(block) || isFlower(block) || block.getBlock() instanceof HugeMushroomBlock) {
            return LandPlants.Form.PLANT;
         } else if (!(block.getBlock() instanceof LiquidBlock) && !(block.getBlock() instanceof IronBarsBlock) && !(block.getBlock() instanceof DoorBlock)) {
            return isLarge(block) ? LandPlants.Form.SOLID : (Hangings.ON && Hangings.is(block) ? LandPlants.Form.HANGING : LandPlants.Form.NOTHING);
         } else {
            return LandPlants.Form.SOLID;
         }
      });
   }

   /** What carries the crown of a tree. Chorus plants of the End are trees without leaves: their branches are stems, and flowers stand at the ends. */
   static boolean isStem(BlockState block) {
      return block.is(BlockTags.LOGS) || CHORUS && block.is(Blocks.CHORUS_PLANT);
   }

   /** Whether the plants of the End are shown in this world, on explored land too. */
   public static boolean hasChorus(ChunkGenerator generator) {
      return CHORUS && OuterIslands.isGames(generator);
   }

   static boolean isChorus(@Nullable BlockState block) {
      return block != null && (block.is(Blocks.CHORUS_PLANT) || block.is(Blocks.CHORUS_FLOWER));
   }

   static boolean isFlower(BlockState block) {
      return CHORUS && block.is(Blocks.CHORUS_FLOWER);
   }

   static boolean isLarge(BlockState block) {
      if (block.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty() && !block.is(Blocks.POWDER_SNOW)) {
         return false;
      }

      double volume = 0.0;

      for (AABB box : block.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
         volume += box.getXsize() * box.getYsize() * box.getZsize();
      }

      return volume >= 0.35;
   }

   /** The game makes beds of sand and clay before its plants. Here they can come from the lists of trees, after the plants that stood there. */
   private boolean isBarren(PlantWorld world, int column, int surface) {
      if (world.kind(column, surface) <= 1) {
         return false;
      }

      BlockPos foot = new BlockPos(world.minX() + column / world.size(), surface + 1, world.minZ() + column % world.size());
      BlockState plant = world.getBlockState(foot);
      return Sprouts.shape(plant) == Sprouts.CROSS && !plant.canSurvive(world, foot);
   }

   private void harvest(PlantWorld world, LandTile tile, int around) {
      tile.lamps = Lamps.find(world, around);
      LandBlocks blocks = tile.blocks;
      int step = tile.step;
      int margin = Math.min(blocks.margin, around / step);
      int needed = needed(step);
      int tall = 76;
      int kindCount = world.kindCount();
      int[] kinds = world.harvestKinds;
      Arrays.fill(kinds, 0, kindCount, 0);
      LandPlants.Form[] kindForms = new LandPlants.Form[kindCount];
      boolean[] kindIsLog = new boolean[kindCount];

      for (int k = 2; k < kindCount; k++) {
         BlockState state = world.block(k);
         boolean isShape = step == 1 && Shapes.is(state);
         tile.isPlain |= isShape && !tile.shaped;
         LandPlants.Form f = isShape && tile.shaped ? LandPlants.Form.SHAPED : tile.planted && step == 1 && Sprouts.is(state) ? LandPlants.Form.HANGING : this.form(state);
         if (Sprouts.ON && step == 1 && f == LandPlants.Form.NOTHING && Sprouts.isBamboo(state)) {
            // Without small plants its leaves are whole blocks. They still stand on their stalk.
            f = LandPlants.Form.HANGING;
         }

         kindForms[k] = f;
         kindIsLog[k] = f == LandPlants.Form.PLANT && isStem(state);
      }

      byte[] solid = world.harvestSolid;
      byte[] plants = world.harvestPlants;
      byte[] logs = world.harvestLogs;
      byte[] holes = world.harvestHoles;
      int[] solidKind = world.harvestSolidKind;
      int[] plantKind = world.harvestPlantKind;
      int worldSize = world.size();

      for (int x = -margin; x < 32 + margin; x++) {
         for (int z = -margin; z < 32 + margin; z++) {
            int first = (around + x * step) * worldSize + around + z * step;
            int low = Integer.MAX_VALUE;
            int high = Integer.MIN_VALUE;

            for (int dx = 0; dx < step; dx++) {
               for (int dz = 0; dz < step; dz++) {
                  int from = first + dx * worldSize + dz;
                  low = Math.min(low, world.lowestChange(from));
                  high = Math.max(high, world.highestChange(from));
               }
            }

            if (low <= high) {
               int column = blocks.index(x, z);
               int surface = Math.max(blocks.top(blocks.solid, column), blocks.top(blocks.water, column));
               blocks.startColumn(column, surface);
               int base = surface - 12 + 1;
               low = Math.max(low, base);
               high = Math.min(high, base + tall - 1);
               BlockState trunk = null;
               int trunkTop = Integer.MIN_VALUE;

               for (int dx = 0; dx < step; dx++) {
                  for (int dz = 0; dz < step; dz++) {
                     int from = first + dx * worldSize + dz;
                     int yFrom = Math.max(low, world.lowestChange(from));
                     int yTo = Math.min(high, world.highestChange(from));
                     boolean isBarren = tile.planted && step == 1 && this.isBarren(world, from, surface);

                     for (int y = yFrom; y <= yTo; y++) {
                        int kind = world.kind(from, y);
                        if (kind != 0) {
                           if (kind == 1) {
                              holes[y - base]++;
                           } else {
                              LandPlants.Form form = kindForms[kind];
                              if (form == LandPlants.Form.SHAPED) {
                                 blocks.putShaped(column, y, world.block(kind));
                                 continue;
                              }

                              if (form == LandPlants.Form.SOLID) {
                                 solid[y - base]++;
                                 solidKind[y - base] = kind;
                              } else if (form == LandPlants.Form.PLANT) {
                                 int at = y - base;
                                 plants[at]++;
                                 boolean isLog = kindIsLog[kind];
                                 if (isLog) {
                                    logs[at]++;
                                    if (y > surface) {
                                       trunk = upright(world.block(kind));
                                    }

                                    trunkTop = Math.max(trunkTop, y);
                                 }

                                 plantKind[at] = plants[at] > 1 && isLog ? plantKind[at] : kind;
                              } else if (form == LandPlants.Form.HANGING && step == 1 && y > surface && x >= 0 && z >= 0 && x < 32 && z < 32
                                 && !(isBarren && Sprouts.shape(world.block(kind)) == Sprouts.CROSS)) {
                                 boolean hangs = Hangings.is(world.block(kind));
                                 if (tile.hung || !hangs) {
                                    tile.hasHung |= hangs;
                                    blocks.hang(x, z, y, world.block(kind));
                                 } else {
                                    tile.isBare = true;
                                 }
                              }
                           }
                        }
                     }
                  }
               }

               int highest = Integer.MIN_VALUE;
               int highestKind = 0;
               int least = needed;
               if (step > 1 && trunk != null) {
                  int most = 0;

                  for (int y = trunkTop; y <= high; y++) {
                     most = Math.max(most, solid[y - base] + plants[y - base]);
                  }

                  // A small tree whose crown fills no cell to a half would be a bare trunk.
                  least = Math.min(needed, Math.max(needed / 2, most));
               }

               if (step > 1 && trunk != null) {
                  // Not inside of the ground: on a slope the leaves of lower trees are there.
                  closeCrown(solid, plants, logs, plantKind, Math.max(low, surface + 1) - base, high - base, trunkTop - base, needed, least);
               }

               for (int y = low; y <= high; y++) {
                  int at = y - base;
                  if (solid[at] + plants[at] >= (y >= trunkTop ? least : needed)) {
                     boolean plant = plants[at] > solid[at];
                     int kind = plant ? plantKind[at] : solidKind[at];
                     if (kinds[kind] == 0) {
                        kinds[kind] = blocks.kindOf(step > 1 ? outside(world.block(kind)) : world.block(kind));
                     }

                     blocks.put(column, y, kinds[kind], plant);
                     tile.hasTrees |= plant;
                     highest = y;
                     highestKind = kind;
                  } else if (holes[at] >= needed) {
                     blocks.dig(column, y);
                  }

                  solid[at] = 0;
                  plants[at] = 0;
                  logs[at] = 0;
                  holes[at] = 0;
               }

               if (step > 1 && trunk != null) {
                  blocks.trunk[column] = trunk;
                  blocks.trunkTop[column] = (short)(trunkTop + 1);
                  blocks.trunkBottom[column] = (short)(surface + 1);
               }

               if (highest != Integer.MIN_VALUE && x >= -1 && z >= -1 && x <= 32 && z <= 32) {
                  int i = LandTile.index(x, z);
                  tile.snowyCrown[i] = this.isCold(tile.biome[i], tile.blockX(x), highest + 1, tile.blockZ(z)) && (!LandBuildings.EXACT || holdsSnow(world.block(highestKind)));
               }
            }
         }
      }
   }

   /**
    * Each height of a cell on its own would leave a spruce with only its widest rings, on a bare trunk. So around a trunk all layers with leaves are closed, also where fewer of them are
    * than half a cell. Clear air stays, as below a high crown or between two trees above each other. Cells without a trunk stay as they are, or forests would be thicker from the side
    * than they are.
    */
   private static void closeCrown(byte[] solid, byte[] plants, byte[] logs, int[] plantKind, int low, int high, int trunkTop, int needed, int least) {
      boolean isOpen = false;
      int last = -1;

      for (int at = high; at >= low; at--) {
         int leaves = plants[at] - logs[at];
         // Single blocks between the leaves are often plants that only the piece itself has, not its neighbor. The crown would end at the border.
         if (solid[at] >= needed) {
            isOpen = false;
            last = -1;
         } else if (leaves <= 0) {
            isOpen &= last == at + 1;
         } else {
            // One layer above the trunk is its tip. All of them would make the tree higher than it is, as the columns are so wide.
            boolean isAround = 4 * leaves >= needed && (logs[at] > 0 || at == trunkTop + 1 && leaves > 1);
            isOpen |= isAround || plants[at] >= (at >= trunkTop ? least : needed);
            if (isOpen) {
               if (last == at + 2 && logs[at + 1] > 0) {
                  // Between two rings the trunk alone shows, one block high.
                  plants[at + 1] = (byte)needed;
                  logs[at + 1] = 0;
                  plantKind[at + 1] = plantKind[at];
               }

               plants[at] = (byte)Math.max(plants[at], needed);
               last = at;
            }
         }
      }
   }

   /** The rule of the game's snow, without which the paths of a village would be white. */
   private static boolean holdsSnow(BlockState block) {
      return !block.is(BlockTags.CANNOT_SUPPORT_SNOW_LAYER)
         && (block.is(BlockTags.SUPPORT_OVERRIDE_SNOW_LAYER) || Block.isFaceFull(block.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), Direction.UP));
   }

   /** What stands further above or below the surface than a PlantWorld reaches: towers in the End, ships and temples at the bottom of the sea. */
   private void raise(LandTile tile, int margin) {
      if (tile.buildings == null || tile.buildings.isEmpty()) {
         return;
      }

      LandBlocks blocks = tile.blocks;
      int step = tile.step;
      int needed = needed(step);
      // For each cell how many blocks of a building are in it, how many the building takes away, and which block it was last.
      Int2ObjectOpenHashMap<BlockState> cells = new Int2ObjectOpenHashMap<>();
      Int2IntOpenHashMap counts = new Int2IntOpenHashMap();
      int around = margin * step;
      boolean[] seen = new boolean[blocks.wide * blocks.wide];

      for (Blueprint building : tile.buildings) {
         building.each(tile.x - around, tile.z - around, tile.x + 32 * step + around - 1, tile.z + 32 * step + around - 1, (x, y, z, block) -> {
            int column = blocks.index(Math.floorDiv(x - tile.x, step), Math.floorDiv(z - tile.z, step));
            if (!block.isAir()) {
               blocks.markBuilding(column);
            }

            if (!seen[column] && !block.isAir() && y < blocks.top(blocks.water, column)) {
               seen[column] = true;
               blocks.lookInto(column);
            }

            if (step == 1 && block.is(Blocks.WATER) && y < blocks.top(blocks.water, column)) {
               blocks.joinSea(column, y);
               return;
            }

            if (!blocks.isNear(column, y)) {
               if (step == 1 && Shapes.is(block)) {
                  if (tile.shaped) {
                     blocks.putShaped(column, y, block);
                     return;
                  }

                  tile.isPlain = true;
               }

               LandPlants.Form form = block.isAir() ? null : this.form(block);
               if (form == null) {
                  counts.addTo(blocks.cell(column, y), 1 << 16);
               } else if (form == LandPlants.Form.SOLID || form == LandPlants.Form.PLANT) {
                  counts.addTo(blocks.cell(column, y), 1);
                  cells.put(blocks.cell(column, y), block);
               }
            }
         });
      }

      for (var cell : counts.int2IntEntrySet()) {
         int column = blocks.column(cell.getIntKey());
         int y = blocks.y(cell.getIntKey());
         if ((cell.getIntValue() & 65535) >= needed) {
            blocks.putFar(column, y, blocks.kindOf(cells.get(cell.getIntKey())));
         } else if (cell.getIntValue() >>> 16 >= needed) {
            blocks.dig(column, y);
         }
      }
   }

   static float visibleCover(int step) {
      return step == 1 ? 0.0F : (step <= 4 ? 0.5F : 0.3F);
   }

   /** How many blocks of a cell of close land have to be there, so that all of it is. With less than a half, every crown would grow by nearly a cell on each side. */
   private static int needed(int step) {
      return Math.max(1, Math.round(visibleCover(step) * step * step));
   }

   private void guess(LandTile tile) {
      int round = Math.max(1, tile.step / 4);
      boolean close = tile.level <= 2;
      Canopy[] canopies = tile.canopy = !close && tile.calm ? new Canopy[1156] : null;
      Holder<Biome> lastBiome = null;
      BlockState lastSoil = null;
      int lastDepth = -1;
      LandPlants.Sample lastSample = null;
      Biome lastEmptyBiome = null;
      LandPlants.Sample[] samples = close ? new LandPlants.Sample[1156] : null;
      List<LandPlants.Sample> kinds = new ArrayList<>();

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            BlockState soil = tile.top[i];
            Holder<Biome> biomeHolder = tile.biome[i];
            Biome biome = biomeHolder.value();
            if (soil != null && biome != lastEmptyBiome) {
               int depth = tile.water[i] == -32768 ? 0 : Math.max(0, tile.water[i] - tile.ground[i]);
               int depthKey = depth > 2 ? 20 : depth;
               LandPlants.Sample sample;
               if (biomeHolder == lastBiome && soil == lastSoil && depthKey == lastDepth) {
                  sample = lastSample;
               } else {
                  BitSet plants = this.byBiome.get(biome);
                  if (plants == null || plants.isEmpty()) {
                     lastEmptyBiome = biome;
                     continue;
                  }

                  LandPlants.Sample[] levels = this.samples.computeIfAbsent(new LandPlants.Place(biomeHolder, soil, depthKey), this::sample);
                  sample = levels[Math.min(tile.level, levels.length - 1)];
                  lastBiome = biomeHolder;
                  lastSoil = soil;
                  lastDepth = depthKey;
                  lastSample = sample;
               }

               if (canopies != null) {
                  canopies[i] = sample.canopy;
               }

               if (close) {
                  samples[i] = sample;
                  if (!kinds.contains(sample)) {
                     kinds.add(sample);
                  }
               }

               if (close) {
                  continue;
               }

               int luck = (tile.x / tile.step + x) * 739982445 ^ (tile.z / tile.step + z) * 695872825;
               luck ^= luck >>> 15;
               luck *= 1531715373;
               int cell = (luck >>> 16) % sample.height.length;
               if (sample.leaves[cell] != null) {
                  tile.leaves[i] = sample.leaves[cell];
                  tile.cover[i] = sample.cover[cell];
                  if (sample.cover[cell] >= 0.3F) {
                     int surface = Math.max(tile.ground[i], tile.water[i]);
                     int crown = surface + Math.max(1, Math.round((float)sample.height[cell] / round) * round);
                     tile.crown[i] = (short)crown;
                     tile.under[i] = (short)Math.min(crown, surface + 1);
                     tile.trunk[i] = sample.stem[cell];
                     tile.snowyCrown[i] = this.isCold(tile.biome[i], tile.blockX(x), crown + 1, tile.blockZ(z));
                  }
               }
            }
         }
      }

      if (!kinds.isEmpty()) {
         this.guessTrees(tile, samples, kinds);
      }
   }

   /**
    * Trees out of the samples, each one whole or not at all: it stands on the ground of its foot, and only where the game would let it grow, see GuessedTree.hasRoom. Pieces side by
    * side have to agree on a tree that reaches over their border, but none knows the ground of the other beyond the first column. So such a tree is as high as the
    * land at the border, which both know, and its trunk is as long as it takes.
    */
   private void guessTrees(LandTile tile, LandPlants.Sample[] samples, List<LandPlants.Sample> kinds) {
      int wide = SAMPLE >> tile.level;
      int reach = 1;

      for (LandPlants.Sample sample : kinds) {
         reach = Math.max(reach, sample.reach);
      }

      int columnX = tile.x / tile.step;
      int columnZ = tile.z / tile.step;

      for (int squareX = Math.floorDiv(columnX - 1 - reach, wide); squareX * wide <= columnX + LandTile.SIZE + reach; squareX++) {
         for (int squareZ = Math.floorDiv(columnZ - 1 - reach, wide); squareZ * wide <= columnZ + LandTile.SIZE + reach; squareZ++) {
            Turn turn = Turn.of(squareX, squareZ, tile.level);

            for (LandPlants.Sample sample : kinds) {
               Standing[] standing = new Standing[sample.standing];
               boolean isRefused = false;

               for (GuessedTree tree : sample.trees) {
                  Standing here = this.stand(tile, samples, sample, tree, turn, squareX * wide - columnX, squareZ * wide - columnZ);
                  if (tree.number < 0) {
                     if (here != null && here.grows) {
                        plant(tile, tree, turn, here.footX, here.footZ, here.ground);
                     }

                     continue;
                  }

                  standing[tree.number] = here;
                  isRefused |= here != null && !here.grows;
               }

               if (isRefused) {
                  // Where a tree has no room, the game's next try can have some, which would have found that tree in its way.
                  standing = Arrays.copyOf(standing, 2 * sample.standing);

                  for (GuessedTree tree : sample.reserve) {
                     Standing here = this.stand(tile, samples, sample, tree, turn, squareX * wide - columnX, squareZ * wide - columnZ);
                     standing[tree.number] = here;
                     if (here != null && here.grows) {
                        here.grows = here.isFree(tree, standing);
                     }
                  }

                  this.plantAll(tile, sample.reserve, standing, turn);
               }

               this.plantAll(tile, sample.trees, standing, turn);
            }
         }
      }

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            if (tile.crown[i] != LandTile.NONE) {
               tile.snowyCrown[i] = this.isCold(tile.biome[i], tile.blockX(x), tile.crown[i] + 1, tile.blockZ(z));
            }
         }
      }
   }

   private void plantAll(LandTile tile, GuessedTree[] trees, Standing[] standing, Turn turn) {
      for (GuessedTree tree : trees) {
         Standing here = tree.number < 0 ? null : standing[tree.number];
         if (here != null && here.grows) {
            plant(tile, tree, turn, here.footX, here.footZ, here.ground);
         }
      }
   }

   /** Where a tree of a sample stands in this piece and whether it can grow there. Null if nothing of it is in this piece. */
   private @Nullable Standing stand(LandTile tile, LandPlants.Sample[] samples, LandPlants.Sample sample, GuessedTree tree, Turn turn, int cornerX, int cornerZ) {
      int footX = cornerX + turn.footX(tree);
      int footZ = cornerZ + turn.footZ(tree);
      int borderX = border(footX, turn.x(tree.minX, tree.minZ), turn.x(tree.maxX, tree.maxZ));
      int borderZ = border(footZ, turn.z(tree.minX, tree.minZ), turn.z(tree.maxX, tree.maxZ));
      int anchorX = borderX == INSIDE ? footX : borderX;
      int anchorZ = borderZ == INSIDE ? footZ : borderZ;
      if (borderX == FAR || borderZ == FAR || anchorX < -1 || anchorZ < -1 || anchorX > LandTile.SIZE || anchorZ > LandTile.SIZE) {
         return null;
      }

      int anchor = LandTile.index(anchorX, anchorZ);
      int ground = Math.max(tile.ground[anchor], tile.water[anchor]);
      boolean grows = samples[anchor] == sample && ground != LandTile.NONE && tree.hasRoom(tile, anchorX, anchorZ, ground);
      // On a steep border the height there says little about the foot some blocks away, so the tree moves up to it.
      boolean isMoved = grows && (borderX != INSIDE || borderZ != INSIDE) && GuessedTree.isSteep(tile, anchorX, anchorZ, ground);
      return new Standing(isMoved ? anchorX : footX, isMoved ? anchorZ : footZ, ground, borderX, borderZ, grows);
   }

   private static final class Standing {
      final int footX;
      final int footZ;
      final int ground;
      final int borderX;
      final int borderZ;
      boolean grows;

      Standing(int footX, int footZ, int ground, int borderX, int borderZ, boolean grows) {
         this.footX = footX;
         this.footZ = footZ;
         this.ground = ground;
         this.borderX = borderX;
         this.borderZ = borderZ;
         this.grows = grows;
      }

      /** Whether the sky is open above its foot: the trees that cover it on flat land don't grow or end below it here. Only what every piece that shows this tree can tell. */
      boolean isFree(GuessedTree tree, Standing[] standing) {
         for (int i = 0; i < tree.below.length; i++) {
            Standing other = standing[tree.below[i]];
            if (other == null || other.grows && other.ground + tree.belowTop[i] > this.ground || this.borderX != INSIDE && this.borderX != other.borderX || this.borderZ != INSIDE && this.borderZ != other.borderZ) {
               return false;
            }
         }

         return true;
      }
   }

   private static final int FAR = Integer.MIN_VALUE;

   private static final int INSIDE = Integer.MAX_VALUE;

   /**
    * The column whose ground decides about a tree that reaches over the border of a piece, along one side of this one: the last one of the piece it stands in. INSIDE if only one piece
    * shows it, then that of its foot decides. FAR if nothing of it is here.
    */
   private static int border(int foot, int oneEnd, int otherEnd) {
      int low = foot + Math.min(oneEnd, otherEnd);
      int high = foot + Math.max(oneEnd, otherEnd);
      if (high < -1 || low > LandTile.SIZE) {
         return FAR;
      }

      int first = Math.floorDiv(foot, LandTile.SIZE) * LandTile.SIZE;
      int last = first + LandTile.SIZE - 1;
      boolean isLow = low <= first;
      boolean isHigh = high >= last;
      return isLow && (!isHigh || foot - first <= last - foot) ? first : isHigh ? last : INSIDE;
   }

   private static void plant(LandTile tile, GuessedTree tree, Turn turn, int footX, int footZ, int ground) {
      for (int cell = 0; cell < tree.cells; cell++) {
         int x = footX + turn.x(tree.x[cell], tree.z[cell]);
         int z = footZ + turn.z(tree.x[cell], tree.z[cell]);
         if (x < -1 || z < -1 || x > LandTile.SIZE || z > LandTile.SIZE) {
            continue;
         }

         int i = LandTile.index(x, z);
         int surface = Math.max(tile.ground[i], tile.water[i]);
         int crown = ground + tree.top[cell];
         if (surface == LandTile.NONE || tile.biome[i] == null || crown <= surface) {
            continue;
         }

         int under = Math.clamp(ground + tree.under[cell], surface + 1, crown);
         int before = tile.crown[i];
         if (before != LandTile.NONE) {
            // Two crowns above each other: what is between them is closed if it is little. Otherwise one sees the upper one.
            int gap = crown > before ? under - before : tile.under[i] - crown;
            under = gap <= GuessedTree.CLOSED ? Math.min(under, tile.under[i]) : crown > before ? under : tile.under[i];
         }

         tile.under[i] = (short)under;
         tile.trunk[i] = tree.stem[cell] == null ? tile.trunk[i] : tree.stem[cell];
         if (crown > before) {
            tile.crown[i] = (short)crown;
            tile.leaves[i] = tree.leaves[cell];
            tile.cover[i] = Math.max(tree.cover[cell], visibleCover(tile.step));
         }
      }
   }

   /**
    * One square of 64 blocks of a guessed forest: it shows the sample turned, mirrored and moved in a way of its own, or one would see rows of equal trees from afar. All in
    * columns, and the same trees for all levels.
    */
   private record Turn(int wide, int level, int luck) {
      static Turn of(int squareX, int squareZ, int level) {
         int luck = squareX * 739982445 ^ squareZ * 695872825;
         luck = (luck ^ luck >>> 15) * 1531715373;
         luck ^= luck >>> 13;
         return new Turn(SAMPLE >> level, level, luck);
      }

      private boolean isSwapped() {
         return (this.luck & 1) != 0;
      }

      private boolean isAcross() {
         return (this.luck & 2) != 0;
      }

      private boolean isAlong() {
         return (this.luck & 4) != 0;
      }

      /** Where the foot of a tree is in the square. The steps of moving are four blocks, because three levels show the same. */
      int footX(GuessedTree tree) {
         return this.isSwapped() ? this.along(tree.footZ) : this.across(tree.footX);
      }

      int footZ(GuessedTree tree) {
         return this.isSwapped() ? this.across(tree.footX) : this.along(tree.footZ);
      }

      private int across(int foot) {
         int at = foot - ((this.luck >>> 8 & 15) * 4 >> this.level) & this.wide - 1;
         return this.isAcross() ? this.wide - 1 - at : at;
      }

      private int along(int foot) {
         int at = foot - ((this.luck >>> 12 & 15) * 4 >> this.level) & this.wide - 1;
         return this.isAlong() ? this.wide - 1 - at : at;
      }

      /** How far away in the world something is that is so far away in the sample. */
      int x(int across, int along) {
         return this.isSwapped() ? (this.isAlong() ? -along : along) : (this.isAcross() ? -across : across);
      }

      int z(int across, int along) {
         return this.isSwapped() ? (this.isAcross() ? -across : across) : (this.isAlong() ? -along : along);
      }
   }

   /**
    * One block for several of a huge mushroom: its cap has skin on every side but the lower one. A single one of them only has it where the cap ends, and
    * which one of them a coarse column takes has nothing to do with that.
    */
   static @Nullable BlockState outside(@Nullable BlockState block) {
      return block == null || !(block.getBlock() instanceof HugeMushroomBlock) || block.is(Blocks.MUSHROOM_STEM)
         ? block
         : block.setValue(HugeMushroomBlock.UP, true)
            .setValue(HugeMushroomBlock.NORTH, true)
            .setValue(HugeMushroomBlock.EAST, true)
            .setValue(HugeMushroomBlock.SOUTH, true)
            .setValue(HugeMushroomBlock.WEST, true);
   }

   // One log stands for the whole trunk. A branch that lies on its side would show its rings all the way down.
   static BlockState upright(BlockState log) {
      return log.trySetValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS, net.minecraft.core.Direction.Axis.Y);
   }

   /**
    * What the side of such a forest is: how much of it each kind of leaves, how much the trunks, and which trunk is the most frequent. That is looked at and not
    * guessed: lines from all places and four directions go down through the sample, one block for two along, and the first side of a block that each of them meets
    * counts. What lies behind a crown isn't seen.
    */
   private Canopy withSides(Canopy canopy, PlantWorld world, int surface) {
      int tallest = 0;

      for (int column = 0; column < SAMPLE * SAMPLE; column++) {
         tallest = Math.max(tallest, world.highest(column) - surface);
      }

      if (tallest == 0) {
         return canopy;
      }

      // 0 for nothing, 1 for a trunk, 2 for crowns too rare for the canopy, and from 3 on its leaves.
      byte[] kinds = new byte[SAMPLE * SAMPLE * (tallest + 1)];
      BlockState lastBlock = null;
      byte lastKind = 0;
      Map<BlockState, Integer> trunks = Canopy.counts();

      for (int column = 0; column < SAMPLE * SAMPLE; column++) {
         for (int y = world.highest(column) - surface; y > 0; y--) {
            BlockState block = world.grown(column, surface + y);
            if (isStem(block) || block.is(Blocks.MUSHROOM_STEM)) {
               trunks.merge(upright(block), 1, Integer::sum);
               kinds[column * (tallest + 1) + y] = 1;
            } else if (!this.form(block).isThin()) {
               if (block != lastBlock) {
                  lastBlock = block;
                  lastKind = (byte)(3 + canopy.kind(outside(block)));
               }

               kinds[column * (tallest + 1) + y] = lastKind;
            }
         }
      }

      BlockState most = trunks.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
      int[] seen = new int[3 + canopy.leaves.length];

      // Every second place, like the black squares of a chessboard.
      for (int start = 0; start < 2 * SAMPLE * SAMPLE; start++) {
         int x = start * 2 / SAMPLE % SAMPLE;
         int z = start * 2 % SAMPLE + (x & 1);
         int way = start * 2 / (SAMPLE * SAMPLE);

         for (int down = 0; down < 2 * tallest; down++) {
            int column = x * SAMPLE + z;
            int y = tallest - down / 2;
            int kind = kinds[column * (tallest + 1) + y];
            if (kind != 0) {
               // The first block is one the line begins in.
               seen[kind] += down == 0 ? 0 : 1;
               break;
            }

            // Every second block along, it goes one down before the next one, and there it can meet the top of a block.
            if (down % 2 == 1 && y > 1 && kinds[column * (tallest + 1) + y - 1] != 0) {
               break;
            }

            x = x + (way == 0 ? 1 : way == 1 ? SAMPLE - 1 : 0) & SAMPLE - 1;
            z = z + (way == 2 ? 1 : way == 3 ? SAMPLE - 1 : 0) & SAMPLE - 1;
         }
      }

      int[] sides = Arrays.copyOfRange(seen, 3, seen.length);
      int crowns = Arrays.stream(sides).sum();
      return crowns == 0 ? canopy : canopy.seen(sides, most, (float)seen[1] / (seen[1] + seen[2] + crowns));
   }

   /** Lets a square of 64 blocks of such a landscape grow. Gives the height of its ground. */
   private int growSample(LandPlants.Place place) {
      PlantWorld world = this.worlds.get();
      world.reset(0, 0, SAMPLE);
      Arrays.fill(world.below, 0, 4096, 0);
      int surface = this.sea - 1 + (place.depth == 0 ? 10 : 0);
      Arrays.fill(world.surface, (short)surface);
      Arrays.fill(world.ground, (short)(surface - place.depth));
      Arrays.fill(world.soil, place.soil);
      Arrays.fill(world.biomes, place.biome);
      world.wrap();
      world.startRecord();
      this.growAll(world);
      return surface;
   }

   /**
    * Trees for the places of those that have no room on a slope: the game tries more often than trees grow, so on a slope others stand there instead. They are the trees of the same square, half of it
    * further along both sides, each one whose foot is below others there. To let another square grow for them took so long that pieces missing in the picture waited for it.
    */
   private void addReserve(List<LandPlants.Sample> levels, PlantWorld world, int[] treeOf, int surface) {
      int count = world.trees();
      // For each tree those above the place it would stand at, and how high they are there.
      int[][] below = new int[count][];
      int[][] belowTop = new int[count][];

      for (int tree = 0; tree < count; tree++) {
         int foot = world.foot(tree);
         if (foot != Groves.Grove.NO_FOOT) {
            int column = (foot / SAMPLE + SAMPLE / 2) % SAMPLE * SAMPLE + (foot % SAMPLE + SAMPLE / 2) % SAMPLE;
            Map<Integer, Integer> above = new TreeMap<>();

            // From above, so the first block of each tree is its top here.
            for (int y = PlantWorld.TALL; y > 0; y--) {
               int other = treeOf[column * PlantWorld.TALL + y - 1];
               if (other >= 0 && world.foot(other) != Groves.Grove.NO_FOOT && !this.form(world.grown(column, surface + y)).isThin()) {
                  above.putIfAbsent(other, y);
               }
            }

            below[tree] = above.keySet().stream().mapToInt(other -> other).toArray();
            belowTop[tree] = above.values().stream().mapToInt(top -> top).toArray();
         }
      }

      for (int level = 0; level <= LAST_REAL; level++) {
         LandPlants.Sample sample = levels.get(level);
         List<GuessedTree> found = new ArrayList<>();

         for (GuessedTree tree : sample.trees) {
            // What stands in the open would make the forest thicker than it is.
            if (tree.number >= 0 && below[tree.number].length > 0) {
               found.add(tree.inReserve(SAMPLE >> level, count, below[tree.number], belowTop[tree.number]));
            }
         }

         sample.reserve = found.toArray(GuessedTree[]::new);
      }
   }

   private LandPlants.Sample[] sample(LandPlants.Place place) {
      int surface = this.growSample(place);
      PlantWorld world = this.worlds.get();
      int[] treeOf = world.treeOf();
      List<LandPlants.Sample> levels = new ArrayList<>();
      Map<BlockState, Integer> seen = Canopy.counts();

      for (int column = 0; column < SAMPLE * SAMPLE; column++) {
         int here = world.highest(column) - surface;

         while (here > 0 && this.form(world.grown(column, surface + here)) == LandPlants.Form.NOTHING) {
            here--;
         }

         if (here > 0) {
            seen.merge(outside(world.grown(column, surface + here)), 1, Integer::sum);
         }
      }

      Canopy canopy = this.withSides(Canopy.of(seen, SAMPLE * SAMPLE), world, surface);

      for (int step = 1; step <= 64; step *= 2) {
         int wide = 64 / step;
         LandPlants.Sample sample = new LandPlants.Sample(wide * wide, canopy);

         for (int cell = 0; cell < wide * wide; cell++) {
            int covered = 0;
            int height = 0;
            int tallest = 0;
            int lows = 0;
            int tallestTree = 0;
            BlockState tree = null;

            for (int x = 0; x < step; x++) {
               for (int z = 0; z < step; z++) {
                  int column = (cell / wide * step + x) * 64 + cell % wide * step + z;
                  int here = world.highest(column) - surface;

                  // Close land shows this block by block, so grass and flowers are left out here as in harvest.
                  while (step <= 4 && here > 0 && this.form(world.grown(column, surface + here)).isThin()) {
                     here--;
                  }

                  if (here > 0) {
                     covered++;
                     height += here;
                     int low = 1;

                     for (BlockState block = world.grown(column, surface + 1);
                        low < here && (block.isAir() || isStem(block) || this.form(block).isThin());
                        block = world.grown(column, surface + ++low)
                     ) {
                        if (isStem(block) && step <= 4) {
                           sample.stem[cell] = upright(block);
                        }
                     }

                     lows += low;
                     if (step > 4 && here > tallestTree) {
                        BlockState highest = world.grown(column, surface + here);
                        if (this.form(highest) != LandPlants.Form.NOTHING) {
                           tallestTree = here;
                           tree = highest;
                        }
                     }

                     if (here > tallest) {
                        tallest = here;
                        sample.leaves[cell] = world.grown(column, surface + here);
                     }
                  }
               }
            }

            // A vine that hangs a little higher than the leaves beside it isn't what the crown is made of.
            if (tallestTree > TALLEST_SMALL && this.form(sample.leaves[cell]) == LandPlants.Form.NOTHING) {
               sample.leaves[cell] = tree;
            }

            // Grass, ferns and flowers would stand there as boxes as wide as the column. Where a tree is, too, it stays as it is, with its place and height.
            if (step > 4 && tallest > 0 && tallest <= TALLEST_SMALL && this.form(sample.leaves[cell]) == LandPlants.Form.NOTHING) {
               sample.leaves[cell] = null;
               covered = 0;
            }

            sample.leaves[cell] = step > 1 ? outside(sample.leaves[cell]) : sample.leaves[cell];
            sample.under[cell] = (short)(covered == 0 ? 1 : Math.max(1, Math.round((float)lows / covered)));
            sample.cover[cell] = (float)covered / (step * step);
            sample.height[cell] = (short)(covered == 0 ? 0 : Math.round(((float)height / covered + tallest) / 2.0F));
         }

         if (step <= 4) {
            sample.standing = world.trees();
            sample.trees = GuessedTree.find(world, treeOf, surface, step, needed(step), block -> !this.form(block).isThin());

            for (GuessedTree tree : sample.trees) {
               sample.reach = Math.max(sample.reach, tree.reach());
            }
         }

         levels.add(sample);
      }

      this.addReserve(levels, world, treeOf, surface);
      return levels.toArray(LandPlants.Sample[]::new);
   }

   private enum Form {
      NOTHING,
      /** Vines and the like. Only the finest level of finished land shows them. */
      HANGING,
      /** Stairs, fences and the like, see Shapes. Only on the finest level of finished land, elsewhere they are SOLID or NOTHING. */
      SHAPED,
      PLANT,
      SOLID;

      boolean isThin() {
         return this == NOTHING || this == HANGING;
      }
   }

   private record Place(Holder<Biome> biome, BlockState soil, int depth) {
   }

   private record Plant(PlacedFeature feature, int index, int step, boolean isTree, boolean isRare) {
   }

   private static final class Sample {
      private final short[] height;
      private final float[] cover;
      private final BlockState[] leaves;
      private final short[] under;
      private final BlockState[] stem;
      /** Only for close land, which shows whole trees. */
      private GuessedTree[] trees = {};
      /** One more than the highest number of a tree with a foot. */
      private int standing;
      /** How far from its foot a tree goes at most, in columns. */
      private int reach;
      /** Trees for the places of those that have no room, numbered after them. */
      private GuessedTree[] reserve = {};
      private final Canopy canopy;

      Sample(int cells, Canopy canopy) {
         this.canopy = canopy;
         this.under = new short[cells];
         this.stem = new BlockState[cells];
         this.height = new short[cells];
         this.cover = new float[cells];
         this.leaves = new BlockState[cells];
      }
   }
}
