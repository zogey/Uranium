package dev.uranium.distant;

import dev.uranium.generation.trees.FixedTrees;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block.UpdateFlags;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.jspecify.annotations.Nullable;

public final class PlantWorld extends MadeWorld {
   static final int TALL = 64;
   static final int DEEP = 12;
   static final int UNTOUCHED = 0;
   static final int REMOVED = 1;
   static final int SIZE = 160;
   private final ProtoChunk chunk;
   private final BiomeManager zoom;
   final short[] ground = new short[25600];
   final short[] surface = new short[25600];
   /** The surface that the lists of trees grew on, and where a tree already stands above it. */
   private final short[] floor = new short[25600];
   private final boolean[] covered = new boolean[25600];
   final BlockState[] soil = new BlockState[25600];
   final int[] below = new int[25600];
   final Holder<Biome>[] biomes = new Holder[25600];
   /** For each column, which of the 25 pieces holds its layers and where in that piece to look. */
   private LandTile @Nullable [] lands;
   private Floors.Floor @Nullable [] packed;
   private final byte[] landPieces = new byte[25600];
   private final short[] landColumns = new short[25600];
   /** The number of its kind for each block. A big village alone can have more than 256 kinds, so a byte is too small. */
   private final short[] grown = new short[1945600];
   private final short[] lowest = new short[25600];
   private final short[] highest = new short[25600];
   private final short[] solid = new short[25600];
   private final int[] dirty = new int[25600];
   private int dirtyCount;
   int[] harvestKinds = new int[256];
   final byte[] harvestSolid = new byte[76];
   final byte[] harvestPlants = new byte[76];
   final byte[] harvestLogs = new byte[76];
   final byte[] harvestHoles = new byte[76];
   final int[] harvestSolidKind = new int[76];
   final int[] harvestPlantKind = new int[76];
   final BitSet growHere = new BitSet();
   /** As many as fit into grown. */
   static final int MOST_KINDS = 65536;
   /** From this number on they are in manyKinds, too. Below it, looking through them is quicker. */
   private static final int SEARCHED = 64;
   private BlockState[] kinds = new BlockState[256];
   private boolean[] isSolid = new boolean[256];
   private boolean[] isLeaf = new boolean[256];
   private boolean[] isSprout = new boolean[256];
   private final Reference2IntOpenHashMap<BlockState> manyKinds = new Reference2IntOpenHashMap<>();
   private int kindCount;
   private int lastKind;
   private int minX;
   private int minZ;
   private int size;
   private boolean recording;
   private int[] record = new int[4096];
   private int recorded;
   private int[] starts = new int[64];
   private int[] feet = new int[64];
   /** What each tree is one of. Only in the samples of guessed forests, null for all that isn't a tree. */
   private @Nullable TreeFeature[] features = new TreeFeature[64];
   private int unnamed;
   private int trees;
   private boolean mayStand;
   /** With fixed trees: the chunk that grows now, and what it has put too far away from itself. That comes last, as in WaitingBlocks. */
   private boolean inOrder;
   private boolean ownChunk;
   private int cornerX;
   private int cornerZ;
   private final Long2ObjectOpenHashMap<BlockState> far = new Long2ObjectOpenHashMap<>();
   private final List<PlantWorld.Waiting> waiting = new ArrayList<>();

   private record Waiting(int chunkX, int chunkZ, boolean own, boolean isTree, BlockPos pos, BlockState state) {
   }
   /** What the chunk that grows now does, for GrownChunks. */
   private boolean isKeeping;
   private int[] steps = new int[4096];
   private int stepCount;
   private short[] stepKinds = new short[4096];
   private int blockCount;
   private final Reference2IntOpenHashMap<BlockState> stepKindOf = new Reference2IntOpenHashMap<>();
   private final List<BlockState> stepBlocks = new ArrayList<>();
   private boolean wraps;
   /** What grows right now, so that another thread can tell what this one hangs in. */
   private volatile @Nullable PlacedFeature growing;

   PlantWorld(ServerLevel level) {
      super(level);
      this.chunk = new MadeWorld.NoChunk(level);
      NoiseBiomeResolver deep = level.getChunkSource().getGenerator().getBiomeSource().createUncachedResolver(level.getChunkSource().randomState());
      this.zoom = new BiomeManager((x, y, z) -> {
         int column = this.column(x << 2, z << 2);
         // Beyond the edge the land goes on as it ends, which another list knows better.
         this.isKeeping &= (x << 2) >= this.minX && (z << 2) >= this.minZ && (x << 2) < this.minX + this.size && (z << 2) < this.minZ + this.size;
         // Lumps of dirt far below ask for the biome of the cave they are in.
         return this.inOrder && (y << 2) + 16 < this.ground[column] ? deep.getNoiseBiome(x, y, z) : this.biomes[column];
      }, BiomeManager.obfuscateSeed(level.getSeed()));
      Arrays.fill(this.lowest, (short)32767);
      Arrays.fill(this.highest, (short)-32768);
      Arrays.fill(this.solid, (short)-32768);
   }

