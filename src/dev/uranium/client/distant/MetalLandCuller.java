package dev.uranium.client.distant;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.uranium.Uranium;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.metal.MetalComputePass;
import dev.uranium.client.metal.MetalComputePipeline;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.VulkanAccess;
import dev.uranium.distant.Sprouts;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.SectionPos;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * The dense list of {@link LandList} with Metal, for every amount of land. There is no draw here whose number the card decides, which the way without a list
 * needs, but a list is drawn with seven draws of which the card only decides how long they are. An M chip also gains more from every corner that is left
 * out, because it sorts all of them into its tiles before it colors anything.
 *
 * What is different from Vulkan: a list that is too long loses its far end for one frame and is longer in the next, as there is no other way to fall back to.
 */
final class MetalLandCuller implements LandCuller {
   private static final int SLOTS = LandList.SLOTS;
   private static final int REAL_BYTES = 65536;
   private static final int PIECE_BYTES = LandOrder.ROW * Integer.BYTES;
   private static final int INDEX_BYTES = 6 * Integer.BYTES;
   private static final int COMMAND = 5;
   private static final int FIRST_ROOM = 1 << 21;
   private static final int MOST_ROOM = Integer.getInteger("uranium.distant.list", 1 << 23);
   private static final int LEAST_PIECES = 4096;
   private static final int LEAST_PAGES = 65536;
   /** How far a corner can be off, with the coarsest grid Metal allows, a sixteenth of a pixel. See LandList. */
   private static final float OFF = (float)(1.0 / 128.0 + 2.0 / 16.0);
   private static final int STORAGE = GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_COPY_SRC;
   private static final int WRITTEN = STORAGE | GpuBuffer.USAGE_MAP_WRITE;
   private final MetalComputePipeline look;
   private final MetalComputePipeline lookAgain;
   private final MetalComputePipeline sum;
   private final MetalComputePipeline pages;
   private final MetalComputePipeline known;
   private final MetalComputePipeline test;
   private final MetalComputePipeline write;
   private final MetalComputePipeline rows;
   private final GpuBuffer frame = MetalAccess.buffer("Uranium Land List Frame", WRITTEN, (long)SLOTS * LandList.FRAME_BYTES);
   private final GpuBuffer real = MetalAccess.buffer("Uranium Distant RealDrawn", WRITTEN, (long)SLOTS * REAL_BYTES);
   private final @Nullable GpuBuffer[] pieces = new GpuBuffer[SLOTS];
   private final long[] piecesVersions = new long[SLOTS];
   /** One for each slot. So the processor can read what the card counted without a copy. */
   private final GpuBuffer[] args = new GpuBuffer[SLOTS];
   private @Nullable MetalComputePipeline blindLook;
   private @Nullable MetalComputePipeline blindTest;
   private @Nullable GpuBuffer states;
   private @Nullable GpuBuffer pieceSums;
   private @Nullable GpuBuffer pageList;
   private @Nullable GpuBuffer masks;
   private @Nullable GpuBuffer pageSums;
   private @Nullable GpuBuffer seen;
   private @Nullable GpuBuffer alive;
   private @Nullable GpuBuffer indices;
   private @Nullable GpuBuffer runs;
   private @Nullable GpuBuffer quads;
   private int pieceRoom;
   private int pageRoom;
   private int room;
   private boolean empty;
   private int width;
   private int height;
   private int slot;
   private int frames;
   private int number = 1;
   private int pieceCount;
   private int chosenPages;
   private long chosenPagesVersion = -1L;
   private double originX;
   private double originZ;
   private boolean prepared;
   private boolean closed;
   private final int[] last = new int[5];

   private MetalLandCuller() {
      this.look = step(1, "");
      this.lookAgain = step(1, "#define RETEST\n");
      this.sum = step(2, "#define CUT\n");
      this.pages = step(3, "");
      this.known = step(4, "");
      this.test = step(5, plants());
      this.write = step(6, "");
      this.rows = step(7, "");

      for (int i = 0; i < SLOTS; i++) {
         this.args[i] = MetalAccess.buffer("Uranium Land List Args", STORAGE | GpuBuffer.USAGE_INDIRECT_PARAMETERS, LandList.ARGS_BYTES);
      }

      Arrays.fill(this.piecesVersions, -1L);
   }

   private static String plants() {
      return Sprouts.ON ? "#define PLANTS\n" : "";
   }

   private static MetalComputePipeline step(int step, String more) {
      return MetalComputePipeline.of("uranium_land_list_" + step + ".comp", LandList.program(LandList.source(), step, more));
   }

