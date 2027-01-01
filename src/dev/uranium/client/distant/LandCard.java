package dev.uranium.client.distant;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice.MappedView;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor.Builder;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.uranium.Uranium;
import dev.uranium.distant.CardLand;
import dev.uranium.distant.LandPrograms;
import dev.uranium.distant.LandTile;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.OptionalLong;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

final class LandCard implements AutoCloseable {
   private static final int HEIGHT = 592;
   private static final int LAST_HEIGHT = 1152;
   private static final int BATCHES = 12;
   private static final int MOST_WAITING = 256;
   private static final int MOST_WAITING_LATER = 128;
   private static final float SHARE = 0.12F;
   private static final float SHARE_HURRY = 0.7F;
   /** Nothing is missing in the picture, but some of it is only guessed: trees stand where none grow. */
   private static final float SHARE_SIMPLE = 0.3F;
   private static final float MOST_MILLIS = 6.0F;
   private static final int FEWEST_PIECES = 8;
   private static final int MAX_SUBMITS_PER_FRAME = 2;
   private static final long MAX_SUBMIT_NANOS = 2000000L;
   private static final float FIRST_GUESS = 0.25F;
   private static final int VEC4 = 16;
   private final LandPrograms programs;
   private final CardPipelines pipelines;
   private final Consumer<List<LandCard.Answer>> listener;
   private final Queue<LandCard.Question> asked = new ConcurrentLinkedQueue<>();
   private final AtomicInteger waiting = new AtomicInteger();
   private final Deque<LandCard.Question> questions = new ArrayDeque<>();
   /** What can wait. One repair asks for the ground of up to 36 lists: in the same row, land that is missing after a zoom would stand behind all of them. */
   private final AtomicInteger waitingLater = new AtomicInteger();
   private final Deque<LandCard.Question> later = new ArrayDeque<>();
   /** What is missing in the picture. It doesn't stand behind the others, but every fourth batch is one of theirs. */
   private final Deque<LandCard.Question> first = new ArrayDeque<>();
   private static final int OTHERS_EVERY = 4;
   private int batchesOfFirst;
   private volatile boolean ready;
   private volatile boolean broken;
   private volatile @Nullable Why why;
   private final List<LandCard.Batch> batches = new ArrayList<>();
   private final GpuBuffer[] tables = new GpuBuffer[CardPipelines.TABLES.length];
   private final LandCard.Target[][] targets = new LandCard.Target[CardPipelines.Step.values().length][];
   private final float[] millis = new float[]{0.25F, 0.25F};
   private int answered;
   private static final float MOST = 6.0F;
   private float credit;
   private float usualFrame = 10.0F;
   private float most = MOST;
   private long lastFrame = System.nanoTime();

   LandCard(LandPrograms programs, Consumer<List<LandCard.Answer>> listener) {
      this.programs = programs;
      this.pipelines = CardPipelines.of(programs);
      this.listener = listener;
   }

   boolean isHelping() {
      return this.ready && !this.broken;
   }

   boolean isDecided() {
      return this.ready || this.broken;
   }

   /** Something waits for it. */
   boolean isBusy() {
      return this.waiting.get() > 0 || this.waitingLater.get() > 0 || this.batches.stream().anyMatch(batch -> !batch.isFree());
   }

   boolean hasRoom() {
      return this.waiting.get() < 256;
   }

   boolean hasRoomLater() {
      return this.waitingLater.get() < MOST_WAITING_LATER;
   }

   void ask(long key, LandTile tile, long version, int known, float[] houses) {
      float[] origins = new float[this.programs.layers() * 4];
      this.programs.writeOrigins(FloatBuffer.wrap(origins), tile);
      (tile.canWait ? this.waitingLater : this.waiting).incrementAndGet();
      this.asked.add(new LandCard.Question(key, tile, version, known, origins, houses));
   }

   /** What one piece costs the card, close ones and far ones, and what a frame may cost it now. */
   String cost() {
      return String.format(java.util.Locale.ROOT, "%.2f and %.2f ms for a piece on the card, at most %.1f ms at once", this.millis[0], this.millis[1], this.most);
   }

   /** Null as long as it isn't given up. */
   @Nullable Why why() {
      return this.why;
   }