   public static boolean sort(ObjectArrayList<BlockPos> blocks) {
      int count = blocks.size();
      int lowest = Integer.MAX_VALUE;
      int highest = Integer.MIN_VALUE;

      for (int i = 0; i < count; i++) {
         int y = ((BlockPos)blocks.get(i)).getY();
         lowest = Math.min(lowest, y);
         highest = Math.max(highest, y);
      }

      if (lowest >= highest) {
         return true;
      }

      if (highest - lowest > 64) {
         return false;
      }

      int[] next = new int[highest - lowest + 2];

      for (int i = 0; i < count; i++) {
         next[((BlockPos)blocks.get(i)).getY() - lowest + 1]++;
      }

      for (int i = 1; i < next.length; i++) {
         next[i] += next[i - 1];
      }

      BlockPos[] sorted = new BlockPos[count];

      for (int i = 0; i < count; i++) {
         BlockPos block = (BlockPos)blocks.get(i);
         sorted[next[block.getY() - lowest]++] = block;
      }

      for (int i = 0; i < count; i++) {
         blocks.set(i, sorted[i]);
      }

      return true;
   }

   void reset(int minX, int minZ, int size) {
      this.minX = minX;
      this.minZ = minZ;
      this.size = size;

      for (int i = 0; i < this.dirtyCount; i++) {
         int col = this.dirty[i];
         Arrays.fill(this.grown, col * 76, (col + 1) * 76, (short)0);
         this.lowest[col] = 32767;
         this.highest[col] = -32768;
         this.solid[col] = -32768;
      }

      this.dirtyCount = 0;
      this.kinds[0] = AIR;
      this.kinds[1] = AIR;
      this.kindCount = 2;
      this.manyKinds.clear();
      this.lastKind = 1;
      this.recording = false;
      this.wraps = false;
      this.inOrder = false;
      this.isKeeping = false;
      this.far.clear();
      this.waiting.clear();
   }

   /**
    * Lays pieces of the finest ground under this world. Beyond them the land goes on as it ends.
    * Ordered lists supply only packed floors with PACKED_TREE_GROUND on, only tiles with it off.
    */
   void cover(LandTile @Nullable [] land, Floors.Floor @Nullable [] packed) {
      this.lands = land;
      this.packed = packed;
      int beside = (this.size - 32) / 2;
      int wide = (int)Math.round(Math.sqrt(packed != null ? packed.length : land.length));
      int around = wide / 2 * 32;

      for (int x = 0; x < this.size; x++) {
         int landX = Math.clamp(x - beside, -around, 31 + around);

         for (int z = 0; z < this.size; z++) {
            int landZ = Math.clamp(z - beside, -around, 31 + around);
            int piece = (landX + around >> 5) * wide + (landZ + around >> 5);
            int i = LandTile.index(landX & 31, landZ & 31);
            int to = x * this.size + z;
            short ground;
            short water;
            BlockState top;
            if (packed != null) {
               Floors.Floor floor = packed[piece];
               ground = floor.ground(i);
               water = floor.water(i);
               top = floor.top(i);
               this.below[to] = floor.below(i);
               this.biomes[to] = floor.biome(i);
            } else {
               LandTile tile = land[piece];
               ground = tile.ground[i];
               water = tile.water[i];
               top = tile.top[i];
               this.below[to] = tile.below[i];
               this.biomes[to] = tile.biome[i];
            }

            this.ground[to] = ground;
            this.surface[to] = (short)Math.max(ground, water);
            this.soil[to] = top == null ? Blocks.STONE.defaultBlockState() : top;
            this.landPieces[to] = (byte)piece;
            this.landColumns[to] = (short)i;
         }
      }
   }

   private @Nullable BlockState layer(int column, int deep) {
      int piece = this.landPieces[column];
      int i = this.landColumns[column];
      if (this.packed != null) {
         return this.packed[piece].layer(i, deep);
      }

      return this.lands == null ? null : this.lands[piece].layer(i, deep);
   }

   /** The thread keeps this world between lists. It needn't keep their ground. */
   void releaseGround() {
      this.inOrder = false;
      this.lands = null;
      this.packed = null;
   }

   /** What comes now belongs to this chunk. own: remember its trees. */
   void startChunk(int x, int z, boolean own) {
      this.inOrder = true;
      this.cornerX = this.minX + x;
      this.cornerZ = this.minZ + z;
      this.ownChunk = own;
      this.recording = own;
      this.far.clear();
   }

   /** After startChunk: from now on, remembers what the chunk does. */
   void startRow() {
      this.isKeeping = true;
      this.stepCount = 0;
      this.blockCount = 0;
      this.stepKindOf.clear();
      this.stepBlocks.clear();
   }