   /** Null if uranium.properties says distant.dense_list=false or the card doesn't take the programs. */
   static @Nullable MetalLandCuller tryCreate() {
      if (!UraniumMixinPlugin.states().choices().get(LandList.PART, true)) {
         return null;
      }

      try {
         MetalLandCuller result = new MetalLandCuller();
         Uranium.LOGGER.info("The graphics card picks the distant land to draw, with Metal");
         return result;
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("The graphics card can't pick the distant land to draw, the processor does it", e);
         return null;
      }
   }

   private static GpuBuffer replace(@Nullable GpuBuffer old, String name, @GpuBuffer.Usage int usage, long size) {
      if (old != null) {
         old.close();
      }

      return MetalAccess.buffer("Uranium Land List " + name, usage, size);
   }

   private void makeRoom(int count, int pages, GpuBuffer quads, int width, int height) {
      if (count > this.pieceRoom) {
         this.pieceRoom = Math.max(LEAST_PIECES, count + count / 2);
         this.states = replace(this.states, "States", STORAGE, this.pieceRoom * 4L);
         this.pieceSums = replace(this.pieceSums, "Piece Sums", STORAGE, (this.pieceRoom + LandList.above(this.pieceRoom) + 256L) * 16L);

         for (int i = 0; i < SLOTS; i++) {
            this.pieces[i] = replace(this.pieces[i], "Pieces", WRITTEN, (long)this.pieceRoom * PIECE_BYTES);
            this.piecesVersions[i] = -1L;
         }
      }

      if (pages > this.pageRoom) {
         this.pageRoom = Math.max(LEAST_PAGES, pages + pages / 4);
         this.pageList = replace(this.pageList, "Pages", STORAGE, this.pageRoom * 8L);
         this.masks = replace(this.masks, "Masks", STORAGE, this.pageRoom * 16L);
         this.pageSums = replace(this.pageSums, "Page Sums", STORAGE, (this.pageRoom + LandList.above(this.pageRoom) + 256L) * 16L);
      }

      if (quads != this.quads) {
         this.quads = quads;
         long memoryPages = quads.size() / (LandMemory.PAGE * 8L);
         this.seen = replace(this.seen, "Seen", STORAGE, memoryPages * 16L);
         this.alive = replace(this.alive, "Alive", STORAGE, memoryPages * 4L);
         this.empty = true;
      }

      int wanted = this.room == 0 ? Math.min(FIRST_ROOM, MOST_ROOM) : this.room;
      if (this.last[4] > wanted / 4 * 3) {
         wanted = (int)Math.min(MOST_ROOM, this.last[4] * 3L / 2L);
      }

      if (wanted > this.room) {
         this.room = wanted;
         this.indices = replace(this.indices, "Indices", STORAGE | GpuBuffer.USAGE_INDEX, (long)this.room * INDEX_BYTES);
      }

      if (width != this.width || height != this.height) {
         this.width = width;
         this.height = height;
         long run = (width + 7) / 8;
         this.runs = replace(this.runs, "Runs", STORAGE, (run + (run + 7) / 8) * height * 4L);
      }
   }

   @Override
   public void prepareFrame(
      List<LandPiece> chosen,
      List<LandPiece> leaving,
      LandOrder order,
      boolean isChanging,
      long piecesVersion,
      RealChunks real,
      CameraRenderState camera,
      ClientLevel level,
      double allReal,
      double allPlain,
      LandMemory memory,
      LandMatrix matrix
   ) {
      this.prepared = false;
      int count = Math.min(chosen.size(), order.size()) + leaving.size();
      this.pieceCount = count;
      if (count == 0) {
         return;
      }

      // The card has finished the frame that used this slot before: there are never more than two on the way.
      int slot = Math.floorMod(this.frames++, SLOTS);
      this.slot = slot;
      long told = MetalAccess.address(this.args[slot]);
      for (int i = 0; i < this.last.length; i++) {
         this.last[i] = MemoryUtil.memGetInt(told + (LandList.TOTALS + i) * 4L);
      }

      MemoryUtil.memSet(told, 0, LandList.ARGS_BYTES);
      this.countPages(chosen, leaving, piecesVersion);
      RenderTarget target = Minecraft.getInstance().gameRenderer.mainRenderTarget();
      this.makeRoom(count, this.chosenPages, memory.quads(), Math.max(1, target.width), Math.max(1, target.height));
      if (this.piecesVersions[slot] != piecesVersion) {
         this.piecesVersions[slot] = piecesVersion;
         this.originX = order.originX();
         this.originZ = order.originZ();
         DistantGpuCuller.writePieces(MetalAccess.address(this.pieces[slot]), chosen, leaving, order, count, isChanging);
      }

      MemoryUtil.memByteBuffer(MetalAccess.address(this.real) + (long)slot * REAL_BYTES, REAL_BYTES).asIntBuffer().put(real.drawn());
      this.writeFrame(camera, real, allReal, allPlain, matrix, count);
      if (this.empty) {
         this.empty = false;
         MetalAccess.fill(this.seen.slice(), 0);
         MetalAccess.fill(this.alive.slice(), 0);
      }

      MetalAccess.compute("Distant land: list", pass -> {
         this.bind(pass);
         this.run(pass, this.look, 0, 0, 0, (count + 63) / 64);
         this.collect(pass, 0, this.test);
      });
      this.prepared = true;
   }

