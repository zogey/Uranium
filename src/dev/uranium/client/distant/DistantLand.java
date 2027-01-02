package dev.uranium.client.distant;

import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.RenderSystem.AutoStorageIndexBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice.MappedView;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.uranium.Uranium;
import dev.uranium.client.developer.Testing;
import dev.uranium.client.sky.Fog;
import dev.uranium.client.sky.SkyBehindLand;
import dev.uranium.client.view.Zoom;
import dev.uranium.client.vulkan.VulkanAccess;
import dev.uranium.distant.Horizon;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.ExactLists;
import dev.uranium.distant.Islands;
import dev.uranium.distant.KnownLand;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.LandPlants;
import dev.uranium.distant.LandPrograms;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandSource;
import dev.uranium.distant.LandView;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Sight;
import dev.uranium.distant.Hangings;
import dev.uranium.distant.Shapes;
import dev.uranium.distant.Sprouts;
import dev.uranium.generation.trees.FixedTrees;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Choices;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectIterator;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.renderer.MappableRingBuffer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

public final class DistantLand {
   private static final int THREADS = Integer.getInteger("uranium.distant.threads", Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
   private static final int FIRST_THREADS = Math.min(Integer.getInteger("uranium.distant.first", firstThreads(Runtime.getRuntime().availableProcessors())), THREADS);
   private static final int CALM_THREADS = Math.min(Integer.getInteger("uranium.distant.calm", THREADS), THREADS);
   private static final int EARLY_THREADS = Math.min(Integer.getInteger("uranium.distant.early", Math.max(1, THREADS / 2)), THREADS);
   private static final int MILLIS_BETWEEN_CHUNKS = 500;
   private static final boolean USE_SEED = !"false".equals(System.getProperty("uranium.distant.seed"));
   private static final boolean REMEMBER = !"false".equals(System.getProperty("uranium.distant.remember"));
   private static final int UPLOADS_PER_FRAME = 16;
   private static final long NANOS_FOR_UPLOADS = 1500000L;
   private static final long MAX_UPLOAD_NANOS = 6000000L;
   private static final int MILLIS_BETWEEN_LOOKS = 50;
   private static final double WIDER = 1.25;
   private static final int MILLIS_TO_STOP = 5000;
   private static final int HURRY = Integer.getInteger("uranium.distant.hurry", 64);
   private static final boolean SERVER_FIRST = UraniumMixinPlugin.states().isOn("distant.server_first");
   private final GivingWay givingWay = new GivingWay();
   /** Blocks between two pictures that nobody flies. */
   private static final double JUMP = 128.0;
   private @Nullable Vec3 lastAt;
   private static final int FINEST = 4096;
   private static final double PLAIN = 0.87;
   /** How far plants are drawn with holes, as a part of the distance at which a block is as large as a pixel. */
   private static final double SHAPES = 0.15;
   private static final int FEW_PIECES = 16384;
   private static final LandPipelines.Kind[] KINDS = LandPipelines.Kind.values();
   private static final int INFO_BYTES = 176;
   private static final String NAME = "distant";
   private static final Choices CHOICES = UraniumMixinPlugin.states().choices();
   private static final boolean USUALLY_ON = CHOICES.get("distant.land", false);
   private static volatile boolean on = CHOICES.get("distant", USUALLY_ON);
   private static @Nullable DistantLand current;
   private static @Nullable DistantLand early;
   private static @Nullable ClientLevel withoutLand;
   private static boolean broken;
   private static @Nullable BlockStateModelSet brokenWith;
   private @Nullable ClientLevel level;
   private @Nullable Explorer explorer;
   private final BlockStateModelSet models;
   private final KnownLand known;
   private final @Nullable LandSeed seed;
   private final BlockPalette palette;
   private final LandWorkers workers;
   private final @Nullable CompletableFuture<@Nullable LandPrograms> programs;
   private @Nullable LandCard card;
   private @Nullable DistantGpuCuller gpuCuller;
   private long chosenVersion;
   private int maxChosenQuads;
   private final LandMemory memory = new LandMemory(
      LandMemory.budgetMegabytes(VulkanAccess.deviceLocalMemoryMB(), Integer.getInteger("uranium.distant.memory")), Integer.getInteger("uranium.distant.memory") != null
   );
   private final SoftChanges changes = new SoftChanges(this.memory);
   private final NightLights lights = new NightLights();
   private final LandPaints paints = new LandPaints();
   private final RealChunks real = new RealChunks();
   private final LandDraws plain = new LandDraws();
   private final LandDraws holes = new LandDraws();
   private final LandDraws far = new LandDraws();
   private final LandDraws water = new LandDraws();
   private final LandDraws waterHoles = new LandDraws();
   private final MappableRingBuffer realSections = new MappableRingBuffer(() -> "Real sections", 258, 131072);
   private final MappableRingBuffer info = new MappableRingBuffer(() -> "Distant land info", 130, INFO_BYTES);
   private final Long2ObjectOpenHashMap<LandPiece> pieces = new Long2ObjectOpenHashMap();
   /** Only with fixed trees: which lists of trees are exact in the picture or on their way into it, and what is on its way. */
   private @Nullable ExactLists lists;
   private TreeStages.@Nullable Stage stage;
   private TreeStages.@Nullable Stage nextStage;
   private LongOpenHashSet late = new LongOpenHashSet();
   /** With Ultra Trees: what was late once, and what was late once more. */
   private final LongOpenHashSet lateOnce = new LongOpenHashSet();
   private final LongOpenHashSet hopeless = new LongOpenHashSet();
   private int mostLists = TreeStages.MOST;
   private List<LandPiece> chosen = List.of();
   private LandOrder order = new LandOrder();
   private LandOrder spareOrder = new LandOrder();
   private final RealChunks spareReal = new RealChunks();
   private final ExecutorService chooser = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Uranium distant land view").factory());
   private @Nullable LandChoice choice;
   private @Nullable Future<?> choosing;
   private LandWorkers.@Nullable Finished deferred;
   private final LongArrayList arrived = new LongArrayList();
   private final Horizon horizon = new Horizon();
   private boolean[] drawn = new boolean[0];
   private double lookedAtX = Double.NaN;
   private final Motion motion = new Motion();
   private final UltraPause pause = new UltraPause();
   /** Only games that measure something say it in the log. */
   private static final boolean TELLS_PAUSE = System.getProperty("uranium.measure") != null || TreeStages.TELLS;
   /** Whether there was land within 1,024 blocks without its real trees at the last look. */
   private boolean lacksTrees;
   private final SeenTrees seenTrees = new SeenTrees();
   private double lookedAtZ;
   private double lookedAtHeight;
   private static final double MOST_ASIDE = 64.0;
   /** How long the land stays as coarse as the memory made it, in milliseconds. Longer each time when getting finer was a mistake. */
   private static final long STAYS = 3000L;
   private static final long STAYS_LONGEST = 192000L;
   private long stays = STAYS;
   private long finerAt;
   private static final long AFTER_ZOOM = 5000L;
   private long zoomedUntil;
   private int zoomedTurn;
   private static final long STILL_FOR_DETAIL = 2000L;
   private long stillSince;
   private Vec3 lastEye = Vec3.ZERO;
   private final Quaternionf lastFacing = new Quaternionf();
   private float lastScale;
   private int detail;
   private double finest = Double.MAX_VALUE;
   /** So many times it did not fit into its memory and got coarser. */
   private int coarsened;
   /** A block one block away is so many pixels high, without a zoom. */
   private double focal;
   /** In a zoom that needs more memory than there is: how many times coarser the land outside of the picture may be. */
   private double aside = 1.0;
   private double times = 1.0;
   private long sizedAt;
   private final Vector3f direction = new Vector3f();
   private long lookedAt;
   private boolean choseNow;
   private int turn;
   private boolean changed;
   private boolean choiceFailed;
   private final LandAim aim = new LandAim();
   /** When plants that nobody is close to any more can go, see LandChoice. */
   private long lookAgain;
   private boolean complete;
   private boolean finished;
   /** The first view is there. From now on each piece takes its trees from the lists that all levels share, so none of them jumps later. */
   private boolean isSettled;
   private float appeared;
   private boolean fresh = true;
   private long lastFrame;
   private long knownVersion;
   private long markedVersion;
   private int prepared;
   private int chunks;
   private long busyAt;
   private final LandStop stop = new LandStop();
   private final @Nullable PieceStore store;
   private int missingInView;
   private int simpleInView;
   private int simple;
   private float knownShare;
   private final Worth worth = new Worth();
   private float reach;
   private boolean shown;
   private static int opened;
   private int number;
   /** The loading screen waits for the land. The game is paused then, the work on the land isn't. */
   private static volatile boolean awaited;
   private static final LandWait WAIT = new LandWait();

   private DistantLand(@Nullable LandSeed seed, KnownLand known, BlockStateModelSet models, Path folder) {
      this.number = ++opened;
      this.models = models;
      this.known = known;
      this.seed = seed;
      this.palette = new BlockPalette(this.paints);
      this.palette.warmCommon();
      this.workers = new LandWorkers(seed == null ? null : seed.source(), seed == null ? null : seed.plants(), known, this.palette, THREADS);
      this.store = seed == null ? null : PieceStore.open(folder, seed.level(), known, this.paints);
      this.workers.useStore(this.store);
      this.programs = seed == null ? null : seed.programs();
      this.gpuCuller = DistantGpuCuller.tryCreate();
   }

   public static boolean isShown() {
      return current != null && current.shown;
   }

   public static float reach() {
      return isShown() ? current.reach : 0.0F;
   }

   /** Another number for each land that is opened, so for every world and dimension. 0 without land. */
   public static int number() {
      return current == null ? 0 : current.number;
   }

   public static void prepare(@Nullable ViewArea area, ObjectArrayList<RenderSection> visible, CameraRenderState camera, int viewDistance) {
      Minecraft minecraft = Minecraft.getInstance();
      ClientLevel level = minecraft.level;
      if (broken) {
         close();
         if (level != null && minecraft.getModelManager().getBlockStateModelSet() != brokenWith) {
            // The resource packs were loaded again, and with them the shaders.
            broken = false;
            brokenWith = null;
         }
      }

      if (on && !needsVulkan() && !broken && level != null && level != withoutLand) {
         BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
         if (current != null && (current.level != level || current.models != models)) {
            close();
         }

         if (current == null) {
            current = open(minecraft, level, models);
            if (current == null) {
               withoutLand = level;
               return;
            }
         }

         current.frame(area, visible, camera, viewDistance);
      }
   }

   public static void expect(ServerLevel level) {
      if (on && !needsVulkan() && USE_SEED && hasLand(level.dimensionType())) {
         LandSeed.expect(level);
      }
   }

   public static boolean isAwaited() {
      return awaited;
   }

   /** Asked by the loading screen as soon as the world itself is ready. */
   public static boolean waits() {
      awaited = WAIT.goesOn(isComing(), Util.getMillis());
      return awaited;
   }

   /** Whether land around the player is still on its way, in a world of one's own. */
   private static boolean isComing() {
      Minecraft minecraft = Minecraft.getInstance();
      IntegratedServer server = minecraft.getSingleplayerServer();
      if (!isAvailable() || !on || broken || !USE_SEED || server == null || server.isPublished()) {
         return false;
      }

      ClientLevel level = minecraft.level;
      if (level == null || !hasLand(level.dimensionType())) {
         return false;
      }

      return current == null || current.level != level || !current.complete || current.missingInView > 0 || current.workers.left() > 0;
   }

   /** For the bar of the loading screen, from 0 to 1. */
   public static double share() {
      double done = current == null ? 0.0 : (double)current.pieces.size() / Math.max(1, current.pieces.size() + current.workers.left());
      return WAIT.share(done, Util.getMillis());
   }

   /** The world is drawn, with nothing in front of it yet. */
   public static void afterWorld(RenderTarget target, CameraRenderState camera) {
      DistantLand land = isShown() ? current : null;
      if (land != null && land.times <= 1.0) {
         land.aim.forget();
      } else if (land != null && land.missingInView > 0) {
         land.aim.read(target, camera, Util.getMillis(), () -> land.changed = true);
      }
   }

   public static void afterFrame() {
      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft.level == null) {
         awaited = false;
         WAIT.reset();
      }

      if ((current != null || withoutLand != null) && minecraft.level == null) {
         close();
      } else if (current != null && minecraft.isPaused() && !awaited) {
         current.workers.hurry(false);
         current.workers.allow(0);
      }

      LandSeed seed = LandSeed.next();
      if (seed != null || early != null) {
         IntegratedServer server = minecraft.getSingleplayerServer();
         if (early != null && (server != early.seed.level().getServer() || !on || broken)) {
            early.stop();
            early = null;
         }

         if (server == null) {
            LandSeed.forget();
         } else {
            if (seed != null && seed.start() != null && early == null && current == null && on && !broken) {
               ServerLevel level = seed.level();
               KnownLand known = known(minecraft, level.dimension(), level, level.registryAccess());
               early = new DistantLand(LandSeed.find(level), known, minecraft.getModelManager().getBlockStateModelSet(), folder(minecraft, level.dimension(), level));
            }

            if (early != null) {
               early.begin(early.seed.start());
            }
         }
      }
   }