   void giveUp(Why why, String reason) {
      if (!this.broken) {
         this.why = why;
         this.broken = true;
         Uranium.LOGGER.warn("The processor works out distant land alone from now on: {}", reason);
      }
   }

   private void collect() {
      for (LandCard.Question question = this.asked.poll(); question != null; question = this.asked.poll()) {
         this.row(question.tile).add(question);
      }
   }

   private Deque<LandCard.Question> row(LandTile tile) {
      return tile.isFirst ? this.first : tile.canWait ? this.later : this.questions;
   }

   /** The view has changed: place says for each question where it belongs now. Only on the render thread, like all that has to do with these rows. */
   void sort(Consumer<LandCard.Question> place) {
      this.collect();
      List<LandCard.Question> all = new ArrayList<>(this.first);
      all.addAll(this.questions);
      all.addAll(this.later);
      this.first.clear();
      this.questions.clear();
      this.later.clear();

      for (LandCard.Question question : all) {
         boolean could = question.tile.canWait;
         place.accept(question);
         if (could && !question.tile.canWait) {
            this.waitingLater.decrementAndGet();
            this.waiting.incrementAndGet();
         }

         this.row(question.tile).add(question);
      }
   }

   private Deque<LandCard.Question> nextRow() {
      if (this.first.isEmpty() || !this.questions.isEmpty() && this.batchesOfFirst >= OTHERS_EVERY - 1) {
         this.batchesOfFirst = 0;
         return this.questions.isEmpty() ? this.later : this.questions;
      }

      this.batchesOfFirst++;
      return this.first;
   }

   /** Which part of the time of a frame far land may take from the card. */
   static float share(boolean isMissing, boolean isSimple) {
      return isMissing ? SHARE_HURRY : isSimple ? SHARE_SIMPLE : SHARE;
   }

   /** share: see there. complete: there is land everywhere, if only coarse. */
   void work(float share, boolean maySubmit, boolean complete) {
      this.collect();
      if (this.broken) {
         this.refuse();
      } else {
         try {
            if (!this.ready) {
               if (this.pipelines.isBroken()) {
                  this.giveUp(Why.PROGRAMS, "its programs could not be translated");
               } else if (this.pipelines.isReady()) {
                  this.create();
                  this.ready = !this.broken;
               }

               return;
            }

            for (LandCard.Batch batch : this.batches) {
               batch.receive();
            }

            long now = System.nanoTime();
            if (!maySubmit) {
               this.lastFrame = now;
               return;
            }

            float frame = (float)(now - this.lastFrame) / 1000000.0F;
            this.usualFrame += 0.05F * (Math.min(frame, 50.0F) - this.usualFrame);
            // Once there is land everywhere, finer land may not take longer than the rest of a frame. Smaller batches than that cost the card much more for each piece.
            this.most = complete ? Math.clamp(this.usualFrame, 1.0F, MOST) : MOST;
            this.credit = Math.min(this.credit + frame * share, this.most);
            this.lastFrame = now;
            int submitted = 0;
            long submitStart = now;

            for (LandCard.Batch batch : this.batches) {
               if (submitted >= 2 || submitted > 0 && System.nanoTime() - submitStart >= 2000000L) {
                  return;
               }

               // Only few can be on their way, so each one has to be worth it.
               if (this.credit > (this.most < MOST ? 0.8F * this.most : 0.0F) && batch.isFree()) {
                  List<LandCard.Question> next = this.next(this.credit);
                  if (next.isEmpty()) {
                     return;
                  }

                  batch.draw(next);
                  this.credit = this.credit - next.size() * this.millis(next.getFirst().tile.level);
                  submitted++;
               }
            }
         } catch (RuntimeException e) {
            Uranium.LOGGER.warn("Could not use the graphics card for distant land", e);
            this.giveUp(Why.ERROR, "an error");
         }
      }
   }

   private float millis(int level) {
      return this.millis[LandPrograms.isFar(level) ? 1 : 0];
   }