   /** Null if the chunk is not sure to be the same in another list. */
   GrownChunks.@Nullable Row endRow() {
      boolean wasKeeping = this.isKeeping;
      this.isKeeping = false;
      return wasKeeping
         ? new GrownChunks.Row(Arrays.copyOf(this.steps, this.stepCount), Arrays.copyOf(this.stepKinds, this.blockCount), this.stepBlocks.toArray(BlockState[]::new))
         : null;
   }

   /** After startChunk, instead of growing: the same blocks in the same order. */
   void lay(GrownChunks.Row row) {
      BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
      int bottom = this.getMinY();
      int block = 0;
      boolean wasRecording = false;

      for (int step : row.steps()) {
         switch (step >>> 28) {
            case GrownChunks.Row.BLOCK -> {
               pos.set(
                  this.cornerX + (step >>> 20 & 255) - GrownChunks.Row.BESIDE, bottom + (step & 4095), this.cornerZ + (step >>> 12 & 255) - GrownChunks.Row.BESIDE
               );
               this.setBlock(pos, row.blocks()[row.kinds()[block++] & 0xFFFF], 0, 0);
            }
            case GrownChunks.Row.PLANT -> this.nextPlant(false);
            case GrownChunks.Row.TREE -> this.nextPlant(true);
            case GrownChunks.Row.HIDE -> wasRecording = this.stopRecord();
            default -> this.goOnRecording(wasRecording);
         }
      }
   }

   private void keepStep(int step) {
      if (this.stepCount == this.steps.length) {
         this.steps = Arrays.copyOf(this.steps, 2 * this.stepCount);
      }

      this.steps[this.stepCount++] = step;
   }

   private void keepBlock(BlockPos pos, BlockState state) {
      int x = pos.getX() - this.cornerX + GrownChunks.Row.BESIDE;
      int y = pos.getY() - this.getMinY();
      int z = pos.getZ() - this.cornerZ + GrownChunks.Row.BESIDE;
      int kind = this.stepKindOf.getOrDefault(state, this.stepBlocks.size());
      if ((x & 255) != x || (y & 4095) != y || (z & 255) != z || kind > 65535) {
         this.isKeeping = false;
         return;
      }

      if (kind == this.stepBlocks.size()) {
         this.stepKindOf.put(state, kind);
         this.stepBlocks.add(state);
      }

      if (this.blockCount == this.stepKinds.length) {
         this.stepKinds = Arrays.copyOf(this.stepKinds, 2 * this.blockCount);
      }

      this.stepKinds[this.blockCount++] = (short)kind;
      this.keepStep(GrownChunks.Row.BLOCK << 28 | x << 20 | z << 12 | y);
   }

   /** Whether chunks grow one after another as in a world with fixed trees. */
   public boolean isInOrder() {
      return this.inOrder;
   }

   /** Only asked where chunks have an order. Nobody looks 2 chunks away, see FarPlants. */
   private boolean isBeyond(int x, int z) {
      return FixedTrees.isBeyond(this.cornerX, this.cornerZ, x, z);
   }

   private boolean isFar(int x, int z) {
      return this.inOrder && FixedTrees.isFar(this.cornerX, this.cornerZ, x, z);
   }

   /** After all chunks: what waited goes where nothing else has grown, always in the same order. */
   void putWaiting() {
      this.inOrder = false;
      this.recording = true;
      this.waiting.sort(java.util.Comparator.comparingInt(PlantWorld.Waiting::chunkX).thenComparingInt(PlantWorld.Waiting::chunkZ));

      for (PlantWorld.Waiting block : this.waiting) {
         int column = this.column(block.pos.getX(), block.pos.getZ());
         if (this.isInside(block.pos) && this.kind(column, block.pos.getY()) == UNTOUCHED) {
            this.recording = block.own;
            this.nextPlant(block.isTree);
            this.setBlock(block.pos, block.state, 0, 0);
         }
      }

      this.recording = true;
   }

   /** Until the next reset, what grows over one edge comes back in at the other. */
   void wrap() {
      this.wraps = true;
   }

   void setGrowing(@Nullable PlacedFeature feature) {
      this.growing = feature;
   }

   @Nullable PlacedFeature growing() {
      return this.growing;
   }

   int kindCount() {
      return this.kindCount;
   }

   int size() {
      return this.size;
   }

   int minX() {
      return this.minX;
   }

   int minZ() {
      return this.minZ;
   }

   int column(int blockX, int blockZ) {
      if (this.wraps) {
         return Math.floorMod(blockX - this.minX, this.size) * this.size + Math.floorMod(blockZ - this.minZ, this.size);
      }

      return Math.clamp(blockX - this.minX, 0, this.size - 1) * this.size + Math.clamp(blockZ - this.minZ, 0, this.size - 1);
   }

   int highest(int column) {
      int y = this.highest[column];

      while (y > this.surface[column] && this.grown(column, y).isAir()) {
         y--;
      }

      return y;
   }