   private static KnownLand known(Minecraft minecraft, ResourceKey<Level> dimension, @Nullable ServerLevel real, RegistryAccess registries) {
      return new KnownLand(
         folder(minecraft, dimension, real), real == null, new RegionStorageInfo("uranium", dimension, "land"), registries.lookupOrThrow(Registries.BIOME),
         real != null && LandPlants.hasChorus(real.getChunkSource().getGenerator())
      );
   }

   private static boolean hasLand(DimensionType type) {
      return !type.hasCeiling() && type.hasSkyLight();
   }

   private static @Nullable DistantLand open(Minecraft minecraft, ClientLevel level, BlockStateModelSet models) {
      if (!hasLand(level.dimensionType())) {
         if (early != null) {
            early.stop();
            early = null;
         }

         return null;
      } else {
         IntegratedServer server = minecraft.getSingleplayerServer();
         ServerLevel real = server == null ? null : server.getLevel(level.dimension());
         DistantLand land = early;
         early = null;
         if (land != null && (real != land.seed.level() || models != land.models)) {
            land.stop();
            land = null;
         }

         if (land == null) {
            land = new DistantLand(
               USE_SEED && real != null ? LandSeed.find(real) : null, known(minecraft, level.dimension(), real, level.registryAccess()), models, folder(minecraft, level.dimension(), real)
            );
            // Without the seed only the dimension says that there is no floor.
            if (land.seed == null) {
               land.workers.setOpen(Islands.isOpen(level.dimension()));
            }
         }

         Uranium.LOGGER.debug("{} pieces of distant land are there, and {} are missing in view", land.pieces.size(), land.missingInView);
         land.level = level;
         land.workers.heights(level.getMinY(), level.getHeight());
         land.explorer = new Explorer(level, land.known);
         return land;
      }
   }

   private static Path folder(Minecraft minecraft, ResourceKey<Level> dimension, @Nullable ServerLevel real) {
      Path gameDir = minecraft.gameDirectory.toPath();
      String dimId = dimension.identifier().toString();
      if (real == null) {
         ServerData address = minecraft.getCurrentServer();
         return LandFolders.serverDimension(gameDir, address == null ? "unknown" : address.ip, dimId);
      } else {
         String name = real.getServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().getFileName().toString();
         return LandFolders.worldDimension(gameDir, name, BiomeManager.obfuscateSeed(real.getSeed()), dimId);
      }
   }

   public static void deleteWorld(@Nullable Path worldPath) {
      Minecraft minecraft = Minecraft.getInstance();
      if (minecraft != null && worldPath != null) {
         LandFolders.deleteWorld(minecraft.gameDirectory.toPath(), worldPath);
      }
   }

   public static void leave(ClientLevel level, LevelChunk chunk) {
      if (REMEMBER && current != null && current.level == level) {
         current.explorer.leave(chunk);
      }
   }

   public static void close() {
      withoutLand = null;
      if (current != null) {
         current.stop();
         current = null;
      }
   }

   private void stop() {
      this.chooser.shutdownNow();
      this.workers.stop();
      if (this.store != null) {
         this.store.close();
      }

      this.palette.close();
      this.closeCard();
      if (this.gpuCuller != null) {
         this.gpuCuller.close();
         this.gpuCuller = null;
      }

      if (this.explorer != null) {
         this.explorer.close();
      } else {
         this.known.close();
      }

      this.memory.close();
      this.paints.close();
      this.lights.close();
      this.info.close();
      this.realSections.close();
      this.plain.close();
      this.holes.close();
      this.far.close();
      this.water.close();
      this.waterHoles.close();
   }

   private static GpuTextureView atlas() {
      return Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView();
   }

   // The numbers that waves() in distant_land.fsh knows.
   private static int filtering() {
      return switch (Minecraft.getInstance().options.textureFiltering().get()) {
         case NONE -> 0;
         case RGSS -> 1;
         case ANISOTROPIC -> 2;
      };
   }

   private double clearWater() {
      double height = Double.isNaN(this.lookedAtHeight) ? 0.0 : this.lookedAtHeight;
      return new LandView(0.0, 0.0, height, 0, Math.max(1, this.detail))
         .nearest(3, Math.max(1.0, Math.min(this.times, this.finest / Math.max(1, this.detail))));
   }

   private void closeCard() {
      if (this.card != null) {
         long end = Util.getMillis() + 5000L;

         while (this.card.isRead() && Util.getMillis() < end) {
            LockSupport.parkNanos(100000L);
         }

         if (!this.card.isRead()) {
            this.card.close();
         }
      }
   }

   private void askCard(boolean maySubmit) {
      if (this.card == null && this.programs != null && this.programs.isDone()) {
         LandPrograms programs = this.programs.join();
         if (programs != null) {
            this.card = new LandCard(programs, this.workers::answer);
            this.workers.use(this.card);
         }
      }

      if (this.card != null) {
         this.card.work(LandCard.share(awaited || this.missingInView > 0, this.simpleInView > 0 || this.stage != null && this.stage.tier <= 1), maySubmit, this.complete);
         if (maySubmit) {
            this.workers.wake();
         }
      }
   }

   private void begin(LandSeed.Start start) {
      Runtime runtime = Runtime.getRuntime();
      long maxHeap = runtime.maxMemory();
      long usedHeap = LandHeap.used();
      boolean pressured = LandWorkers.isHeapPressured(usedHeap, maxHeap);
      this.receive();
      this.askCard(!pressured);
      this.paints.upload();
      Window window = Minecraft.getInstance().getWindow();
      CameraRenderState camera = new CameraRenderState();
      camera.pos = start.eyes();
      camera.orientation.rotationYXZ((float) Math.PI - start.yaw() * (float) (Math.PI / 180.0), -start.pitch() * (float) (Math.PI / 180.0), 0.0F);
      camera.viewRotationMatrix.rotation(new Quaternionf(camera.orientation).conjugate());
      camera.projectionMatrix
         .setPerspective(
            Minecraft.getInstance().options.fov().get().intValue() * (float) (Math.PI / 180.0),
            (float)window.getWidth() / Math.max(1, window.getHeight()),
            1.0F,
            1000.0F
         );
      this.look(camera, Util.getMillis());
      this.workers.watch();
      boolean ready = this.programs == null || this.card != null && this.card.isDecided() || this.programs.isDone() && this.card == null;
      this.workers.hurry(!pressured);
      this.workers.allow(ready ? LandWorkers.heapThreadCap(Workload.limit(EARLY_THREADS), usedHeap, maxHeap) : 0);
   }