   private List<LandCard.Question> next(float time) {
      List<LandCard.Question> result = new ArrayList<>();
      Deque<LandCard.Question> row = this.nextRow();
      if (row.isEmpty()) {
         return result;
      }

      int level = row.getFirst().tile.level;
      int most = Math.min(Math.max(this.most < MOST ? 1 : 8, (int)(time / this.millis(level))), Math.min(592 / LandPrograms.side(level), 1152 / LandPrograms.lastSide(level)));
      Iterator<LandCard.Question> all = row.iterator();

      while (all.hasNext() && result.size() < most) {
         LandCard.Question question = all.next();
         if (question.tile.level == level) {
            all.remove();
            result.add(question);
         }
      }

      (row == this.later ? this.waitingLater : this.waiting).addAndGet(-result.size());
      return result;
   }

   private void refuse() {
      List<LandCard.Answer> answers = new ArrayList<>();

      for (LandCard.Batch batch : this.batches) {
         batch.refuse(answers);
      }

      for (Deque<LandCard.Question> row : List.of(this.first, this.questions, this.later)) {
         row.forEach(question -> answers.add(new LandCard.Answer(question, null, null)));
         (row == this.later ? this.waitingLater : this.waiting).addAndGet(-row.size());
         row.clear();
      }

      if (!answers.isEmpty()) {
         this.listener.accept(answers);
      }
   }

   private void create() {
      LandPrograms programs = this.programs;
      ByteBuffer hashes = MemoryUtil.memAlloc(programs.hashBytes());
      programs.writeHashes(hashes);
      this.tables[0] = upload("hashes", hashes.flip());
      this.tables[1] = upload("layers", programs.layerEntries(), programs::writeLayers);
      this.tables[2] = upload("heights", programs.layers() * programs.samples(), programs::writeHeights);
      this.tables[4] = upload("curves", Math.max(1, programs.curves()), programs::writeCurves);
      int side = 0;
      int last = 0;

      for (int level = 0; level <= 3; level++) {
         side = Math.max(side, LandPrograms.side(level));
         last = Math.max(last, LandPrograms.lastSide(level) * programs.rows(level));
      }

      // Every sample of a column lies beside the others, so the tallest worlds don't fit into the pictures of every card.
      int widest = Math.max(side * programs.samples(), last);
      int most = RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSize();
      if (widest > most) {
         this.giveUp(Why.TALL, "this world is so tall that it needs pictures " + widest + " wide, and this card has " + most + " at most");
         return;
      }

      for (CardPipelines.Step step : CardPipelines.Step.values()) {
         GpuFormat[] formats = CardPipelines.formats(step, programs.columnTextures());
         LandCard.Target[] all = this.targets[step.ordinal()] = new LandCard.Target[formats.length];

         for (int i = 0; i < all.length; i++) {
            all[i] = switch (step) {
               case COLUMNS -> LandCard.Target.create(formats[i], side * programs.pages(), 592);
               case DENSITY -> LandCard.Target.create(formats[i], side * programs.samples(), 592);
               case BLOCKS -> LandCard.Target.create(formats[i], last, 1152);
               case SURFACE -> LandCard.Target.create(formats[i], 34, 592);
            };
         }
      }

      for (int i = 0; i < 12; i++) {
         this.batches.add(new LandCard.Batch());
      }

      Uranium.LOGGER.info("The graphics card works out distant land");
   }

   private static GpuBuffer upload(String name, int entries, Consumer<FloatBuffer> writer) {
      ByteBuffer data = MemoryUtil.memCalloc(entries * 16);
      writer.accept(data.asFloatBuffer());
      return upload(name, data);
   }

   private static GpuBuffer upload(String name, ByteBuffer data) {
      try {
         return RenderSystem.getDevice().createBuffer(() -> "Distant land: " + name, 256, data);
      } finally {
         MemoryUtil.memFree(data);
      }
   }

   boolean isRead() {
      return this.batches.stream().anyMatch(LandCard.Batch::isRead);
   }

   @Override
   public String toString() {
      return this.broken
         ? "without the graphics card"
         : (
            !this.ready
               ? "graphics card not ready"
               : "%d pieces from the graphics card, %.3f ms for a close one, %.3f ms for a far one".formatted(this.answered, this.millis[0], this.millis[1])
         );
   }

   @Override
   public void close() {
      this.batches.forEach(LandCard.Batch::close);
      this.batches.clear();

      for (LandCard.Target[] all : this.targets) {
         for (int i = 0; all != null && i < all.length; i++) {
            if (all[i] != null) {
               all[i].close();
            }
         }
      }

      for (GpuBuffer table : this.tables) {
         if (table != null) {
            table.close();
         }
      }
   }

