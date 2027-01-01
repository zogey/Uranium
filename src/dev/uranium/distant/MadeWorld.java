package dev.uranium.distant;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Block.UpdateFlags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.GameEvent.Context;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;
import org.jspecify.annotations.Nullable;

/** Stands in for the world while the game's own code grows and builds on distant land. It belongs to nobody: nothing in it reaches a real chunk, and it knows no player, creature or light. */
public abstract class MadeWorld implements WorldGenLevel {
   static final BlockState AIR = Blocks.AIR.defaultBlockState();
   static final BlockState WATER = Blocks.WATER.defaultBlockState();
   final ServerLevel level;
   private static final Identifier RANDOM = Identifier.withDefaultNamespace("worldgen_region_random");
   private RandomSource random = RandomSource.create(0L);

   MadeWorld(ServerLevel level) {
      this.level = level;
   }

   /** As in WorldGenRegion: what asks the world itself for a number, such as the carpet of pale gardens, gets those of this chunk, whatever grew before. */
   final void startRandom(int blockX, int blockZ) {
      this.random = this.level.getChunkSource().randomState().getOrCreateRandomFactory(RANDOM).at(blockX, 0, blockZ);
   }

   @Override
   public Holder<Biome> getUncachedBiome(int x, int y, int z) {
      return this.getBiome(x, y, z);
   }

   @Override
   public FluidState getFluidState(BlockPos pos) {
      return this.getBlockState(pos).getFluidState();
   }

   @Override
   public boolean isStateAtPosition(BlockPos pos, Predicate<BlockState> predicate) {
      return predicate.test(this.getBlockState(pos));
   }

   @Override
   public boolean isFluidAtPosition(BlockPos pos, Predicate<FluidState> predicate) {
      return predicate.test(this.getFluidState(pos));
   }

   @Override
   public boolean removeBlock(BlockPos pos, boolean movedByPiston) {
      return this.setBlock(pos, AIR, 3, 0);
   }

   @Override
   public boolean destroyBlock(BlockPos pos, boolean dropResources, @Nullable Entity breaker, int limit) {
      return this.setBlock(pos, AIR, 3, 0);
   }

   @Override
   public void neighborShapeChanged(Direction direction, BlockPos pos, BlockPos neighborPos, BlockState neighborState, @UpdateFlags int flags, int limit) {
   }

   @Override
   public long getSeed() {
      return this.level.getSeed();
   }

   @Override
   public int getSeaLevel() {
      return this.level.getSeaLevel();
   }

   @Override
   public DimensionType dimensionType() {
      return this.level.dimensionType();
   }

   @Override
   public RegistryAccess registryAccess() {
      return this.level.registryAccess();
   }

   @Override
   public FeatureFlagSet enabledFeatures() {
      return this.level.enabledFeatures();
   }

   @Override
   public EnvironmentAttributeReader environmentAttributes() {
      return EnvironmentAttributeReader.EMPTY;
   }

   @Override
   public LevelLightEngine getLightEngine() {
      return LevelLightEngine.EMPTY;
   }

   @Override
   public WorldBorder getWorldBorder() {
      return this.level.getWorldBorder();
   }

   @Override
   public ServerLevel getLevel() {
      return this.level;
   }

   @Override
   public LevelData getLevelData() {
      return this.level.getLevelData();
   }

   @Override
   public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) {
      return new DifficultyInstance(this.level.getDifficulty(), 0L, 0L, 0.0F);
   }

   @Override
   public @Nullable MinecraftServer getServer() {
      return this.level.getServer();
   }

   @Override
   public ChunkSource getChunkSource() {
      throw new UnsupportedOperationException("Far land has no chunks");
   }

   @Override
   public boolean hasChunk(int chunkX, int chunkZ) {
      return true;
   }

   @Override
   public RandomSource getRandom() {
      return this.random;
   }

   @Override
   public LevelTickAccess<Block> getBlockTicks() {
      return BlackholeTickAccess.emptyLevelList();
   }

   @Override
   public LevelTickAccess<Fluid> getFluidTicks() {
      return BlackholeTickAccess.emptyLevelList();
   }

   @Override
   public long nextSubTickCount() {
      return 0L;
   }

   @Override
   public int getSkyDarken() {
      return 0;
   }

   @Override
   public boolean isClientSide() {
      return false;
   }

   @Override
   public void playSound(@Nullable Entity except, BlockPos pos, SoundEvent sound, SoundSource source, float volume, float pitch) {
   }

   @Override
   public void addParticle(ParticleOptions particle, double x, double y, double z, double speedX, double speedY, double speedZ) {
   }

   @Override
   public void levelEvent(@Nullable Entity source, int type, BlockPos pos, int data) {
   }

   @Override
   public void gameEvent(Holder<GameEvent> event, Vec3 position, Context context) {
   }

   @Override
   public List<Entity> getEntities(@Nullable Entity except, AABB area, Predicate<? super Entity> selector) {
      return List.of();
   }

   @Override
   public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> type, AABB area, Predicate<? super T> selector) {
      return List.of();
   }

   @Override
   public List<? extends Player> players() {
      return List.of();
   }

   /** For whoever wants a whole chunk. All chunks here are the same one, and nothing can be put into it. */
   static class NoChunk extends ProtoChunk {
      NoChunk(ServerLevel level) {
         super(ChunkPos.ZERO, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
         Arrays.fill(this.sections, new MadeWorld.NoSection(level));
      }

      @Override
      public void markPosForPostProcessing(BlockPos pos) {
      }
   }

   /**
    * Always air, and nobody can lock it. All chunks here are the same one, so an ore that reaches over the border of a chunk got the same section twice and
    * waited forever for the lock that it held itself.
    */
   private static final class NoSection extends LevelChunkSection {
      NoSection(ServerLevel level) {
         super(level.palettedContainerFactory());
      }

      @Override
      public void acquire() {
      }

      @Override
      public void release() {
      }

      @Override
      public BlockState setBlockState(int x, int y, int z, BlockState state, boolean checkThreading) {
         return AIR;
      }
   }
}