   BlockState grown(int column, int y) {
      return y <= this.surface[column] ? AIR : this.block(this.kind(column, y));
   }

   int kind(int column, int y) {
      int at = y - this.surface[column] - 1 + 12;
      return at >= 0 && at < 76 ? this.grown[column * 76 + at] & 0xFFFF : 0;
   }

   BlockState block(int kind) {
      return this.kinds[kind];
   }

   int lowestChange(int column) {
      return this.lowest[column];
   }

   int highestChange(int column) {
      return Math.max(this.highest[column], this.lowest[column] == 32767 ? -32768 : this.surface[column]);
   }

   /** For a list of kinds that is full: the same block in another state, else another log for a log and other leaves for leaves. -1 if there is none, then the block is left out. */
   static int alike(BlockState[] kinds, int from, int to, BlockState state) {
      for (int kind = from; kind < to; kind++) {
         if (kinds[kind].getBlock() == state.getBlock()) {
            return kind;
         }
      }

      boolean isLog = state.is(BlockTags.LOGS);
      if (isLog || state.is(BlockTags.LEAVES)) {
         for (int kind = from; kind < to; kind++) {
            if (kinds[kind].is(isLog ? BlockTags.LOGS : BlockTags.LEAVES)) {
               return kind;
            }
         }
      }

      return -1;
   }

   private int kind(BlockState state) {
      if (this.kinds[this.lastKind] == state) {
         return this.lastKind;
      }

      int kind = 1;

      int searched = Math.min(this.kindCount, SEARCHED);

      while (kind < searched && this.kinds[kind] != state) {
         kind++;
      }

      if (kind == SEARCHED) {
         kind = this.manyKinds.getOrDefault(state, this.kindCount);
      }

      if (kind == this.kindCount) {
         if (kind == MOST_KINDS) {
            return Math.max(UNTOUCHED, alike(this.kinds, 2, kind, state));
         }

         if (kind == this.kinds.length) {
            int more = 2 * kind;
            this.kinds = Arrays.copyOf(this.kinds, more);
            this.isSolid = Arrays.copyOf(this.isSolid, more);
            this.isLeaf = Arrays.copyOf(this.isLeaf, more);
            this.isSprout = Arrays.copyOf(this.isSprout, more);
            this.harvestKinds = new int[more];
         }

         if (kind >= SEARCHED) {
            this.manyKinds.put(state, kind);
         }

         this.isLeaf[kind] = state.is(BlockTags.LEAVES);
         this.isSprout[kind] = Sprouts.ON && Sprouts.shape(state) == Sprouts.CROSS;
         this.isSolid[kind] = Types.OCEAN_FLOOR.isOpaque().test(state);
         this.kinds[this.kindCount++] = state;
      }

      this.lastKind = kind;
      return kind;
   }

   @Override
   public BlockState getBlockState(BlockPos pos) {
      int column = this.column(pos.getX(), pos.getZ());
      int y = pos.getY();
      boolean isFar = this.isFar(pos.getX(), pos.getZ());
      if (isFar) {
         if (this.isBeyond(pos.getX(), pos.getZ())) {
            return AIR;
         }

         BlockState own = (BlockState)this.far.get(pos.asLong());
         if (own != null) {
            return own;
         }
      }

      if (y > this.surface[column]) {
         return this.isInside(pos) && !isFar ? this.grown(column, y) : AIR;
      }

      int kind = this.isInside(pos) && !isFar ? this.kind(column, y) : 0;
      if (kind != 0) {
         return this.block(kind);
      }

      int deep = this.ground[column] - y;
      if (deep <= 0) {
         return deep < 0 ? WATER : this.soil[column];
      }

      if (this.inOrder) {
         BlockState layer = this.layer(column, deep);
         return layer == null ? Blocks.STONE.defaultBlockState() : layer;
      }

      return switch (deep > 16 ? 0 : this.below[column] >>> 2 * (deep - 1) & 3) {
         case 1 -> this.soil[column];
         case 2 -> WATER;
         case 3 -> AIR;
         default -> {
            // Below grass lie a few blocks of dirt, and there are boulders that look for it or for the stone under it.
            BlockState earth = LandPlants.ROCKS && deep < 4 ? LandMesher.under(this.soil[column]) : null;
            yield earth == null ? Blocks.STONE.defaultBlockState() : earth;
         }
      };
   }

   private boolean isInside(BlockPos pos) {
      if (this.wraps) {
         return true;
      }

      int x = pos.getX() - this.minX;
      int z = pos.getZ() - this.minZ;
      return x >= 0 && z >= 0 && x < this.size && z < this.size;
   }