   private void frame(@Nullable ViewArea area, ObjectArrayList<RenderSection> visible, CameraRenderState camera, int viewDistance) {
      boolean paused = Minecraft.getInstance().isPaused() && !awaited;
      Runtime runtime = Runtime.getRuntime();
      long maxHeap = runtime.maxMemory();
      long usedHeap = LandHeap.used();
      boolean pressured = LandWorkers.isHeapPressured(usedHeap, maxHeap);
      if (!paused) {
         this.receive();
      }

      this.askCard(!paused && !pressured);
      this.paints.upload();
      int chunkX = SectionPos.blockToSectionCoord(camera.pos.x);
      int chunkZ = SectionPos.blockToSectionCoord(camera.pos.z);
      this.real.update(this.level, area, visible, new Sight(matrix(camera), 1.0), camera.pos, chunkX, chunkZ, viewDistance);
      this.real.soften(this.gpuCuller == null ? 0 : SoftChanges.border());
      if (REMEMBER) {
         this.explorer.update(chunkX, chunkZ, viewDistance);
      }

      BlendedLand.follow();
      this.notice();
      long now = Util.getMillis();
      int seam = viewDistance * 16;
      this.look(camera, now);
      this.chosenVersion += this.changes.finish(now, false) ? 1 : 0;
      this.giveWay(now, paused, usedHeap, maxHeap, pressured);
      LandSource source = this.seed == null ? null : this.seed.source();
      if (source != null) {
         source.calm(now);
      }

      this.stop.look(paused || Testing.isLandStill() ? 0 : this.missingInView, now, () -> this.whyItStops(pressured), this::whoDoesWhat);
      float step = Math.min(1.0F, (float)(now - this.lastFrame) / 1500.0F);
      this.lastFrame = now;
      if (this.fresh && this.complete) {
         this.appeared = 1.0F;
      }

      this.fresh = false;
      this.appeared = Math.clamp(this.complete && this.isWorthIt(camera, seam, now) ? this.appeared + step : this.appeared - step, 0.0F, 1.0F);
      this.reach = Mth.lerp(this.appeared * this.appeared * (3.0F - 2.0F * this.appeared), seam, Math.max(seam, Range.blocks()));
      this.plain.clear();
      this.holes.clear();
      this.far.clear();
      this.water.clear();
      this.waterHoles.clear();
      if (!this.shown) {
         if (this.gpuCuller != null) {
            this.gpuCuller.skipFrame();
            this.gpuCuller.invalidateHistory();
         }
      } else {
         LandMatrix matrix = this.landMatrix(camera);
         int most;
         if (this.gpuCuller != null) {
            most = Math.max(this.maxChosenQuads, this.changes.mostQuads());
            if (most == 0) {
               this.gpuCuller.skipFrame();
               this.gpuCuller.invalidateHistory();
               return;
            }

            double allReal = (this.real.reach() + 2) * 16;
            double allPlain = 0.87 * Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0;
            this.gpuCuller.prepareFrame(this.chosen, this.changes.leaving(), this.order, this.changes.isBusy(), this.chosenVersion, this.real, camera, this.level, allReal, allPlain, this.memory, matrix);
         } else {
            this.chooseDraws(camera);
            most = Math.max(Math.max(this.plain.most(), this.holes.most()), Math.max(this.far.most(), Math.max(this.water.most(), this.waterHoles.most())));
            if (most == 0) {
               return;
            }
         }

         this.lights.update(this.chosen, this.chosenVersion);
         RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(6 * Math.max(most, this.lights.count()));
         this.info.rotate();

         try (MappedView view = this.info.currentBuffer().map(false, true)) {
            FogData fog = camera.fogData;
            float atSeam = Math.clamp((seam - fog.environmentalStart) / Math.max(1.0F, fog.environmentalEnd - fog.environmentalStart), 0.0F, 1.0F);
            ByteBuffer data = view.data();
            Std140Builder.intoBuffer(data)
               .putMat4f(matrix.matrix())
               .putVec4(seam, this.reach, atSeam, Testing.showsDetail() ? 1.0F : 0.0F)
               .putIVec4(chunkX, chunkZ, this.real.reach(), this.level.getMinSectionY())
               .putVec4(this.palette.waterOpacity(), matrix.clearWater(), 0.039215688F, matrix.wider())
               .putIVec4(filtering(), atlas().mipLevels() - 1, Haze.length(), Haze.most())
               .putVec4(SoftChanges.clocks(now, this.real.isChanging()))
               .putVec4(
                  LandShading.strength(),
                  LandShading.withoutCorners(),
                  (float)(Math.max(1, this.detail) * Math.max(1.0, Math.min(this.times, this.finest / Math.max(1, this.detail)))),
                  Double.isNaN(this.lookedAtHeight) ? 0.0F : (float)this.lookedAtHeight
               )
               .putVec4(Haze.sea(), 1.0F / Haze.HEIGHT, (float)camera.pos.y, 0.0F);
         }

         this.realSections.rotate();

         try (MappedView view = this.realSections.currentBuffer().map(false, true)) {
            this.real.write(view.data());
         }
      }
   }

   private LandMatrix landMatrix(CameraRenderState camera) {
      Matrix4f proj = VulkanAccess.levelProjection(camera.projectionMatrix, new Matrix4f());
      Matrix4f mvp = new Matrix4f(proj).mul(RenderSystem.getModelViewMatrixCopy());
      mvp.m02(mvp.m02() * 0.9999F);
      mvp.m12(mvp.m12() * 0.9999F);
      mvp.m22(mvp.m22() * 0.9999F);
      mvp.m32(mvp.m32() * 0.9999F);

      float wider = 0.2F / Math.max(1.0F, Math.abs(proj.m11()) * Minecraft.getInstance().getWindow().getHeight());
      return LandMatrix.of(mvp, camera.pos, wider, (float)this.clearWater());
   }

   /** The first of these that holds is most likely the reason. All numbers come after it, in case it is another one. */
   private String whyItStops(boolean pressured) {
      String why;
      if (pressured) {
         why = "Java's memory is full";
      } else if (this.deferred != null || this.finest <= this.detail) {
         why = "far land's memory on the graphics card is full";
      } else if (this.workers.isEveryoneBusy()) {
         why = "all threads are busy";
      } else {
         why = this.card != null && this.card.isBusy() ? "the graphics card is slow" : "reason not known";
      }

      return why + " (" + LandHeap.report() + ", " + this.memory.usedMegabytes() + " of " + this.memory.budgetMegabytes() + " MB on the graphics card, " + this.workers.state()
         + (this.card == null ? "" : ", " + this.card) + ", detail " + this.detail + ", zoom " + Math.round(this.times * 10.0) / 10.0 + ")";
   }

   /** For the log when land stands still, see LandStop. */
   private List<String> whoDoesWhat() {
      List<String> lines = new ArrayList<>(this.workers.doing());
      lines.add(
         "The choice of what is shown " + (this.choice == null ? "is made" : this.choosing.isDone() ? "is ready and waits for the next frame" : "is still under way")
            + ", the last one began " + (Util.getMillis() - this.lookedAt) + " ms ago" + (this.deferred == null ? "" : ", and a piece waits for it")
      );
      return lines;
   }

   private void giveWay(long now, boolean paused, long usedHeap, long maxHeap, boolean pressured) {
      this.workers.watch();
      if (paused) {
         this.workers.hurry(false);
         this.workers.allow(0);
      } else {
         int chunks = this.level.getChunkSource().getLoadedChunksCount();
         if (chunks != this.chunks || !Minecraft.getInstance().levelRenderer.hasRenderedAllSections()) {
            this.chunks = chunks;
            this.busyAt = now;
         }

         GivingWay.Rule rule = GivingWay.Rule.here(SERVER_FIRST, FixedTrees.isActive());
         boolean givesWay = !awaited && rule != GivingWay.Rule.NONE && this.givesWay(rule);
         this.workers.hurry(ServerFirst.mayHurry(!pressured && (!this.complete || !LandChoice.ONCE && this.missingInView > HURRY), givesWay));
         int wanted = Workload.limit(
            awaited ? THREADS : now - this.busyAt >= 500L ? (this.missingInView > 0 ? THREADS : CALM_THREADS) : (this.missingInView == 0 && this.finished ? 1 : FIRST_THREADS)
         );
         this.workers.allow(LandWorkers.heapThreadCap(GivingWay.threads(rule, wanted, givesWay, Runtime.getRuntime().availableProcessors()), usedHeap, maxHeap));
      }
   }

   /** While chunks still come in. More of them make land sooner but take the processor from the chunks and the pictures, measured with 4 to 30 threads. */
   static int firstThreads(int processors) {
      return Math.max(1, processors / 2 - 2);
   }

   /** Only for the game's own server: chunks of another one aren't made on this processor. */
   private boolean givesWay(GivingWay.Rule rule) {
      Minecraft game = Minecraft.getInstance();
      if (game.getSingleplayerServer() == null) {
         return false;
      }

      if (game.player == null) {
         return this.givingWay.givesWay(rule, System.nanoTime(), serverDelay(), false, false);
      }

      Vec3 at = game.player.position();
      Vec3 moves = game.player.getRootVehicle().getDeltaMovement();
      double speed = moves.horizontalDistance() * 20.0;
      boolean jumped = this.lastAt != null && this.lastAt.distanceToSqr(at) > JUMP * JUMP;
      this.lastAt = at;
      boolean isShort = speed > ServerFirst.FAST && this.isShort(at, moves, ServerFirst.ahead(speed, game.options.getEffectiveRenderDistance()));
      return this.givingWay.givesWay(rule, System.nanoTime(), serverDelay(), jumped || speed > ServerFirst.FAST, isShort);
   }