   private void countPages(List<LandPiece> chosen, List<LandPiece> leaving, long version) {
      if (version != this.chosenPagesVersion) {
         this.chosenPagesVersion = version;
         this.chosenPages = 0;

         for (LandPiece piece : chosen) {
            this.chosenPages += LandMemory.pages(piece.shape.count());
         }

         for (LandPiece piece : leaving) {
            this.chosenPages += LandMemory.pages(piece.shape.count());
         }
      }
   }

   private void writeFrame(CameraRenderState camera, RealChunks real, double allReal, double allPlain, LandMatrix matrix, int count) {
      Matrix4f seen = VulkanAccess.levelProjection(camera.projectionMatrix, new Matrix4f()).mul(RenderSystem.getModelViewMatrixCopy());
      Vector3f ahead = new Vector3f(0.0F, 0.0F, -1.0F).rotate(camera.orientation);

      try (MemoryStack stack = MemoryStack.stackPush()) {
         ByteBuffer planes = stack.malloc(16, 96);
         DistantGpuCuller.writeFrustumPlanes(seen, planes, 0);
         LandList.View view = new LandList.View(
            planes,
            (float)(camera.pos.x - this.originX),
            (float)camera.pos.y,
            (float)(camera.pos.z - this.originZ),
            (float)allReal,
            ahead.x,
            ahead.y,
            ahead.z,
            (float)allPlain,
            SectionPos.blockToSectionCoord(camera.pos.x),
            SectionPos.blockToSectionCoord(camera.pos.z),
            real.reach(),
            matrix,
            this.width,
            this.height
         );
         ByteBuffer out = MemoryUtil.memByteBuffer(MetalAccess.address(this.frame) + (long)this.slot * LandList.FRAME_BYTES, LandList.FRAME_BYTES);
         LandList.write(out, view, this.number, count, this.room, this.pieceRoom, this.pageRoom, OFF);
      }
   }

   private void bind(MetalComputePass pass) {
      pass.buffer(0, this.frame, (long)this.slot * LandList.FRAME_BYTES);
      pass.buffer(1, this.pieces[this.slot], 0L);
      pass.buffer(2, this.real, (long)this.slot * REAL_BYTES);
      pass.texels(3, this.quads, GpuFormat.RG32_UINT);
      GpuBuffer[] rest = {
         this.states, this.pieceSums, this.pageList, this.masks, this.pageSums, this.seen, this.alive, this.indices, this.args[this.slot], null, this.runs
      };

      for (int i = 0; i < rest.length; i++) {
         if (rest[i] != null) {
            pass.buffer(4 + i, rest[i], 0L);
         }
      }
   }