   @Override
   public boolean setBlock(BlockPos pos, BlockState state, @UpdateFlags int flags, int limit) {
      if (this.isKeeping) {
         this.keepBlock(pos, state);
      }

      if (!this.isInside(pos)) {
         return true;
      }

      // How far a leaf is from its trunk changes nothing here, and would make seven kinds of one.
      if (this.inOrder && state.is(BlockTags.LEAVES)) {
         state = state.trySetValue(BlockStateProperties.DISTANCE, 7);
      }

      if (this.isFar(pos.getX(), pos.getZ())) {
         BlockPos place = pos.immutable();
         this.far.put(place.asLong(), state);
         this.waiting.add(new PlantWorld.Waiting(this.cornerX, this.cornerZ, this.ownChunk, this.mayStand, place, state));
         return true;
      }

      int column = this.column(pos.getX(), pos.getZ());
      int y = pos.getY();
      int at = y - this.surface[column] - 1 + 12;
      if (at >= 0 && at < 76) {
         int kind = state.isAir() ? (at < 12 ? 1 : 0) : this.kind(state);
         // Leaves are put down again with their distance to the trunk. They stay with their tree.
         if (this.recording && !(this.isLeaf[kind] && this.isLeaf[this.grown[column * 76 + at] & 0xFFFF])) {
            this.record(column, at, state);
         }

         this.put(column, at, y, kind);
         return true;
      } else {
         return true;
      }
   }

   /** A block of a building in its place. Those far above or below the surface have no room here, see LandPlants.raise. */
   void build(int x, int y, int z, BlockState state) {
      int column = (x - this.minX) * this.size + z - this.minZ;
      int at = y - this.surface[column] - 1 + DEEP;
      if (at >= 0 && at < 76) {
         this.put(column, at, y, state.isAir() ? (at < DEEP ? REMOVED : UNTOUCHED) : this.kind(state));
      }
   }

   /** From now on, remembers which blocks belong to which tree. */
   void startRecord() {
      this.recording = true;
      this.recorded = 0;
      this.trees = 0;
   }

   /** Gives back what goOnRecording needs. */
   boolean stopRecord() {
      if (this.isKeeping) {
         this.keepStep(GrownChunks.Row.HIDE << 28);
      }

      boolean was = this.recording;
      this.recording = false;
      return was;
   }

   void goOnRecording(boolean was) {
      if (this.isKeeping) {
         this.keepStep(GrownChunks.Row.SHOW << 28);
      }

      this.recording = was;
   }

   /** What comes now is another plant. mayStand: it can be trees, of which each one is kept on its own. */
   void nextPlant(boolean mayStand) {
      if (this.isKeeping) {
         this.keepStep((mayStand ? GrownChunks.Row.TREE : GrownChunks.Row.PLANT) << 28);
      }

      this.mayStand = mayStand;
      if (this.recording) {
         if (this.trees == 0 || this.starts[this.trees - 1] != this.recorded) {
            this.nextTree(Groves.Grove.NO_FOOT);
         } else {
            this.feet[this.trees - 1] = Groves.Grove.NO_FOOT;
         }

         this.unnamed = this.trees - 1;
      }
   }

   /** This tree is complete. One without a log on the ground, such as a mangrove on its roots, stands where it was planted. */
   public void grew(TreeFeature feature, BlockPos origin) {
      if (this.recording && this.wraps) {
         int last = this.trees - 1;

         for (int tree = this.unnamed; tree <= last; tree++) {
            this.features[tree] = feature;
         }

         if (this.starts[last] != this.recorded) {
            this.feet[last] = this.feet[last] == Groves.Grove.NO_FOOT ? this.column(origin.getX(), origin.getZ()) : this.feet[last];
            this.nextTree(Groves.Grove.NO_FOOT);
         }

         this.unnamed = this.trees - 1;
      }
   }

   private void nextTree(int foot) {
      if (this.trees == this.starts.length) {
         this.starts = Arrays.copyOf(this.starts, 2 * this.trees);
         this.feet = Arrays.copyOf(this.feet, 2 * this.trees);
         this.features = Arrays.copyOf(this.features, 2 * this.trees);
      }

      this.features[this.trees] = null;

      this.starts[this.trees] = this.recorded;
      this.feet[this.trees++] = foot;
   }

   private void record(int column, int at, BlockState state) {
      if (this.recorded + 2 > this.record.length) {
         this.record = Arrays.copyOf(this.record, 2 * this.record.length);
      }

      // A log on the ground is the foot of a tree. A thick trunk has up to four of them.
      if (at == DEEP && this.mayStand && (LandPlants.isStem(state) || state.is(Blocks.MUSHROOM_STEM))) {
         int foot = this.feet[this.trees - 1];
         if (foot == Groves.Grove.NO_FOOT || Math.abs(foot / this.size - column / this.size) > 1 || Math.abs(foot % this.size - column % this.size) > 1) {
            this.nextTree(column);
         }

         // The ground below was changed before the trunk came.
         this.record[this.recorded++] = column * 76 + at - 1;
      }

      this.record[this.recorded++] = column * 76 + at;
   }