   /** Whether a chunk under the player or on the way ahead isn't there. */
   private boolean isShort(Vec3 at, Vec3 moves, double far) {
      double step = 16.0 / moves.horizontalDistance();

      for (double way = 0.0; way * moves.horizontalDistance() <= far; way += step) {
         if (!this.level.getChunkSource().hasChunk(Mth.floor(at.x + moves.x * way) >> 4, Mth.floor(at.z + moves.z * way) >> 4)) {
            return true;
         }
      }

      return false;
   }

   /** How late the next tick of the game's own server is, 0 without one. */
   private static long serverDelay() {
      IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
      return server != null && server.isReady() ? Util.getNanos() - server.getNextTickTime() : 0L;
   }

   private boolean isWorthIt(CameraRenderState camera, int seam, long now) {
      if (this.seed == null && Fog.isShown()) {
         if (this.choseNow) {
            double all = 0.0;
            double known = 0.0;
            LandView view = new LandView(camera.pos.x, camera.pos.z, 0.0, Range.blocks(), this.detail);

            for (LandPiece piece : this.chosen) {
               int level = LandView.level(piece.key);
               double distance = view.distance(level, LandView.tileX(piece.key), LandView.tileZ(piece.key));
               if (distance < 2 * seam && !this.real.isBuilt(piece.key)) {
                  double area = 1L << 2 * level;
                  all += area;
                  known += piece.shape.count() > 0 ? area : 0.0;
               }
            }

            this.knownShare = all == 0.0 ? this.knownShare : (float)(known / all);
         }

         return this.worth.update(this.knownShare, now);
      } else {
         return true;
      }
   }

   private void notice() {
      long version = this.known.version();
      if (version != this.knownVersion) {
         this.knownVersion = version;
         this.changed = true;
      }
   }

   // Only on the thread of the chooser, because there are many pieces.
   private void markOld(Long2ObjectOpenHashMap<LandPiece> pieces) {
      long version = this.known.version();
      if (version != this.markedVersion) {
         this.markedVersion = version;
         ObjectIterator var4 = pieces.values().iterator();

         while (var4.hasNext()) {
            LandPiece piece = (LandPiece)var4.next();
            if (!piece.old && this.known.changedAt(piece.key) > piece.version) {
               piece.old = true;
            }
         }
      }
   }

   /** Into the picture, in the place of the one that was there. */
   private void show(LandPiece piece) {
      LandPiece old = (LandPiece)this.pieces.get(piece.key);
      this.arrived.add(piece.key);
      if (old != null && old.losesTreesTo(piece) && old.refused < 3) {
         // The same rule as LandChoice.takesTreesAway. It is asked for again, and then with trees.
         old.refused++;
         this.remove(piece);
         return;
      }

      if (piece.exactMask != 0 && !piece.withoutTrees) {
         this.lateOnce.remove(piece.key);
         this.hopeless.remove(piece.key);
      }

      LandPiece before = (LandPiece)this.pieces.put(piece.key, piece);
      if (before != null) {
         before.next = piece;
         piece.refused = piece.isBareOfTrees() && before.isBareOfTrees() && before.refused > 0 ? before.refused + 1 : 0;
         piece.used = before.used;
         piece.drawnAt = before.drawnAt;
         piece.waitsSince = before.waitsSince;
         piece.waitedAt = before.waitedAt;
         piece.plantedUntil = before.plantedUntil;
         piece.hungUntil = before.hungUntil;
         int at = before.place;
         // One that isn't chosen has an old number, or none.
         if (at < this.chosen.size() && this.chosen.get(at) == before) {
            this.chosen.set(at, piece);
            piece.place = at;
            if (this.gpuCuller != null && this.shown) {
               this.changes.replaced(before, piece, Util.getMillis());
            }

            this.order.change(at, piece);
            this.chosenVersion++;
            this.maxChosenQuads = Math.max(this.maxChosenQuads, piece.shape.count());
         }

         this.remove(before);
      }
   }

   private void receive() {
      long start = System.nanoTime();
      int i = 0;

      while (true) {
         if (i > 0) {
            long spent = System.nanoTime() - start;
            // Once there is land everywhere, taking in finer land must not be felt.
            if (spent >= (this.complete && !awaited ? 1000000L : 6000000L) || !awaited && i >= 16 && spent >= 1500000L) {
               return;
            }
         }

         LandWorkers.Finished finished = this.deferred;
         if (finished != null) {
            this.deferred = null;
         } else {
            finished = this.workers.poll();
         }

         if (finished == null) {
            return;
         }

         long key = finished.key();
         LandQuads shape = finished.quads();
         int first = shape.count() == 0 ? 0 : this.memory.add(shape, LandView.tileX(key), LandView.tileZ(key), LandView.level(key));
         if (first < 0) {
            // What is kept only for a soft change has to go first.
            this.chosenVersion += this.changes.finish(Util.getMillis(), true) ? 1 : 0;
            this.adopt(false);
            if (this.choice != null) {
               // Nobody knows yet what the choice on its way wants. Whatever is given away now could be missing in it, for example when the player turns back.
               // look begins no other choice before this piece is in.
               this.deferred = finished;
               return;
            }

            this.forget(this.turn);
            first = this.memory.add(shape, LandView.tileX(key), LandView.tileZ(key), LandView.level(key));
            if (first < 0) {
               // What only waits would take the place of what is seen.
               while (this.stage != null && (!this.stage.held.isEmpty() || this.nextStage != null)) {
                  this.showStage();
               }

               this.getCoarser();
               return;
            }
         }

         LandPiece piece = new LandPiece(key, shape, first, finished.version(), finished.quick(), finished.byCard(), finished.isAlone());
         piece.isLonely = finished.isLonely();
         piece.exactMask = finished.exactMask();
         piece.lacksBuilding = finished.lacksBuilding();
         piece.withoutTrees = finished.withoutTrees();
         piece.isGuessed = finished.isGuessed();
         piece.calm = finished.calm();
         piece.blend = finished.blend();
         piece.lit = finished.lit();
         piece.shaded = finished.shaded();
         piece.old = this.isOutdated(piece);
         // Otherwise adopt takes it for an old one and throws it away, if it arrives while a choice is being made.
         piece.used = this.turn - 2;
         piece.planted = finished.planted() && !finished.quick();
         piece.hung = finished.hung() && !finished.quick();
         piece.isBare = finished.isBare();
         if (this.stage != null && this.stage.takes(key, piece.exactMask) && this.pieces.containsKey(key)) {
            this.stage.movedAt = Util.getMillis();
            this.remove(this.stage.held.put(key, piece));
         } else if (this.nextStage != null && !this.stage.redraw.contains(key) && this.nextStage.takes(key, piece.exactMask) && this.pieces.containsKey(key)) {
            this.remove(this.nextStage.held.put(key, piece));
         } else if (this.lists != null && !piece.quick && piece.exactMask != 0 && UltraTrees.works() && !this.pause.isOn() && (piece.exactMask & ~TreeStages.mask(this.lists, key)) != 0 && this.pieces.containsKey(key)) {
            // It was begun for a stage that went on without it. The pieces beside it don't have these trees yet, so it comes with a later one.
            this.arrived.add(key);
            this.remove(piece);
         } else {
            if (this.stage != null && TreeStages.TELLS) {
               this.stage.others.put(key, "mask %x quick %b alone %b lacks %b".formatted(piece.exactMask, piece.quick, piece.isAlone, piece.lacksBuilding));
            }

            this.show(piece);
         }

         this.changed = true;
         this.stop.arrived(Util.getMillis());
         i++;
      }
   }

   /** Whether the land or a setting has changed since this piece was made. What waits for its stage is asked again when it is shown: those that mark outdated pieces only see what is shown. */
   private boolean isOutdated(LandPiece piece) {
      int level = LandView.level(piece.key);
      return this.known.changedAt(piece.key) > piece.version || level >= LandSource.FIRST_PAINTED && piece.calm != CalmColors.isOn() || BlendedColors.isOld(piece.blend, level)
         || piece.lit != Lamps.isOn() && piece.shape.isLit() || isWrong(piece);
   }

   private long toldAt;

   /** For tests, once a second: what the choice asks for, and how far the stage is. */
   private void tell(LandChoice choice) {
      long now = Util.getMillis();
      if (now - this.toldAt < 1000L) {
         return;
      }

      this.toldAt = now;
      TreeStages.Stage is = choice.stage;
      int lacking = 0;
      int gone = 0;

      if (is != null) {
         for (long key : is.keys) {
            lacking += !is.held.containsKey(key) && choice.alive.contains(key) ? 1 : 0;
            gone += choice.alive.contains(key) ? 0 : 1;
         }
      }

      Uranium.LOGGER.info("Look at trees: moving {}, fresh {}, missing in view {}, close {}, first {}, simple in view {}, exact {}, all keys {}, unlike {}, waiting {}, most {}; {}", choice.isMoving(), choice.isFresh, choice.missingInView, choice.closeInView, choice.first, choice.simpleInView,
         choice.exact.size(), choice.keys.length, choice.inexact.size(), choice.expected.size(), this.mostLists,
         is == null ? "no stage" : "stage tier %d of %d lists, %d pieces, %d came, %d lacking, %d not shown now, %d joining, %d ms, moved %d ms ago".formatted(is.tier, is.added, is.keys.length, is.held.size(), lacking, gone, choice.joining.size(), is.begunAt == 0L ? 0 : now - is.begunAt, is.movedAt == 0L ? 0 : now - is.movedAt));
   }