   record Answer(LandCard.Question question, @Nullable CardLand land, @Nullable AtomicInteger left) implements AutoCloseable {
      @Override
      public void close() {
         if (this.left != null) {
            this.left.decrementAndGet();
         }
      }
   }

   private final class Batch implements AutoCloseable {
      private final GpuBuffer job = RenderSystem.getDevice().createBuffer(() -> "Distant land: job", 136, 48L);
      private GpuBuffer origins;
      private final GpuBuffer results;
      private final GpuQueryPool times = RenderSystem.getDevice().createTimestampQueryPool(2);
      private AtomicInteger left = new AtomicInteger();
      private List<LandCard.Question> questions = List.of();
      private @Nullable GpuFence fence;
      private @Nullable MappedView view;

      Batch() {
         LandPrograms programs = LandCard.this.programs;
         int pieces = 0;
         int bytes = 0;

         for (int level = 0; level <= 3; level++) {
            int most = Math.min(592 / LandPrograms.side(level), 1152 / LandPrograms.lastSide(level));
            pieces = Math.max(pieces, most);
            bytes = Math.max(bytes, most * programs.bytes(level));
         }

         this.origins = this.origins((long)pieces * programs.layers() * 16L * 2L);
         this.results = RenderSystem.getDevice().createBuffer(() -> "Distant land: results", 9, bytes);
      }

      private GpuBuffer origins(long bytes) {
         return RenderSystem.getDevice().createBuffer(() -> "Distant land: origins", 264, bytes);
      }

      boolean isFree() {
         return this.fence == null && this.view == null;
      }

      void draw(List<LandCard.Question> questions) {
         this.questions = questions;
         LandPrograms programs = LandCard.this.programs;
         int count = questions.size();
         int level = questions.getFirst().tile.level;
         CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
         float[] houses = LandPrograms.houses(questions.stream().map(LandCard.Question::houses).toList());
         ByteBuffer data = MemoryUtil.memAlloc(Math.max(48, count * programs.layers() * 16 + houses.length * 4));

         try {
            programs.writeJob(data, level, count);
            encoder.writeToBuffer(this.job.slice(), data.flip());
            data.clear();
            FloatBuffer numbers = data.asFloatBuffer();
            questions.forEach(question -> numbers.put(question.origins));
            numbers.put(houses);
            data.limit(numbers.position() * 4);
            if (data.limit() > this.origins.size()) {
               this.origins.close();
               this.origins = this.origins(data.limit() * 2L);
            }

            encoder.writeToBuffer(this.origins.slice(0L, data.limit()), data);
         } finally {
            MemoryUtil.memFree(data);
         }

         int var16 = LandPrograms.side(level);
         int last = LandPrograms.lastSide(level);
         boolean far = LandPrograms.isFar(level);
         encoder.writeTimestamp(this.times, 0);
         this.draw(encoder, CardPipelines.Step.COLUMNS, var16 * programs.pages(), var16 * count, null);
         this.draw(encoder, CardPipelines.Step.DENSITY, var16 * programs.samples(), var16 * count, CardPipelines.Step.COLUMNS);
         this.draw(encoder, far ? CardPipelines.Step.SURFACE : CardPipelines.Step.BLOCKS, last * programs.rows(level), last * count, CardPipelines.Step.DENSITY);
         long offset = 0L;

         for (int i = 0; i < programs.resultTextures(); i++) {
            encoder.copyTextureToBuffer(
               LandCard.this.targets[CardPipelines.Step.COLUMNS.ordinal()][i].texture, this.results, offset, 0, 0, 0, var16, var16 * count
            );
            offset += (long)count * LandPrograms.columnBytes(level);
         }

         encoder.copyTextureToBuffer(
            LandCard.this.targets[(far ? CardPipelines.Step.SURFACE : CardPipelines.Step.BLOCKS).ordinal()][0].texture,
            this.results,
            offset,
            0,
            0,
            0,
            last * programs.rows(level),
            last * count
         );
         encoder.writeTimestamp(this.times, 1);
         this.fence = encoder.createFence();
      }