   /** For each block above the ground, in columns of TALL, the number of its tree, or -1. Ends the record. */
   int[] treeOf() {
      this.recording = false;
      int[] of = new int[this.size * this.size * TALL];
      Arrays.fill(of, -1);

      for (int tree = 0; tree < this.trees; tree++) {
         int end = tree + 1 < this.trees ? this.starts[tree + 1] : this.recorded;

         for (int i = this.starts[tree]; i < end; i++) {
            int at = this.record[i] % 76 - DEEP;
            if (at >= 0) {
               of[this.record[i] / 76 * TALL + at] = tree;
            }
         }
      }

      return of;
   }

   /** Whether what grows over one side comes back in from the other, as only in the samples of guessed forests. */
   boolean isSample() {
      return this.wraps;
   }

   int trees() {
      return this.trees;
   }

   /** The column where a tree of the record stands, or NO_FOOT. */
   int foot(int tree) {
      return this.feet[tree];
   }

   @Nullable TreeFeature feature(int tree) {
      return this.features[tree];
   }

   /** Everything that grew since startRecord. Empties this world, it has to be reset before the next use. */
   Groves.Grove endRecord(LandTile tile, Predicate<BlockState> isKept) {
      this.recording = false;
      int[] kindOf = new int[this.kindCount];
      BlockState[] kept = new BlockState[Math.min(this.kindCount, Groves.Grove.KINDS)];
      int keptCount = 0;
      Arrays.fill(kindOf, -1);
      // Only what the trees are made of counts. The blocks of a village would take all the room.
      int[] used = new int[this.kindCount];
      boolean[] isUsed = new boolean[this.kindCount];
      int usedCount = 0;

      for (int i = 0; i < this.recorded; i++) {
         isUsed[this.grown[this.record[i]] & 0xFFFF] = true;
      }

      for (int kind = 1; kind < this.kindCount; kind++) {
         if (isUsed[kind] && (kind == REMOVED || isKept.test(this.kinds[kind]))) {
            used[usedCount++] = kind;
         }
      }

      // If not all have room, trees come before flowers.
      boolean isFull = usedCount > kept.length;

      for (int turn = isFull ? 0 : 1; turn < 2; turn++) {
         for (int i = 0; i < usedCount; i++) {
            int kind = used[i];
            if (isFull && (kind == REMOVED || this.kinds[kind].is(BlockTags.LOGS) || this.kinds[kind].is(BlockTags.LEAVES)) != (turn == 0)) {
               continue;
            }

            // How far a leaf is from its trunk can't be seen, and would make seven kinds of one.
            BlockState block = this.isLeaf[kind] ? this.kinds[kind].trySetValue(BlockStateProperties.DISTANCE, 1) : this.kinds[kind];
            int place = 0;

            while (place < keptCount && kept[place] != block) {
               place++;
            }

            if (place < kept.length) {
               kept[place] = block;
               kindOf[kind] = place;
               keptCount = Math.max(keptCount, place + 1);
            } else {
               kindOf[kind] = alike(kept, 0, keptCount, block);
            }
         }
      }

      // The last tree that touched a block has it. Backwards, so the record is overwritten from its end with what stays.
      int[] ends = new int[this.trees + 1];
      int to = this.recorded;
      ends[this.trees] = to;

      for (int tree = this.trees - 1, i = this.recorded - 1; tree >= 0; tree--) {
         for (; i >= this.starts[tree]; i--) {
            int cell = this.record[i];
            int kind = kindOf[this.grown[cell] & 0xFFFF];
            this.grown[cell] = 0;
            if (kind >= 0) {
               this.record[--to] = cell << 7 | kind;
            }
         }

         ends[tree] = to;
      }

      int[] runs = new int[this.recorded - to];
      int[] starts = new int[this.trees + 1];
      int[] feet = new int[this.trees];
      short[] footY = new short[this.trees];
      int[] reach = new int[this.trees];
      int runCount = 0;
      int treeCount = 0;

      for (int tree = 0; tree < this.trees; tree++) {
         int from = ends[tree];
         int end = ends[tree + 1];
         if (from < end) {
            Arrays.sort(this.record, from, end);
            int foot = this.feet[tree];
            int ground = this.surface[foot == Groves.Grove.NO_FOOT ? (this.record[from] >>> 7) / 76 : foot];
            int first = runCount;
            int minX = this.size;
            int minZ = this.size;
            int maxX = 0;
            int maxZ = 0;
            int lastCell = -2;

            for (int i = from; i < end; i++) {
               int cell = this.record[i] >>> 7;
               int kind = this.record[i] & 127;
               int column = cell / 76;
               int above = cell % 76 - DEEP + 1 + this.surface[column] - ground + Groves.Grove.BELOW;
               if (above >= 0 && above <= 255) {
                  int run = runCount > first ? runs[runCount - 1] : 0;
                  if (cell == lastCell + 1
                     && cell % 76 != 0
                     && Groves.Grove.kind(run) == kind
                     && Groves.Grove.length(run) < Groves.Grove.LONGEST
                     && runCount > first) {
                     runs[runCount - 1] = run + (1 << 7);
                  } else {
                     runs[runCount++] = Groves.Grove.run(column, above, 1, kind);
                     minX = Math.min(minX, column / this.size);
                     maxX = Math.max(maxX, column / this.size);
                     minZ = Math.min(minZ, column % this.size);
                     maxZ = Math.max(maxZ, column % this.size);
                  }

                  lastCell = cell;
               }
            }

            if (runCount > first) {
               starts[treeCount] = first;
               feet[treeCount] = foot;
               footY[treeCount] = (short)ground;
               reach[treeCount++] = minX << 24 | minZ << 16 | maxX << 8 | maxZ;
            }
         }
      }

      starts[treeCount] = runCount;
      return new Groves.Grove(
         this.minX,
         this.minZ,
         this.size,
         Arrays.copyOf(runs, runCount),
         Arrays.copyOf(starts, treeCount + 1),
         Arrays.copyOf(feet, treeCount),
         Arrays.copyOf(footY, treeCount),
         Arrays.copyOf(reach, treeCount),
         Arrays.copyOf(kept, keptCount),
         tile.ground.clone(),
         isWet(tile.water) ? tile.water.clone() : null,
         tile.layers != null
      );
   }