   private void takeStages(LandChoice choice) {
      if (TreeStages.TELLS && UltraTrees.works()) {
         this.tell(choice);
      }

      TreeStages.Stage stage = choice.stage;
      TreeStages.Stage next = choice.nextStage;
      // It was shown while the choice was made.
      if (stage != null && stage.isOver) {
         stage = next;
         next = null;
      }

      if (stage != null && stage.isOver) {
         stage = null;
      }

      for (TreeStages.Stage before : new TreeStages.Stage[]{this.stage, this.nextStage}) {
         if (before != null && before != stage && before != next) {
            // Given up for another one. What had arrived is in no picture.
            before.isOver = true;

            for (LandPiece piece : before.held.values()) {
               this.remove(piece);
            }
         }
      }

      this.stage = stage;
      this.nextStage = next;
      this.lists = stage == null ? choice.lists : stage.lists;
      this.workers.exactLists(this.lists, stage, next);
      this.showForgotten(stage);
      this.showForgotten(next);
   }

   /**
    * What waits for its stage while the piece it would take the place of is forgotten, because the player was away: there may be nothing in that place now, so it is shown at once. Before, such
    * a place counted as made for good, nobody made it again, and no stage could end while it was missing in the picture.
    */
   private void showForgotten(TreeStages.@Nullable Stage stage) {
      if (stage == null) {
         return;
      }

      for (LandPiece piece : List.copyOf(stage.held.values())) {
         if (!this.pieces.containsKey(piece.key)) {
            stage.held.remove(piece.key);
            piece.old |= this.isOutdated(piece);
            this.show(piece);
            // It is only drawn once a choice takes it.
            this.changed = true;
         }
      }
   }

   /** What must not be made again: it has arrived since the choice began, or waits for the rest of its stage. */
   private LongList withHeld() {
      if (this.stage == null) {
         return this.arrived;
      }

      LongArrayList all = new LongArrayList(this.arrived);
      all.addAll(this.stage.held.keySet());
      if (this.nextStage != null) {
         all.addAll(this.nextStage.held.keySet());
      }

      return all;
   }

   /** For tests: what a stage was like, and which of its pieces never came. */
   private void tell(TreeStages.Stage stage) {
      StringBuilder text = new StringBuilder();
      int lacking = 0;

      for (long key : stage.keys) {
         LandPiece piece = this.pieces.get(key);
         if (piece != null && !stage.held.containsKey(key) && lacking++ < 6) {
            text.append("; level %d at %d %d wants %x has %x quick %b lonely %b alone %b lacks %b old %b, last came %s, %s".formatted(LandView.level(key), LandView.tileX(key), LandView.tileZ(key),
               TreeStages.mask(stage.lists, key), piece.exactMask, piece.quick, piece.isLonely, piece.isAlone, piece.lacksBuilding, piece.old, stage.others.get(key), this.workers.about(key)));
         }
      }

      Uranium.LOGGER.info("Stage of trees: tier {}, {} lists now, {} pieces, {} came, {} lacking, {} ms{}", stage.tier, stage.lists.size(), stage.keys.length, stage.held.size(), lacking, Util.getMillis() - stage.begunAt, text);
   }

   /** With Ultra Trees: whether the stage goes on without what did not come, see TreeStages.Stage.shrink. */
   private boolean shrinkStage(LandChoice choice) {
      List<LandPiece> dropped = this.stage.shrink(this.pieces, choice.alive, Util.getMillis());
      if (dropped == null) {
         return false;
      }

      dropped.forEach(this::remove);
      this.lists = this.stage.lists;
      this.workers.exactLists(this.lists, this.stage, this.nextStage);
      this.changed = true;
      return true;
   }

   /** All pieces of the stage come into the picture at once. They are on the graphics card already. */
   private void showStage() {
      TreeStages.Stage stage = this.stage;
      stage.isOver = true;
      if (stage.tier <= 1 && !stage.held.isEmpty()) {
         // One far away, or one that nothing came for, brings no trees to where they are missing.
         this.pause.finished();
      }

      this.stage = this.nextStage;
      this.nextStage = null;
      if (this.stage != null) {
         this.stage.follow(Util.getMillis());
         this.lists = this.stage.lists;
      }

      if (TreeStages.TELLS) {
         this.tell(stage);
      }

      this.late = TreeStages.late(stage, this.pieces);

      for (long key : stage.gone) {
         if (this.late.contains(key) && !this.lateOnce.add(key)) {
            this.hopeless.add(key);
         }
      }

      this.mostLists = TreeStages.most(stage, this.mostLists, Util.getMillis());

      for (LandPiece piece : stage.held.values()) {
         // Explored land can have changed while it waited.
         piece.old |= this.isOutdated(piece);
         this.show(piece);
      }

      this.changed = true;
   }

   private void getCoarser() {
      this.coarsened++;
      if (this.times > 1.0 && this.aside < MOST_ASIDE) {
         // What nobody looks at goes first, and at once by so much that it helps.
         this.aside *= 4.0;
         Uranium.LOGGER.info("Distant land needs more than {} MB in this zoom. It gets {} times coarser outside of the picture", this.memory.budgetMegabytes(), Math.round(this.aside));
         this.lookedAtX = Double.NaN;
         this.sizedAt = Util.getMillis();
         return;
      }

      if (this.finerAt != 0L) {
         this.stays = Math.min(STAYS_LONGEST, 4L * this.stays);
         this.finerAt = 0L;
      }

      this.finest = Math.max(32.0, Math.min(this.finest, this.detail * Math.max(1.0, this.times)) * 0.75);
      this.detail = (int)Math.min(this.detail, this.finest);
      Uranium.LOGGER.info("Distant land needs more than {} MB. It gets coarser: {}", this.memory.budgetMegabytes(), Math.round(this.finest));
      this.lookedAtX = Double.NaN;
      this.sizedAt = Util.getMillis();
   }

   private void getFiner(long now) {
      if (this.finest < 4096.0 && now - this.sizedAt >= this.stays && !this.changed && this.missingInView == 0) {
         this.sizedAt = now;
         int pages = 0;
         ObjectIterator var4 = this.pieces.values().iterator();

         while (var4.hasNext()) {
            LandPiece piece = (LandPiece)var4.next();
            pages += piece.used == this.turn ? LandMemory.pages(piece.shape) : 0;
         }

         if (this.memory.isRoomyWith(pages)) {
            this.finest = this.finest / 0.75;
            this.finerAt = now;
         }
      }
   }

   private void remove(@Nullable LandPiece piece) {
      if (piece != null && piece.shape.count() > 0 && !this.changes.keeps(piece)) {
         this.memory.remove(piece.first, piece.shape);
      }
   }

   private void forget(int turn) {
      this.pieces.values().removeIf(piece -> {
         if (piece.used >= turn) {
            return false;
         }

         this.remove(piece);
         piece.gone = !piece.isLeft;
         return true;
      });
   }

   private void look(CameraRenderState camera, long now) {
      this.motion.at(camera.pos.x, camera.pos.z, now);
      this.choseNow = this.adopt(false);
      if (this.pause.look(UltraTrees.works(), this.motion.speed(), this.motion.hasJumped(), this.lacksTrees, this.choice == null && this.seenTrees.wasWhole, now)) {
         this.lookedAtX = Double.NaN;
         if (TELLS_PAUSE) {
            Uranium.LOGGER.info("Ultra Trees {} at {} s", this.pause.isOn() ? "REST" : "GO ON", now / 1000.0);
         }
      }

      // The view can move while a choice is on its way, and pieces can arrive while the view stands still.
      float scale = Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0F;
      if (scale != this.lastScale || !camera.pos.equals(this.lastEye) || !camera.orientation.equals(this.lastFacing)) {
         this.lastScale = scale;
         this.lastEye = camera.pos;
         this.lastFacing.set(camera.orientation);
         this.stillSince = now;
      }

      // A finished piece that waits for the choice before goes in first, otherwise there would always be another choice to wait for.
      if (this.choice == null && this.deferred == null && (!Testing.isLandStill() || this.chosen.isEmpty())) {
         double height = Math.max(0.0, camera.pos.y - 200.0);
         boolean moved = !(Math.abs(camera.pos.x - this.lookedAtX) + Math.abs(camera.pos.z - this.lookedAtZ) + Math.abs(height - this.lookedAtHeight) < 8.0);
         double closer = Zoom.times(camera.projectionMatrix.m11());
         double pixels = scale / closer;
         this.focal = pixels;
         if (closer == 1.0 ? this.times != 1.0 : Math.abs(closer / this.times - 1.0) > 0.25) {
            this.finest = Double.MAX_VALUE;
            this.stays = STAYS;
            this.finerAt = 0L;
            this.aside = closer == 1.0 ? 1.0 : this.aside;
            this.zoomedUntil = closer == 1.0 ? now : 0L;
            this.zoomedTurn = this.turn;
         }

         if (this.zoomedUntil != 0L && now - this.zoomedUntil > AFTER_ZOOM) {
            // What only the zoom needed. Not at once: many zoom in again after a moment.
            this.zoomedUntil = 0L;
            this.forget(this.zoomedTurn + 1);
         }

         this.getFiner(now);
         int wanted = (int)Math.clamp(pixels / Detail.most(), 32.0, Math.min(4096.0, this.finest));
         boolean zoomed = wanted > this.detail * 1.25F
            || wanted < this.detail * 0.8F
            || closer != this.times && (closer == 1.0 || Math.abs(closer / this.times - 1.0) > 0.25);
         // Keep small changes cheap while moving. At rest the same field of view should give the same detail.
         boolean settle = closer == 1.0 && wanted != this.detail && now - this.stillSince >= STILL_FOR_DETAIL;
         Vector3f direction = new Vector3f(0.0F, 0.0F, -1.0F).rotate(camera.orientation);
         boolean turned = (this.times > 1.0 || this.workers.left() > 0) && direction.distance(this.direction) * this.times > 0.1F;
         if (this.lookAgain != 0L && now > this.lookAgain || this.workers.hasDropped()) {
            this.changed = true;
         }

         if (moved || zoomed || settle || (this.changed || turned) && now - this.lookedAt >= 50L) {
            if (zoomed || settle || this.detail == 0) {
               this.detail = wanted;
               this.times = closer;
            }

            this.direction.set(direction);
            this.lookedAtX = camera.pos.x;
            this.lookedAtZ = camera.pos.z;
            this.lookedAtHeight = height;
            this.lookedAt = now;
            this.changed = false;
            this.arrived.clear();
            this.spareReal.copy(this.real);
            Long2ObjectOpenHashMap<LandPiece> pieces = this.pieces.clone();
            Shapes.look(camera.pos.x, camera.pos.z, height, pixels * this.times);
            LandChoice choice = new LandChoice(
               pieces,
               this.spareReal,
               camera.pos,
               new Sight(matrix(camera), 1.25),
               new Sight(matrix(camera), 0.5),
               new LandView(camera.pos.x, camera.pos.z, height, Range.blocks(), this.detail),
               Math.min(this.times, this.finest / this.detail),
               this.aside,
               ++this.turn,
               this.spareOrder,
               this.seed == null ? 0.0 : 1.25 * plants(camera),
               now
            );
            boolean needsNone = !LandChoice.ONCE || UltraTrees.works();
            this.lists = this.lists == null && this.seed != null && LandPlants.hasExact(0) && needsNone ? ExactLists.NONE : this.lists;
            choice.near = this.pause.isOn() ? null : choice.near;
            choice.aims = this.times > 1.0 ? this.aim.places() : null;
            choice.lists = this.lists;
            choice.stage = this.stage;
            choice.seen = this.seenTrees;
            choice.hasJumped = this.motion.takeJump();
            choice.aheadX = this.motion.aheadX();
            choice.aheadZ = this.motion.aheadZ();
            choice.nextStage = this.nextStage;
            choice.isStageMoving = this.stage == null || this.stage.isMoving(now);
            choice.mayOverlap = this.stage != null && this.stage.isEnding();
            choice.late = this.late;
            choice.hopeless = this.hopeless.clone();
            choice.mostLists = this.mostLists;
            this.choice = choice;
            this.choosing = this.chooser.submit(() -> {
               this.markOld(pieces);
               choice.make();
            });
         }
      }
   }