      private void draw(CommandEncoder encoder, CardPipelines.Step step, int width, int height, CardPipelines.@Nullable Step before) {
         Builder description = RenderPassDescriptor.builder(() -> "Ground of distant land", LandCard.this.pipelines.layout(step));

         for (LandCard.Target target : LandCard.this.targets[step.ordinal()]) {
            // Not loading would change the layout, and nothing orders that behind the batch before.
            description.withAttachment(target.view);
         }

         GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);

         try (RenderPass pass = encoder.createRenderPass(description.build())) {
            pass.setPipeline(LandCard.this.pipelines.get(step));
            pass.enableScissor(0, 0, width, height);
            pass.setUniform("LandJob", this.job);

            for (int i = 0; i < CardPipelines.TABLES.length; i++) {
               pass.setUniform(CardPipelines.TABLES[i], LandCard.this.tables[i] == null ? this.origins : LandCard.this.tables[i]);
            }

            for (int i = 0; before != null && i < LandCard.this.targets[before.ordinal()].length; i++) {
               pass.setUniform(
                  before == CardPipelines.Step.COLUMNS ? "Columns" + i : (i == 0 ? "Density" : "Tunnels"),
                  LandCard.this.targets[before.ordinal()][i].view,
                  sampler
               );
            }

            pass.draw(3, 1, 0, 0);
         }
      }

      void receive() {
         if (this.view != null && this.left.get() == 0) {
            this.view.close();
            this.view = null;
         }

         if (this.fence != null && this.fence.awaitCompletion(0L)) {
            this.fence.close();
            this.fence = null;
            int count = this.questions.size();
            int level = this.questions.getFirst().tile.level;
            this.measure(level, count);
            AtomicInteger left = this.left = new AtomicInteger(count);
            this.view = this.results.map(0L, (long)count * LandCard.this.programs.bytes(level), true, false);
            List<LandCard.Answer> answers = new ArrayList<>();

            for (int i = 0; i < count; i++) {
               CardLand land = new CardLand(this.view.data(), LandCard.this.programs, level, i, count);
               if (LandWorkers.isLong(this.questions.get(i).tile)) {
                  left.decrementAndGet();
                  answers.add(new LandCard.Answer(this.questions.get(i), land.copy(), null));
               } else {
                  answers.add(new LandCard.Answer(this.questions.get(i), land, left));
               }
            }

            this.questions = List.of();
            LandCard.this.answered += count;
            LandCard.this.listener.accept(answers);
         }
      }

      private void measure(int level, int count) {
         OptionalLong from = this.times.getValue(0);
         OptionalLong to = this.times.getValue(1);
         if (from.isPresent() && to.isPresent() && to.getAsLong() > from.getAsLong()) {
            int kind = LandPrograms.isFar(level) ? 1 : 0;
            float time = (float)(to.getAsLong() - from.getAsLong()) * RenderSystem.getDevice().getDeviceInfo().timestampPeriod() / 1000000.0F / count;
            LandCard.this.millis[kind] = LandCard.this.millis[kind] + (time - LandCard.this.millis[kind]) * 0.2F;
         }
      }

      void refuse(List<LandCard.Answer> answers) {
         this.questions.forEach(question -> answers.add(new LandCard.Answer(question, null, null)));
         this.questions = List.of();
      }

      @Override
      public void close() {
         if (this.view != null) {
            this.view.close();
         }

         if (this.fence != null) {
            this.fence.close();
         }

         this.job.close();
         this.origins.close();
         this.results.close();
         this.times.close();
      }

      private boolean isRead() {
         return this.view != null && this.left.get() > 0;
      }
   }

   /** Why the processor makes far land alone, for the player: uranium.land.processor.wrong and so on. */
   enum Why {
      WRONG, PROGRAMS, TALL, ERROR;

      String key() {
         return "uranium.land.processor." + this.name().toLowerCase(java.util.Locale.ROOT);
      }
   }

   record Question(long key, LandTile tile, long version, int known, float[] origins, float[] houses) {
   }

   private record Target(GpuTexture texture, GpuTextureView view) implements AutoCloseable {
      static LandCard.Target create(GpuFormat format, int width, int height) {
         GpuTexture texture = RenderSystem.getDevice().createTexture("Ground of distant land", 14, format, width, height, 1, 1);
         return new LandCard.Target(texture, RenderSystem.getDevice().createTextureView(texture));
      }

      @Override
      public void close() {
         this.view.close();
         this.texture.close();
      }
   }
}