   private static boolean isWet(short[] water) {
      for (short y : water) {
         if (y != -32768) {
            return true;
         }
      }

      return false;
   }

   /** Before the first list: the ground that they all grew on. Only that decides which tree stands below another one, or it would change with the level. */
   void startPlanting(Groves.@Nullable Grove[] lists) {
      int all = this.size * this.size;
      Arrays.fill(this.covered, 0, all, false);
      boolean isWhole = true;

      for (Groves.Grove grove : lists) {
         isWhole &= grove != null;
      }

      if (!isWhole) {
         System.arraycopy(this.surface, 0, this.floor, 0, all);
      }

      for (Groves.Grove grove : lists) {
         if (grove == null) {
            continue;
         }

         int around = (grove.size() - 32) / 2;
         int moveX = grove.minX() + around - this.minX;
         int moveZ = grove.minZ() + around - this.minZ;

         for (int x = Math.max(0, -moveX); x < Math.min(32, this.size - moveX); x++) {
            for (int z = Math.max(0, -moveZ); z < Math.min(32, this.size - moveZ); z++) {
               int i = LandTile.index(x, z);
               int water = grove.water() == null ? LandTile.NONE : grove.water()[i];
               this.floor[(x + moveX) * this.size + z + moveZ] = (short)Math.max(grove.ground()[i], water);
            }
         }
      }
   }

   /**
    * Puts the trees of a list here. Those whose foot stands below another tree don't grow, as in the game. Between two pieces it is always the same
    * list that comes first, so all pieces around leave out the same trees.
    */
   void plant(Groves.Grove grove, boolean own, int mostUp, @Nullable Thinning thinning) {
      int moveX = grove.minX() - this.minX;
      int moveZ = grove.minZ() - this.minZ;
      boolean[] out = new boolean[grove.trees()];
      int[] up = new int[out.length];

      for (int tree = 0; tree < out.length; tree++) {
         int reach = grove.reach()[tree];
         out[tree] = (reach >>> 24) + moveX >= this.size
            || (reach >>> 16 & 255) + moveZ >= this.size
            || (reach >>> 8 & 255) + moveX < 0
            || (reach & 255) + moveZ < 0;
         int foot = grove.feet()[tree];
         if (!out[tree] && foot != Groves.Grove.NO_FOOT) {
            int x = foot / grove.size() + moveX;
            int z = foot % grove.size() + moveZ;
            if (x >= 0 && z >= 0 && x < this.size && z < this.size) {
               // The trees grew on the ground of their list. The finished one can be a little higher or lower, or open into a cave.
               up[tree] = this.surface[x * this.size + z] - grove.footY()[tree];
               // With fixed trees the lists know each other, and what could not grow isn't in them.
               out[tree] = this.covered[x * this.size + z] && !grove.isExact();
            }
         }
      }

      int[] kinds = new int[grove.kinds().length];
      boolean[] isLog = new boolean[kinds.length];
      boolean[] covers = new boolean[kinds.length];

      for (int i = 0; i < kinds.length; i++) {
         BlockState block = grove.kinds()[i];
         kinds[i] = block.isAir() ? REMOVED : this.kind(block);
         isLog[i] = LandPlants.isStem(block);
         covers[i] = isLog[i] || block.is(BlockTags.LEAVES) || LandPlants.isFlower(block);
      }

      for (int tree = 0; tree < out.length; tree++) {
         if (!out[tree]) {
            boolean stands = grove.feet()[tree] != Groves.Grove.NO_FOOT;
            boolean isLost = Math.abs(up[tree]) > mostUp;

            for (int i = grove.starts()[tree]; i < grove.starts()[tree + 1]; i++) {
               int run = grove.runs()[i];
               int x = Groves.Grove.column(run) / grove.size() + moveX;
               int z = Groves.Grove.column(run) % grove.size() + moveZ;
               if (x >= 0 && z >= 0 && x < this.size && z < this.size) {
                  int column = x * this.size + z;
                  int kind = Groves.Grove.kind(run);
                  int from = grove.footY()[tree] + Groves.Grove.above(run) - Groves.Grove.BELOW;
                  this.covered[column] |= covers[kind] && from + Groves.Grove.length(run) - 1 > this.floor[column];
                  if (thinning != null && thinning.leavesOut(tree, Groves.Grove.column(run))) {
                     continue;
                  }

                  for (int y = from + up[tree]; !isLost && y < from + up[tree] + Groves.Grove.length(run); y++) {
                     if (own || !stands || y > this.surface[column]) {
                        this.plant(column, y, kinds[kind], isLog[kind]);
                     }
                  }
               }
            }
         }
      }
   }