   private boolean adopt(boolean wait) {
      LandChoice choice = this.choice;
      if (choice != null && (wait || this.choosing.isDone())) {
         try {
            this.choosing.get();
         } catch (ExecutionException e) {
            // Mostly a moment without memory. The picture stays as it is, and the next look chooses again.
            if (!this.choiceFailed) {
               this.choiceFailed = true;
               Uranium.LOGGER.error("Could not choose distant land", e.getCause());
            }

            this.choice = null;
            this.changed = true;
            // Otherwise what is still drawn would count as unused since this choice, and could lose its memory.
            this.turn--;
            return false;
         } catch (InterruptedException e) {
            throw new IllegalStateException("Could not choose distant land", e);
         }

         this.choice = null;
         this.spareOrder = this.order;
         this.order = choice.order;
         List<LandPiece> before = this.chosen;
         this.chosen = choice.chosen;
         int mostQuads = choice.mostQuads;

         for (int i = 0; i < this.chosen.size(); i++) {
            LandPiece piece = this.chosen.get(i);
            if (piece.next != null) {
               while (piece.next != null) {
                  piece = piece.next;
               }

               piece.used = Math.max(piece.used, this.turn);
               // It came while the choice was being made, and that one wrote it only into the piece before.
               piece.drawnAt = Math.max(piece.drawnAt, this.turn);
               this.chosen.set(i, piece);
               this.order.change(i, piece);
               mostQuads = Math.max(mostQuads, piece.shape.count());
            }

            if (piece.gone) {
               // Its memory belongs to another piece by now.
               LandPiece nothing = new LandPiece(piece.key, LandQuads.none(), 0, piece.version, false, false);
               this.chosen.set(i, nothing);
               this.order.change(i, nothing);
               piece = nothing;
            }

            piece.place = i;
         }

         if (this.gpuCuller != null && this.shown) {
            this.changes.chosen(before, this.chosen, Util.getMillis());
         }

         this.chosenVersion++;
         this.maxChosenQuads = mostQuads;
         this.missingInView = choice.missingInView;
         this.simpleInView = choice.simpleInView;
         this.simple = choice.simple;
         this.lacksTrees = choice.lacksCloseTrees();
         this.complete = this.complete | choice.complete;
         this.finished = this.finished | choice.finished;
         this.isSettled = choice.isCalm || this.isSettled && !choice.isFresh;
         this.workers.settle(this.isSettled);
         this.workers.view(choice.hasView, choice.trees, choice.repairs);
         this.workers.stand(choice.whole);
         this.workers.build(choice.building);
         this.workers.exact(choice.exact);
         this.workers.near(choice.near);
         this.takeStages(choice);
         if (this.stage != null && this.stage == choice.stage) {
            this.stage.join(choice.joining);
            this.stage.expect(choice.expected);
            this.stage.isUltra |= choice.near != null;
         }

         if (choice.near == null && this.stage != null && this.stage.isUltra) {
            // Ultra Trees rest or were switched off. A piece that isn't drawn can wait in this stage, and without them its place counts as missing until it comes. No stage goes on while something is
            // missing, so this one would never end.
            this.showStage();
         }

         this.workers.want(choice.first, choice.aimed, choice.keys, choice.quick, choice.planted, choice.hung, this.withHeld());
         if (this.stage != null && this.missingInView > 0 && !choice.knowsStage) {
            this.stage.rest(Util.getMillis());
         }

         if (this.stage != null && choice.knowsStage && this.stage.isDone(choice.alive, Util.getMillis()) && !(choice.near != null && this.shrinkStage(choice))) {
            this.showStage();
         }

         this.lookAgain = choice.again;
         if (this.stage != null) {
            // Its limits are only asked after a choice, and there is none while the player stands still and nothing arrives.
            long next = this.stage.lookAt(Util.getMillis());
            this.lookAgain = this.lookAgain == 0L ? next : Math.min(this.lookAgain, next);
         }

         // It looks at every piece there is, so not each time. What a new piece needs at once, receive gives back itself.
         if (this.turn % 8 == 0
            && (this.memory.usedMegabytes() > this.memory.budgetMegabytes() / 2 || this.pieces.size() > Math.max(FEW_PIECES, 2 * this.chosen.size()))) {
            this.forget(this.turn - 100);
         }

         return true;
      } else {
         return false;
      }
   }

   /**
    * From this many blocks on a block is so small in the picture that small plants don't have their real shape, see Sprouts. A zoom moves it further away.
    * distant_land.vsh works out the same number from the size of a pixel.
    */
   private static double plants(CameraRenderState camera) {
      return Sprouts.ON || Hangings.ON ? SHAPES * PLAIN * Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0 : 0.0;
   }