   private void push(MetalComputePass pass, int turn, int pages, int level) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         pass.constants(stack.malloc(12).putInt(0, turn).putInt(4, pages).putInt(8, level));
      }
   }

   private void run(MetalComputePass pass, MetalComputePipeline step, int turn, int pages, int level, int groups) {
      pass.use(step);
      this.push(pass, turn, pages, level);
      pass.run(groups, 1);
   }

   private void runAsTold(MetalComputePass pass, MetalComputePipeline step, int turn, int level, int place) {
      pass.use(step);
      this.push(pass, turn, 1, level);
      pass.runAsTold(this.args[this.slot], place * 4L);
   }

   /** The same steps in the same order as in LandList. */
   private void collect(MetalComputePass pass, int turn, MetalComputePipeline test) {
      for (int level = 0; level < 3; level++) {
         int each = level == 0 ? 256 : level == 1 ? 65536 : 1 << 24;
         this.run(pass, this.sum, turn, 0, level, (this.pieceCount + each - 1) / each);
      }

      this.run(pass, this.pages, turn, 0, 0, (this.pieceCount + 63) / 64);
      this.runAsTold(pass, turn == 0 ? this.known : test, turn, 0, turn == 0 ? LandList.GROUPS_64_PAGES : LandList.GROUPS_PAGE);
      this.runAsTold(pass, this.sum, turn, 0, LandList.GROUPS_SUMS);
      this.runAsTold(pass, this.sum, turn, 1, LandList.GROUPS_SUMS_ABOVE);
      this.run(pass, this.sum, turn, 1, 2, 1);
      this.runAsTold(pass, this.write, turn, 0, LandList.GROUPS_16_PAGES);
   }

   @Override
   public void draw(RenderPass pass, @Nullable ImprovedFogTextures fog, PipelineBinder binder) {
      boolean prepared = this.prepared;
      this.prepared = false;
      GpuTextureView depth = ((IndirectCountPass)pass).uranium$depthAttachment();
      if (!prepared || this.pieceCount == 0 || depth == null) {
         return;
      }

      LandPipelines.Kind[] first = {LandPipelines.Kind.HOLE, LandPipelines.Kind.PLAIN, LandPipelines.Kind.FAR};
      for (int i = 0; i < first.length; i++) {
         this.drawPart(pass, fog, binder, first[i], i);
      }

      boolean fits = depth.getWidth(0) == this.width && depth.getHeight(0) == this.height;
      MetalAccess.computeInPass(pass, "Distant land: list, second look", compute -> this.lookAgain(compute, depth, fits));
      LandPipelines.Kind[] second = {
         LandPipelines.Kind.PLAIN, LandPipelines.Kind.FAR, LandPipelines.Kind.water(false), LandPipelines.Kind.water(true)
      };

      for (int i = 0; i < second.length; i++) {
         this.drawPart(pass, fog, binder, second[i], first.length + i);
      }
   }

   private void lookAgain(MetalComputePass pass, GpuTextureView depth, boolean fits) {
      this.bind(pass);
      pass.texture(13, depth, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
      MetalComputePipeline look = this.lookAgain;
      MetalComputePipeline test = this.test;
      if (fits) {
         pass.use(this.rows);
         this.push(pass, 1, 0, 0);
         pass.run((this.width + 63) / 64, (this.height + 7) / 8);
      } else {
         if (this.blindLook == null) {
            this.blindLook = step(1, "#define RETEST\n#define BLIND\n");
            this.blindTest = step(5, plants() + "#define BLIND\n");
         }

         look = this.blindLook;
         test = this.blindTest;
      }

      this.run(pass, look, 1, 0, 0, (this.pieceCount + 63) / 64);
      this.collect(pass, 1, test);
      this.number++;
   }

   private void drawPart(RenderPass pass, @Nullable ImprovedFogTextures fog, PipelineBinder binder, LandPipelines.Kind kind, int part) {
      if (binder.bind(pass, fog, kind)) {
         pass.setIndexBuffer(this.indices, IndexType.INT);
         pass.drawIndexedIndirect(this.args[this.slot].slice((LandList.DRAWS + (long)COMMAND * part) * 4L, COMMAND * 4L), 1);
      }
   }

   @Override
   public void skipFrame() {
      this.prepared = false;
      this.pieceCount = 0;
   }

   /** What was seen before is only a hint here, and a wrong one does no harm. */
   @Override
   public void invalidateHistory() {
   }

   @Override
   public int quads() {
      return this.last[0] + this.last[1];
   }

   @Override
   public String report() {
      return "dense list with Metal: " + this.last[0] + " rectangles seen before + " + this.last[1] + " new and water, from " + this.last[2] + " and " + this.last[3]
         + " pages of 128, room for " + this.room + (this.last[4] > this.room ? " (too short)" : "");
   }

   @Override
   public void close() {
      if (this.closed) {
         return;
      }

      this.closed = true;
      GpuBuffer[] single = {
         this.frame, this.real, this.states, this.pieceSums, this.pageList, this.masks, this.pageSums, this.seen, this.alive, this.indices, this.runs
      };

      for (GpuBuffer[] some : new GpuBuffer[][]{single, this.pieces, this.args}) {
         for (GpuBuffer buffer : some) {
            if (buffer != null) {
               buffer.close();
            }
         }
      }
   }
}