   private void plant(int column, int y, int kind, boolean isLog) {
      int at = y - this.surface[column] - 1 + DEEP;
      if (at >= 0 && at < 76 && (kind != REMOVED || at < DEEP)) {
         int before = this.grown[column * 76 + at] & 0xFFFF;
         if (before == 0 || this.isSprout[before] || isLog && this.kinds[before].is(BlockTags.LEAVES)) {
            this.put(column, at, y, kind);
         }
      }
   }

   private void put(int column, int at, int y, int kind) {
      this.grown[column * 76 + at] = (short)kind;
      if (this.lowest[column] == 32767) {
         this.dirty[this.dirtyCount++] = column;
      }

      this.lowest[column] = (short)Math.min(this.lowest[column], y);
      if (kind > 1) {
         this.highest[column] = (short)Math.max(this.highest[column], y);
         if (this.isSolid[kind]) {
            this.solid[column] = (short)Math.max(this.solid[column], y);
         }
      }
   }

   private int floor(int column, int y, Types type, boolean isGrown) {
      for (int deep = 0; deep < LandTile.LAYERS; deep++) {
         int kind = isGrown ? this.kind(column, y - deep) : 0;
         BlockState block = kind != 0 ? this.block(kind) : deep == 0 ? this.soil[column] : this.layer(column, deep);
         if (block == null || type.isOpaque().test(block)) {
            return y - deep;
         }
      }

      return y;
   }

   @Override
   public int getHeight(Types type, int x, int z) {
      int column = this.column(x, z);
      if (this.inOrder) {
         if (this.isBeyond(x, z)) {
            return this.getMinY();
         }

         boolean onGround = type == Types.OCEAN_FLOOR || type == Types.OCEAN_FLOOR_WG;
         int y = onGround ? this.ground[column] : this.surface[column];
         if (type == Types.WORLD_SURFACE_WG || type == Types.OCEAN_FLOOR_WG || this.isFar(x, z)) {
            // What is there before anything grows. Powder snow is no floor.
            return 1 + (y == this.ground[column] ? this.floor(column, y, type, false) : y);
         }

         // Exactly what the game counts: vines and cocoa under leaves don't stop anybody, and what was taken away is gone.
         int top = Math.max(this.surface[column], this.highest[column]);

         while (top > y && !(top > this.surface[column] || this.kind(column, top) > 1 ? type.isOpaque().test(this.block(this.kind(column, top))) : false)) {
            top--;
         }

         return 1 + (top > y || y != this.ground[column] ? top : this.floor(column, y, type, true));
      }

      return 1 + switch (type) {
         case WORLD_SURFACE_WG -> this.surface[column];
         case OCEAN_FLOOR_WG -> this.ground[column];
         case WORLD_SURFACE -> Math.max(this.surface[column], this.highest(column));
         case OCEAN_FLOOR -> Math.max(this.ground[column], this.solid[column]);
         case MOTION_BLOCKING -> Math.max(this.surface[column], this.solid[column]);
         case MOTION_BLOCKING_NO_LEAVES -> {
            int y = this.solid[column];

            while (y > this.surface[column] && (this.grown(column, y).isAir() || this.grown(column, y).is(BlockTags.LEAVES))) {
               y--;
            }

            yield Math.max(this.surface[column], y);
         }
      };
   }

   @Override
   public Holder<Biome> getBiome(int x, int y, int z) {
      return this.zoom.getBiome(x, y, z);
   }

   @Override
   public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
      BlockState state = this.getBlockState(pos);
      return state.is(Blocks.BEE_NEST) ? new BeehiveBlockEntity(pos, state) : null;
   }

   @Override
   public ChunkAccess getChunk(int chunkX, int chunkZ, ChunkStatus status, boolean loadOrGenerate) {
      return this.chunk;
   }
}