   private static Matrix4f matrix(CameraRenderState camera) {
      return new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix);
   }

   private void chooseDraws(CameraRenderState camera) {
      LandOrder order = this.order;
      double x = camera.pos.x - order.originX();
      double y = camera.pos.y;
      double z = camera.pos.z - order.originZ();
      double moved = Math.sqrt(x * x + z * z);
      int size = order.size();
      order.look(new Sight(matrix(camera), 1.0), x, y, z);
      if (this.drawn.length < size) {
         this.drawn = new boolean[size + size / 2];
      }

      Arrays.fill(this.drawn, 0, size, false);
      this.horizon.clear();
      boolean hiding = !this.level.getBlockState(BlockPos.containing(camera.pos)).isSolidRender();
      double allReal = (this.real.reach() + 2) * 16 + moved;
      double allPlain = 0.87 * Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0;
      Vector3f ahead = new Vector3f(0.0F, 0.0F, -1.0F).rotate(camera.orientation);
      int ended = 0;
      for (int place = 0; place < size; place++) {
         if (order.isInView(place)) {
            double minX = order.minX[place] - x;
            double minZ = order.minZ[place] - z;
            double maxX = order.maxX[place] - x;
            double maxZ = order.maxZ[place] - z;
            double bottom = order.bottom[place] - y;
            double top = order.top[place] - y;

            for (double nearest = order.nearest(place) - 2.0 * moved - 1.0; hiding && ended < size && order.far[order.ending[ended]] <= nearest; ended++) {
               int before = order.ending[ended];
               if (this.drawn[before]) {
                  this.horizon.add(order.minX[before] - x, order.minZ[before] - z, order.maxX[before] - x, order.maxZ[before] - z, order.floor[before] - y);
               }
            }

            LandPiece piece = this.chosen.get(order.piece[place]);
            LandQuads shape = piece.shape;
            if (shape.count() != 0 && (!hiding || !this.horizon.hides(minX, minZ, maxX, maxZ, top))) {
               boolean far = order.near[place] > allReal;
               int covers = far ? 0 : this.real.covers(piece.key, false, 0);
               if (covers != 2) {
                  // It still hides what is behind it, whoever hides it.
                  this.drawn[place] = covers == 0;
                  boolean seam = covers == 1 || !far && shape.seams() > 0 && this.real.covers(piece.key, false, 1) > 0;
                  LandDraws draws = this.plain;
                  if (covers != 0 || shape.hasShapes() || shape.hasHangings() && order.near[place] < SHAPES * allPlain) {
                     draws = this.holes;
                  } else if (far) {
                     double depth = Math.min(ahead.x * minX, ahead.x * maxX)
                        + Math.min(ahead.y * bottom, ahead.y * top)
                        + Math.min(ahead.z * minZ, ahead.z * maxZ);
                     draws = depth > allPlain ? this.far : this.plain;
                  }

                  if (bottom < 0.0) {
                     (covers == 0 ? this.water : this.waterHoles).add(piece.first * 128 + shape.start(7), shape.start(8) - shape.start(7));
                  }

                  int start = -1;

                  for (int direction = 0; direction <= 7; direction++) {
                     boolean seen = switch (direction) {
                        case 0 -> maxZ > 0.0;
                        case 1 -> maxX > 0.0;
                        case 2 -> bottom < 0.0;
                        case 3 -> minX < 0.0;
                        case 4 -> minZ < 0.0;
                        case 5 -> top > 0.0;
                        case 6 -> seam;
                        default -> false;
                     };
                     if (seen && start < 0) {
                        start = shape.start(direction);
                     } else if (!seen && start >= 0) {
                        draws.add(piece.first * 128 + start, shape.start(direction) - start);
                        start = -1;
                     }
                  }
               }
            }
         }
      }
   }

   public static void draw(RenderPass pass, @Nullable ImprovedFogTextures fog) {
      if (current != null && !broken) {
         if (!current.shown) {
            if (current.prepared < KINDS.length) {
               current.pipeline(pass, fog, KINDS[current.prepared++]);
            }
         } else {
            pass.pushDebugGroup(() -> "Distant land");

            try {
               if (current.gpuCuller != null) {
                  current.gpuCuller.draw(pass, fog, current::bindPipeline);
               } else {
                  current.draw(pass, fog, current.plain, LandPipelines.Kind.PLAIN);
                  current.draw(pass, fog, current.holes, LandPipelines.Kind.HOLE);
                  current.draw(pass, fog, current.far, LandPipelines.Kind.FAR);
                  current.draw(pass, fog, current.water, LandPipelines.Kind.water(false));
                  current.draw(pass, fog, current.waterHoles, LandPipelines.Kind.water(true));
               }
               current.drawLights(pass);
            } finally {
               pass.popDebugGroup();
            }
         }
      }
   }

   private void drawLights(RenderPass pass) {
      if (!this.lights.isEmpty() && !broken) {
         // They shine over the sky behind them, too.
         SkyBehindLand.drawNow(pass);
         if (this.lights.bind(pass)) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("LandInfo", this.info.currentBuffer());
            pass.setUniform("LandReal", this.realSections.currentBuffer());
            pass.setUniform(
               "Sampler0",
               Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView(),
               RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true)
            );
            pass.setUniform("Sampler2", Minecraft.getInstance().gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            pass.setIndexBuffer(indices.getBuffer(), indices.type());
            pass.setVertexBuffer(0, null);
            pass.drawIndexed(6 * this.lights.count(), 1, 0, 0, 0);
         }
      }
   }

   /** Clear water lets shine through what is behind it, so the sky has to be there by then. All other land covers it, whichever comes first. */
   private static void skyBefore(RenderPass pass, LandPipelines.Kind kind) {
      if (kind == LandPipelines.Kind.WATER || kind == LandPipelines.Kind.WATER_HOLE) {
         SkyBehindLand.drawNow(pass);
      }
   }

   private boolean bindPipeline(RenderPass pass, @Nullable ImprovedFogTextures fog, LandPipelines.Kind kind) {
      if (broken) {
         return false;
      }

      skyBefore(pass, kind);
      boolean clouds = fog != null && fog.cloudsView() != null;
      CompiledRenderPipeline pipeline = this.pipeline(pass, fog, kind);
      if (pipeline == null) {
         return false;
      }

      GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
      pass.setPipeline(pipeline);
      RenderSystem.bindDefaultUniforms(pass);
      pass.setUniform("LandInfo", this.info.currentBuffer());
      pass.setUniform("LandReal", this.realSections.currentBuffer());
      pass.setUniform("LandQuads", this.memory.quads());
      pass.setUniform("LandPlaces", this.memory.places());
      pass.setUniform("LandPaints", this.paints.buffer());
      pass.setUniform(
         "Sampler0",
         Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView(),
         RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true)
      );
      pass.setUniform("Sampler2", Minecraft.getInstance().gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
      if (fog != null) {
         pass.setUniform("SkySampler", fog.skyView(), nearest);
         if (clouds) {
            pass.setUniform("CloudsSampler", fog.cloudsView(), nearest);
            pass.setUniform("CloudsDepthSampler", fog.cloudsDepthView(), nearest);
         }
      }

      AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
      pass.setIndexBuffer(indices.getBuffer(), indices.type());
      pass.setVertexBuffer(0, null);
      return true;
   }

   private @Nullable CompiledRenderPipeline pipeline(RenderPass pass, @Nullable ImprovedFogTextures fog, LandPipelines.Kind kind) {
      CompiledRenderPipeline pipeline = LandPipelines.get(kind, fog != null, fog != null && fog.cloudsView() != null, pass.activeSubpass());
      if (pipeline == null) {
         broken = true;
         brokenWith = this.models;
         Uranium.LOGGER.error("This graphics card does not take the shader for distant land. It stays off");
      }

      return pipeline;
   }

   private void draw(RenderPass pass, @Nullable ImprovedFogTextures fog, LandDraws draws, LandPipelines.Kind kind) {
      if (draws.most() != 0 && !broken) {
         skyBefore(pass, kind);
         boolean clouds = fog != null && fog.cloudsView() != null;
         CompiledRenderPipeline pipeline = this.pipeline(pass, fog, kind);
         if (pipeline != null) {
            GpuSampler nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.setPipeline(pipeline);
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("LandInfo", this.info.currentBuffer());
            pass.setUniform("LandReal", this.realSections.currentBuffer());
            pass.setUniform("LandQuads", this.memory.quads());
            pass.setUniform("LandPlaces", this.memory.places());
            pass.setUniform("LandPaints", this.paints.buffer());
            pass.setUniform(
               "Sampler0",
               Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).textureView(),
               RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, true)
            );
            pass.setUniform("Sampler2", Minecraft.getInstance().gameRenderer.lightmap(), RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR));
            if (fog != null) {
               pass.setUniform("SkySampler", fog.skyView(), nearest);
               if (clouds) {
                  pass.setUniform("CloudsSampler", fog.cloudsView(), nearest);
                  pass.setUniform("CloudsDepthSampler", fog.cloudsDepthView(), nearest);
               }
            }

            AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            pass.setIndexBuffer(indices.getBuffer(), indices.type());
            pass.setVertexBuffer(0, null);
            draws.draw(pass);
         }
      }
   }

   public static void moveFog(FogData fog, Camera camera, int viewDistance, ClientLevel level, float partialTick) {
      if (current != null && !broken) {
         int seam = viewDistance * 16;
         current.shown = current.reach > seam
            && camera.getFogType() == FogType.NONE
            && !fog.shouldCreateBossFog
            && (fog.environmentalEnd > seam || !Fog.isShown());
         if (current.shown) {
            float thick = fog.renderDistanceEnd - fog.renderDistanceStart;
            fog.renderDistanceEnd = current.reach;
            fog.renderDistanceStart = current.reach - thick;
         }
      }

   }

   public static float farPlane() {
      return isShown() ? Range.blocks() + 64 : 0.0F;
   }

   static void rangeChanged() {
      if (current != null) {
         current.complete = false;
         current.lookedAtX = Double.NaN;
      }
   }

   /** The finished pieces on disk of the open dimension. From off to on there are some with the next world or dimension. */
   static @Nullable PieceStore store() {
      return current == null ? null : current.store;
   }

   static void detailChanged() {
      if (current != null) {
         current.detail = 0;
         current.finest = Double.MAX_VALUE;
         current.lookedAtX = Double.NaN;
      }
   }

   /** Land that Calm Colors or Blended Colors change is made anew. Until then the old land stays. */
   static void colorsChanged() {
      if (current != null) {
         for (LandPiece piece : current.pieces.values()) {
            piece.old |= piece.calm != CalmColors.isOn() && LandView.level(piece.key) >= LandSource.FIRST_PAINTED
               || BlendedColors.isOld(piece.blend, LandView.level(piece.key));
         }

         current.changed = true;
      }
   }

   /** Only the few pieces with lamps are made anew, because those light up what is around them. */
   static void lampsChanged() {
      if (current != null) {
         for (LandPiece piece : current.pieces.values()) {
            piece.old |= piece.lit != Lamps.isOn() && piece.shape.isLit();
         }

         current.changed = true;
      }
   }

   /**
    * Finer land that has a picture may keep it, the shader leaves it out. A piece without a face needs no heights: it is air, or it could not be made and would
    * fail again and again.
    */
   private static boolean isWrong(LandPiece piece) {
      return piece.shaded != Shading.isOn() && (Shading.isOn() || LandView.level(piece.key) >= LandSource.FIRST_PAINTED);
   }

   static void shadingChanged() {
      if (current != null) {
         for (LandPiece piece : current.pieces.values()) {
            piece.old |= isWrong(piece);
         }

         current.changed = true;
      }
   }

   public static boolean isOn() {
      return on;
   }

   public static void use(boolean on) {
      DistantLand.on = on;
      if (!on) {
         close();
      }
   }

   public static void turn(boolean on) {
      use(on);

      try {
         CHOICES.set("distant", on, USUALLY_ON);
      } catch (IOException e) {
         Uranium.LOGGER.error("Could not save the choice for distant land", e);
      }
   }

   /** Only between two frames. Both ways keep what they need of the frame before, so either can go on where it stopped. */
   public static void useDenseList(boolean on) {
      LandList.resting = !on;
   }

   /** For Turns. */
   public static void hideEdge(boolean on) {
      DistantGpuCuller.hidesEdge = on;
   }

   /** For Turns. */
   public static void hideFiner(boolean on) {
      DistantGpuCuller.looksFiner = on;
   }

   /** For Turns. */
   public static void hideSooner(boolean on) {
      DistantGpuCuller.looksSooner = on;
   }

   /** For Turns. Pieces that have them are made once more without, and the other way round. */
   public static void showHangings(boolean on) {
      Hangings.show(on);
      if (current != null) {
         current.changed = true;
      }
   }

   public static boolean isAvailable() {
      return UraniumMixinPlugin.states().isOn("distant.land") && !needsVulkan();
   }

   /** The game runs on OpenGL: no distant land there. Before there is a device nobody knows, then it says false. */
   public static boolean needsVulkan() {
      GpuDevice device = RenderSystem.tryGetDevice();
      return device != null && "OpenGL".equals(device.getDeviceInfo().backendName());
   }

   public static DistantLand.Progress progress() {
      return current == null
         ? new DistantLand.Progress(false, 0, 0, 0, 0.0)
         : new DistantLand.Progress(current.appeared == 1.0F, current.missingInView, current.simple, current.pieces.size(), current.blur());
   }

   /**
    * For tests, in the middle half of the picture: how many pieces are as fine as the zoom asks for, how many are coarser (with finer ones that are missing, or
    * because of memory), how many are still guessed, and the pages of all that is chosen in and out of view.
    */
   public static String zoomed() {
      DistantLand land = current;
      if (land == null) {
         return "no distant land";
      }

      CameraRenderState camera = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
      // Half as wide and half as high.
      Sight middle = new Sight(matrix(camera), 0.5);
      Sight whole = new Sight(matrix(camera), 1.0);
      double pixels = Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0F;
      int[] count = new int[4];
      double worst = 0.0;
      long[] pages = new long[2];

      for (LandPiece piece : land.chosen) {
         boolean seen = piece.shape.count() > 0 && LandChoice.canBeSeen(camera.pos, whole, piece.box);
         pages[seen ? 0 : 1] += LandMemory.pages(piece.shape);
         if (seen && LandChoice.canBeSeen(camera.pos, middle, piece.box)) {
            AABB box = piece.box;
            double x = Math.max(0.0, Math.max(box.minX - camera.pos.x, camera.pos.x - box.maxX));
            double y = Math.max(0.0, Math.max(box.minY - camera.pos.y, camera.pos.y - box.maxY));
            double z = Math.max(0.0, Math.max(box.minZ - camera.pos.z, camera.pos.z - box.maxZ));
            double wide = (1 << LandView.level(piece.key)) * pixels / Math.max(1.0, Math.sqrt(x * x + y * y + z * z));
            count[piece.quick ? 2 : LandView.level(piece.key) == 0 ? 3 : wide > 4.0 ? 1 : 0]++;
            if (LandView.level(piece.key) > 0) {
               worst = Math.max(worst, wide);
            }
         }
      }

      return String.format(java.util.Locale.ROOT, "middle: %d pieces of single blocks, %d with steps up to 4 pixels, %d with larger ones (largest %.0f), %d guessed; "
         + "%d MB of chosen land in view, %d MB out of it, %d MB used of %d, finest %.0f, aside %.0f, zoom %.1f, %s",
         count[3], count[0], count[1], worst, count[2], pages[0] >> 10, pages[1] >> 10, land.memory.usedMegabytes(), land.memory.budgetMegabytes(),
         Math.min(land.finest, 99999.0), land.aside, land.times, land.card == null ? "no card" : land.card.cost());
   }

   /** For tests: the middle and the top of the highest piece of single blocks to 8 blocks that is shown. */
   public static Vec3 highest() {
      LandPiece best = null;

      for (LandPiece piece : current.chosen) {
         if (LandView.level(piece.key) < 4 && piece.shape.count() > 0 && (best == null || piece.shape.top() > best.shape.top())) {
            best = piece;
         }
      }

      return new Vec3((best.box.minX + best.box.maxX) / 2.0, best.shape.top(), (best.box.minZ + best.box.maxZ) / 2.0);
   }

   private double blur() {
      CameraRenderState camera = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState;
      Sight sight = new Sight(matrix(camera), 1.0);
      double pixels = Math.abs(camera.projectionMatrix.m11()) * Minecraft.getInstance().getWindow().getHeight() / 2.0F;
      DoubleArrayList widths = new DoubleArrayList();
      double all = 0.0;

      for (LandPiece piece : this.chosen) {
         AABB box = piece.box;
         if (LandChoice.canBeSeen(camera.pos, sight, box)) {
            double width = (1 << LandView.level(piece.key)) * pixels / Math.max(1.0, Math.sqrt(box.distanceToSqr(camera.pos)));
            widths.add(width);
            all += width * width;
         }
      }

      double[] sorted = widths.toDoubleArray();
      Arrays.sort(sorted);
      double wider = 0.0;

      int i;
      for (i = sorted.length - 1; i > 0 && wider < all / 10.0; i--) {
         wider += sorted[i] * sorted[i];
      }

      return i < 0 ? 0.0 : sorted[i];
   }

   public static String explain(int x, int z) {
      if (current == null) {
         return "no distant land";
      }

      StringBuilder text = new StringBuilder(current.real.explain(x >> 4, z >> 4));

      for (int level = 0; level <= 4; level++) {
         LandPiece piece = (LandPiece)current.pieces.get(LandView.key(level, x >> 5 + level, z >> 5 + level));
         text.append(", level ")
            .append(level)
            .append(
               piece == null
                  ? " missing"
                  : (current.chosen.contains(piece) ? " chosen" : " there")
                     + " with "
                     + piece.shape.count()
                     + " from "
                     + (int)piece.box.minY
                     + " to "
                     + (int)piece.box.maxY
            );
      }

      return text.append(", ").append(current.known.explain(x, z)).toString();
   }

   /** For reports: what is drawn where somebody looks. On the render thread, the answer comes some frames later on the same thread. */
   public static CompletableFuture<String> lookAlong(Vec3 eye, Vec3 way) {
      DistantLand land = current;
      if (land == null || !land.shown) {
         return CompletableFuture.completedFuture(land == null ? "distant land is off or can't be here" : "not shown yet");
      }

      return LandSight.look(land.memory, List.copyOf(land.chosen), land.real, eye, way)
         .thenApply(hit -> hit == null ? "nothing, only sky or what the game draws itself"
            : hit.describe(color -> land.palette.explain(color, hit.kind() == 2 || hit.kind() > 4), hit.isSeen(land.known))
               + "This place: " + (land == current ? explain((int)Math.floor(hit.x()), (int)Math.floor(hit.z())) : "gone"));
   }

   /** For reports: who works out the shape of far land, and why not the card. */
   public static String worker() {
      return current == null ? "nobody" : current.card == null ? "the processor, the graphics card can't or wasn't asked yet" : current.card.toString();
   }

   /** For F3 and the page of far land: that the processor makes it and why, once the graphics card has been given up in this world. Otherwise empty. */
   public static String madeByProcessor() {
      LandCard.Why why = current == null || current.card == null ? null : current.card.why();
      return why == null ? "" : I18n.get("uranium.land.processor", I18n.get(why.key()));
   }

   public static boolean isFinished() {
      return current != null && current.appeared == 1.0F && current.missingInView == 0 && current.workers.left() == 0 && current.changes.isEmpty();
   }

   public static int quads() {
      return current == null ? 0 : current.gpuCuller != null ? current.gpuCuller.quads() : current.plain.quads() + current.holes.quads() + current.far.quads();
   }

   public static int megabytes() {
      return current == null ? 0 : current.memory.usedMegabytes();
   }

   private String plants() {
      int count = 0;
      int hung = 0;
      long plants = 0L;
      long all = 0L;

      for (LandPiece piece : this.pieces.values()) {
         count += piece.planted ? 1 : 0;
         hung += piece.hung ? 1 : 0;
         plants += piece.shape.sprouts;
         all += piece.shape.count();
      }

      return count + " pieces with " + plants + " rectangles of plants of " + all + ", " + hung + " with vines, ";
   }

   public static String report() {
      return current == null
         ? "no distant land"
         : current.pieces.size()
            + " pieces, "
            + current.chosen.size()
            + " chosen, "
            + (
               current.gpuCuller != null
                  ? current.gpuCuller.report()
                  : current.plain.count()
                     + current.holes.count()
                     + current.far.count()
                     + " draws with "
                     + (current.plain.quads() + current.holes.quads() + current.far.quads())
                     + " rectangles, "
                     + current.far.quads()
                     + " of them far away"
            )
            + ", "
            + current.memory.usedMegabytes()
            + " MB, "
            + (Sprouts.ON || Hangings.ON ? current.plants() : "")
            + Math.round(current.appeared * 100.0F)
            + "% shown, "
            + Math.round(current.knownShare * 100.0F)
            + "% known, "
            + current.workers.left()
            + " missing, "
            + current.lights.count()
            + " lamps, "
            + current.workers.report()
            + (current.card == null ? "" : ", " + current.card)
            + (current.stop.report().isEmpty() ? "" : "\nHeld up: " + current.stop.report());
   }

   /** For reports. Cheap, because the Benchmark asks in a frame that it measures. */
   public static DistantLand.Stand stand() {
      DistantLand land = current;
      return land == null
         ? new DistantLand.Stand(on, false, Range.blocks(), 0, 0, 0, 0, false, 0.0, 0)
         : new DistantLand.Stand(on, true, Range.blocks(), land.missingInView, land.simple, land.workers.left(), Math.round(land.appeared * 100.0F), isFinished(), land.pixels(), land.coarsened);
   }

   /** How large its columns may be in the picture, in pixels. 0: not known yet. */
   private double pixels() {
      return this.detail == 0 ? 0.0 : this.focal / (this.detail * Math.sqrt(2.0));
   }

   /** How far far land is: pieces that are missing in view, those that are only guessed so far, and those that still have to be made. Then how fine it is. */
   public record Stand(boolean on, boolean exists, int blocks, int missing, int simple, int left, int percent, boolean finished, double pixels, int coarser) {
   }

   public record Progress(boolean shown, int missing, int simple, int pieces, double blur) {
   }
}
