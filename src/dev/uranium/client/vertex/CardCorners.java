package dev.uranium.client.vertex;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.Uranium;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.metal.MetalComputePipeline;
import dev.uranium.client.vulkan.ComputePipeline;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * The graphics card works out the corners of the mobs' boxes. The shapes lie in a table on the card, each frame only sends poses, looks and a
 * list of boxes. A compute step writes the same bytes the processor would have written, to the same place of the game's own vertex buffer,
 * so nothing behind it knows the difference. Only on the render thread.
 */
public final class CardCorners {
   static final int POSE_BYTES = 64;
   static final int LOOK_BYTES = 32;
   private static final int BOX_BYTES = 16;
   /** With fewer boxes the step costs more than it saves. A guess. */
   private static final int FEWEST = 64;
   private static final int TABLE_BYTES = 8 << 20;
   /** Room for new shapes in one frame. The rest waits for the next one. */
   private static final int NEW_BYTES = 256 << 10;
   private static final int MOST_TABLES = 16;
   private static final int GROUP = 64;
   /** JOML can be told to round once where it rounds twice. The shader rounds twice. */
   private static final boolean SAME_MATHS = org.joml.Math.fma(1.0F + 0x1p-12F, 1.0F + 0x1p-12F, -(1.0F + 0x1p-11F)) == 0.0F;
   /** With entities.single_corners every corner is a piece of work of its own. The card does thousands at once, a box does its 24 one after the other. */
   private static boolean singleCorners = UraniumMixinPlugin.states().isOn("entities.single_corners");
   /** Only Turns sets it. The table of shapes and the free slots stay for the next time. */
   private static boolean resting;
   /** So many corners each box gets there. Those with fewer leave some out, shapes with more stay with the processor. */
   private static final int CORNERS = 24;
   /** Vulkan promises 65535 groups in one step. */
   private static final int MOST_SINGLE = 65535 * GROUP / CORNERS;
   /** {@code precise} keeps the card from joining a multiplication and an addition, which would round differently. */
   private static final String START = """
      #version 460
      layout(local_size_x = 64) in;
      layout(std430, set = 0, binding = 0) readonly buffer Frame { uint frame[]; };
      layout(std430, set = 0, binding = 1) readonly buffer Shapes { uint shapes[]; };
      layout(std430, set = 0, binding = 2) writeonly buffer Corners { uint corners[]; };
      layout(push_constant) uniform Where { uint boxes; uint boxCount; uint looks; };

      uint moved(uint row, vec3 place) {
         precise float z = uintBitsToFloat(frame[row + 2]) * place.z;
         precise float sumZ = z + uintBitsToFloat(frame[row + 3]);
         precise float y = uintBitsToFloat(frame[row + 1]) * place.y;
         precise float sumY = y + sumZ;
         precise float x = uintBitsToFloat(frame[row]) * place.x;
         precise float sumX = x + sumY;
         return floatBitsToUint(sumX);
      }

      uint onTexture(uint start, uint length, uint at) {
         precise float part = uintBitsToFloat(length) * uintBitsToFloat(at);
         precise float sum = uintBitsToFloat(start) + part;
         return floatBitsToUint(sum);
      }

      uint opposite(uint normal) {
         return (256 - (normal & 255)) & 255 | ((256 - (normal >> 8 & 255)) & 255) << 8 | ((256 - (normal >> 16 & 255)) & 255) << 16;
      }
      """;
   private static final String BOX_BY_BOX = START + """
      void main() {
         if (gl_GlobalInvocationID.x >= boxCount) return;
         uint box = boxes + gl_GlobalInvocationID.x * 4;
         uint shape = frame[box], pose = frame[box + 1] * 16, look = looks + frame[box + 2] * 8, to = frame[box + 3];
         uint color = frame[look], overlay = frame[look + 1], light = frame[look + 2];
         uint u = frame[look + 4], v = frame[look + 5], width = frame[look + 6], height = frame[look + 7];
         uint end = shape + 1 + shapes[shape] * 6;
         for (uint corner = shape + 1; corner < end; corner += 6, to += 9) {
            vec3 place = uintBitsToFloat(uvec3(shapes[corner], shapes[corner + 1], shapes[corner + 2]));
            uint side = shapes[corner + 5];
            uint normal = frame[pose + 12 + (side >> 1)];
            corners[to] = moved(pose, place);
            corners[to + 1] = moved(pose + 4, place);
            corners[to + 2] = moved(pose + 8, place);
            corners[to + 3] = color;
            corners[to + 4] = onTexture(u, width, shapes[corner + 3]);
            corners[to + 5] = onTexture(v, height, shapes[corner + 4]);
            corners[to + 6] = overlay;
            corners[to + 7] = light;
            corners[to + 8] = (side & 1) == 0 ? normal : opposite(normal);
         }
      }
      """;
   private static final String CORNER_BY_CORNER = START + """
      void main() {
         uint number = gl_GlobalInvocationID.x / 24, at = gl_GlobalInvocationID.x % 24;
         if (number >= boxCount) return;
         uint box = boxes + number * 4;
         uint shape = frame[box];
         if (at >= shapes[shape]) return;
         uint pose = frame[box + 1] * 16, look = looks + frame[box + 2] * 8, to = frame[box + 3] + at * 9, corner = shape + 1 + at * 6;
         vec3 place = uintBitsToFloat(uvec3(shapes[corner], shapes[corner + 1], shapes[corner + 2]));
         uint side = shapes[corner + 5];
         uint normal = frame[pose + 12 + (side >> 1)];
         corners[to] = moved(pose, place);
         corners[to + 1] = moved(pose + 4, place);
         corners[to + 2] = moved(pose + 8, place);
         corners[to + 3] = frame[look];
         corners[to + 4] = onTexture(frame[look + 4], frame[look + 6], shapes[corner + 3]);
         corners[to + 5] = onTexture(frame[look + 5], frame[look + 7], shapes[corner + 4]);
         corners[to + 6] = frame[look + 1];
         corners[to + 7] = frame[look + 2];
         corners[to + 8] = (side & 1) == 0 ? normal : opposite(normal);
      }
      """;
   private static final ComputePipeline.Binding[] BINDINGS = new ComputePipeline.Binding[]{
      new ComputePipeline.Binding(0, 7), new ComputePipeline.Binding(1, 7), new ComputePipeline.Binding(2, 7)
   };
   private static @Nullable CardCorners current;
   private static boolean broken;
   /** Counts all tables ever made, so a shape never mistakes its place in an old one for a place in this one. */
   private static int tables;
   /** Null on Metal. */
   private final @Nullable VulkanDevice device;
   private final List<Slot> slots = new ArrayList<>();
   private StorageBuffer table;
   private int tableWords;
   private int ownTables;
   private boolean full;
   private @Nullable CardCheck check;
   private final CardWatch watch;
   private boolean checked;
   /** Already in use by the helpers of entities.early_poses. */
   private @Nullable Slot ahead;
   /** The list of boxes of this upload, which entries they came from, and the first box of each. Used again and again. */
   private int[] lines = new int[0];
   private int[] taken = new int[0];
   private int[] firsts = new int[0];

   private CardCorners(@Nullable VulkanDevice device) {
      this.device = device;
      this.newTable();
      this.watch = new CardWatch(device);
      VulkanAccess.beforeClose(this::close);
   }

   /** Only between two frames: then no batch waits for its copy. */
   public static void use(boolean on) {
      resting = !on;
   }

   /** Only between two frames. Every slot knows for which way its program was made. */
   public static void useSingle(boolean on) {
      singleCorners = on;
   }

   /** For reports. */
   public static String worker() {
      if (!UraniumMixinPlugin.states().isOn("entities.card_corners")) {
         return "the processor (entities.card_corners is off)";
      }

      return broken ? "the processor (the card was refused, see the log)"
         : !SAME_MATHS ? "the processor (JOML rounds in another way)"
         : current == null ? "the processor (never " + FEWEST + " boxes at once yet)"
         : current.check != null ? "the processor (the card is being checked)" : "the graphics card from " + FEWEST + " boxes on, checked";
   }

   static boolean isResting() {
      return resting;
   }

   /** Until the card has shown that it gets the same bits, the processor does everything. */
   private boolean isProven() {
      if (this.check == null) {
         return true;
      }

      if (!this.check.hasArrived()) {
         return false;
      }

      boolean same = this.check.isSame();
      this.check.close();
      this.check = null;
      if (same) {
         this.checked = true;
         Uranium.LOGGER.info("The graphics card gets the same corners for mobs as the processor and takes over");
      } else {
         this.giveUp("The graphics card gets other corners for mobs than the processor, so the processor goes on with them (entities.card_corners)");
      }

      return same;
   }

   private boolean isStillRight() {
      if (this.watch.isRight()) {
         return true;
      }

      this.giveUp("The graphics card drew other corners for a mob than the processor would have, so the processor goes on with them (entities.card_corners)");
      return false;
   }

   private void giveUp(String why) {
      broken = true;
      Uranium.LOGGER.warn(why);
      this.close();
   }

   /**
    * Boxes were left to the card, but the game's copy behind them never came, so nobody wrote their corners and the new shapes never reached the
    * table. That must not happen a second time.
    */
   static void neverSent() {
      if (current != null) {
         current.giveUp("Something else took over the upload of the mobs, so the processor works out their corners from now on (entities.card_corners)");
      }
   }

   private static @Nullable CardCorners get() {
      if (broken || !SAME_MATHS || !VulkanAccess.isModern()) {
         return null;
      }

      VulkanDevice device = VulkanAccess.device();

      if (current == null || current.device != device) {
         CardCorners card = new CardCorners(device);
         current = card;
         card.check = new CardCheck(device, card);
      }

      return current;
   }

   /** Behind the loading screen: making the program and the boxes for the check takes more than 20 ms, which the first mob in view would have to wait for. */
   public static void prepare() {
      try {
         if (!resting) {
            get();
         }
      } catch (RuntimeException e) {
         broken = true;
         Uranium.LOGGER.error("The graphics card can't work out the corners of mobs, the processor goes on with it", e);
      }
   }

   /**
    * Takes over all boxes the card can do and sets their targets to 0. Null: it takes none, and nothing has changed.
    *
    * @param details for each box its pose, light, overlay and color
    * @param order the boxes in the order of their targets
    * @param boxes how many they are together, whole models have many
    * @param ahead what memoryAhead() gave for this upload, or 0. The poses in it stay if there is room for the rest, then batch.poses() is the same.
    */
   static @Nullable Batch take(
      LateShape[] shapes, @Nullable Object[] extras, int[] details, long[] targets, int[] order, int ordered, int boxes, int poseCount, long start, int size, long ahead
   ) {
      if (boxes < FEWEST) {
         return null;
      }

      try {
         CardCorners card = get();
         return card == null || !card.isProven() || !card.isStillRight() ? null : card.gather(shapes, extras, details, targets, order, ordered, boxes, poseCount, start, size, ahead);
      } catch (RuntimeException e) {
         broken = true;
         Uranium.LOGGER.error("The graphics card can't work out the corners of mobs, the processor goes on with it", e);
         return null;
      }
   }

   /** Memory for the poses of the next upload, before it is known what else goes into it. 0: the card doesn't take part, or doesn't yet. */
   static long memoryAhead(int poses, int boxes) {
      CardCorners card = current;
      if (card == null || resting || broken || card.check != null || card.ahead != null || card.device != VulkanAccess.device()) {
         return 0L;
      }

      card.ahead = card.slot(poses * (long)POSE_BYTES + boxes * (long)(BOX_BYTES + LOOK_BYTES) + NEW_BYTES);
      return card.ahead.memory.address();
   }

   /** The upload is over, or never came. */
   static void forgetAhead(long memory) {
      if (memory != 0L && current != null && current.ahead != null && current.ahead.memory.address() == memory) {
         current.ahead.busy = false;
         current.ahead = null;
      }
   }

   private Slot slotFor(long bytes, long ahead) {
      Slot slot = this.ahead;
      if (slot == null || slot.memory.address() != ahead || slot.memory.size() < bytes) {
         return this.slot(bytes);
      }

      this.ahead = null;
      return slot;
   }

   @Nullable Batch gather(
      LateShape[] shapes, @Nullable Object[] extras, int[] details, long[] targets, int[] order, int ordered, int boxes, int poseCount, long start, int size, long ahead
   ) {
      if (this.full) {
         if (this.ownTables == MOST_TABLES) {
            this.giveUp("Something makes new mob models all the time, the processor goes on with their corners");
            return null;
         }

         this.newTable();
      }

      int boxStart = poseCount * POSE_BYTES;
      int lookStart = boxStart + boxes * BOX_BYTES;
      int newStart = lookStart + ordered * LOOK_BYTES;
      Slot slot = this.slotFor((long)newStart + NEW_BYTES, ahead);
      long memory = slot.memory.address();
      Batch batch = new Batch(this, slot, memory, boxStart, lookStart, newStart, this.tableWords, size);
      if (this.lines.length < boxes * 4 || this.taken.length < ordered) {
         this.lines = new int[boxes * 6];
         this.taken = new int[ordered * 2];
         this.firsts = new int[ordered * 2];
      }

      // Put together here and copied in one go. The memory for the card is slow for many small writes.
      int[] lines = this.lines;
      int[] taken = this.taken;
      int[] firsts = this.firsts;
      int takenCount = 0;
      int boxCount = 0;
      int looks = 0;
      int lightBefore = 0;
      int overlayBefore = 0;
      int colorBefore = 0;
      Object extraBefore = null;

      for (int i = 0; i < ordered; i++) {
         int entry = order[i];
         Object extra = extras[entry];
         if (extra != null && extra.getClass() != TextureAtlasSprite.class) {
            continue;
         }

         LateShape shape = shapes[entry];
         WholeModel.Look whole = null;
         CubeVertices one = null;
         if (shape instanceof WholeModel.Look look) {
            if (singleCorners && (look.mostCorners > CORNERS || boxCount + look.boxes.length > MOST_SINGLE) || !this.isOnCard(look, batch)) {
               continue;
            }

            whole = look;
         } else if (shape instanceof CubeVertices box) {
            if (singleCorners && (box.vertexCount() > CORNERS || boxCount == MOST_SINGLE) || !this.isOnCard(box, batch)) {
               continue;
            }

            one = box;
         } else {
            continue;
         }

         int light = details[entry * 4 + 1];
         int overlay = details[entry * 4 + 2];
         int color = details[entry * 4 + 3];
         if (looks == 0 || light != lightBefore || overlay != overlayBefore || color != colorBefore || extra != extraBefore) {
            writeLook(memory + lookStart + (long)looks * LOOK_BYTES, (TextureAtlasSprite)extra, light, overlay, color);
            looks++;
            lightBefore = light;
            overlayBefore = overlay;
            colorBefore = color;
            extraBefore = extra;
         }

         int pose = details[entry * 4];
         int target = (int)(targets[entry] - start);
         taken[takenCount] = entry;
         firsts[takenCount++] = boxCount;
         if (whole == null) {
            line(lines, boxCount++ * 4, one.placeOnCard, pose, looks - 1, target / 4);
         } else {
            int[] places = whole.places;
            int[] poses = whole.poses;
            int[] starts = whole.starts;

            for (int box = 0; box < places.length; box++) {
               line(lines, boxCount++ * 4, places[box], pose + poses[box], looks - 1, (target + starts[box]) / 4);
            }
         }

         batch.skip(target, shape.size());
      }

      batch.boxes = boxCount;
      batch.lines = lines;
      batch.taken = taken;
      batch.firsts = firsts;
      batch.takenCount = takenCount;
      if (boxCount < FEWEST) {
         // The new shapes were not sent, so their places are worth nothing.
         if (batch.newBytes > 0) {
            for (int i = 0; i < ordered; i++) {
               if (shapes[order[i]] instanceof CubeVertices shape) {
                  forget(shape, batch.tableStart);
               } else if (shapes[order[i]] instanceof WholeModel.Look look) {
                  look.tableOfCard = 0;

                  for (CubeVertices shape : look.boxes) {
                     forget(shape, batch.tableStart);
                  }
               }
            }

            this.tableWords = batch.tableStart;
         }

         slot.busy = false;
         return null;
      }

      MemoryUtil.memIntBuffer(memory + boxStart, boxCount * 4).put(lines, 0, boxCount * 4);
      batch.skip(size, 0);
      // the first check has boxes of its own
      batch.watched = this.checked && this.watch.isDue(batch.newBytes > 0) && this.watch.isFree();

      for (int i = 0; i < takenCount; i++) {
         targets[taken[i]] = 0L;
      }

      return batch;
   }

   private static void line(int[] lines, int at, int place, int pose, int look, int target) {
      lines[at] = place;
      lines[at + 1] = pose;
      lines[at + 2] = look;
      lines[at + 3] = target;
   }

   private static void forget(CubeVertices shape, int tableStart) {
      if (shape.tableOfCard == tables && shape.placeOnCard >= tableStart) {
         shape.tableOfCard = 0;
      }
   }

   private boolean isOnCard(WholeModel.Look look, Batch batch) {
      if (look.tableOfCard == tables) {
         return true;
      }

      boolean all = true;

      for (int i = 0; i < look.boxes.length; i++) {
         // each one, so that all of them have been seen after the first time
         all &= this.isOnCard(look.boxes[i], batch);
         look.places[i] = look.boxes[i].placeOnCard;
      }

      if (all) {
         look.tableOfCard = tables;
      }

      return all;
   }

   /** Whether the shape lies in the table, or goes there with this upload. */
   private boolean isOnCard(CubeVertices shape, Batch batch) {
      if (shape.tableOfCard == tables) {
         return true;
      }

      if (!shape.seenForCard) {
         shape.seenForCard = true;
         return false;
      }

      int bytes = shape.wordsOnCard() * 4;
      if (!shape.fitsCard() || batch.newBytes + bytes > NEW_BYTES) {
         return false;
      }

      if (this.tableWords * 4L + bytes > TABLE_BYTES) {
         this.full = true;
         return false;
      }

      shape.writeForCard(batch.memory + batch.newStart + batch.newBytes);
      batch.newBytes += bytes;
      shape.placeOnCard = this.tableWords;
      shape.tableOfCard = tables;
      this.tableWords += bytes / 4;
      return true;
   }

   private static void writeLook(long out, @Nullable TextureAtlasSprite sprite, int light, int overlay, int color) {
      MemoryUtil.memPutInt(out, net.minecraft.util.ARGB.toABGR(color));
      MemoryUtil.memPutInt(out + 4L, overlay);
      MemoryUtil.memPutInt(out + 8L, light);
      MemoryUtil.memPutInt(out + 12L, 0);
      // -0 + 1 * x is x, also for x = -0
      MemoryUtil.memPutFloat(out + 16L, sprite == null ? -0.0F : sprite.getU0());
      MemoryUtil.memPutFloat(out + 20L, sprite == null ? -0.0F : sprite.getV0());
      MemoryUtil.memPutFloat(out + 24L, sprite == null ? 1.0F : sprite.getU1() - sprite.getU0());
      MemoryUtil.memPutFloat(out + 28L, sprite == null ? 1.0F : sprite.getV1() - sprite.getV0());
   }

   private void newTable() {
      if (this.table != null) {
         this.table.close();
      }

      this.table = StorageBuffer.deviceLocal(this.device, TABLE_BYTES, "Uranium mob shapes");
      this.tableWords = 0;
      this.full = false;
      this.ownTables++;
      tables++;
   }

   private Slot slot(long bytes) {
      Slot small = null;

      for (Slot slot : this.slots) {
         if (!slot.busy && slot.single == singleCorners) {
            if (slot.memory.size() >= bytes) {
               slot.busy = true;
               return slot;
            }

            small = slot;
         }
      }

      if (small != null) {
         this.slots.remove(small);
         small.close();
      }

      Slot slot = new Slot(this.device, bytes + bytes / 2L);
      this.slots.add(slot);
      return slot;
   }

   private void close() {
      EarlyPoses.stopAll();
      this.ahead = null;
      if (this.check != null) {
         this.check.close();
         this.check = null;
      }

      this.watch.close();
      this.table.close();
      this.slots.forEach(Slot::close);
      this.slots.clear();
      if (current == this) {
         current = null;
      }
   }

   /** The memory of one upload, and what the program needs to find it. Free again when the card is done with the frame. */
   private static final class Slot {
      private final StorageBuffer memory;
      /** The one on Vulkan, the other on Metal. */
      private final @Nullable ComputePipeline program;
      private final @Nullable MetalComputePipeline metalProgram;
      private final boolean single = singleCorners;
      private boolean busy = true;

      private Slot(@Nullable VulkanDevice device, long bytes) {
         this.memory = StorageBuffer.hostVisible(device, bytes, "Uranium mob poses");

         try {
            String source = this.single ? CORNER_BY_CORNER : BOX_BY_BOX;
            this.program = device == null ? null : new ComputePipeline(device, "card_corners", source, BINDINGS, 12, 1);
            this.metalProgram = device == null ? MetalComputePipeline.of("card_corners", source) : null;
         } catch (RuntimeException e) {
            this.memory.close();
            throw e;
         }
      }

      private void close() {
         this.memory.close();
         if (this.program != null) {
            this.program.close();
         }
      }
   }

   public static final class Batch {
      private final CardCorners card;
      private final Slot slot;
      private final StorageBuffer table;
      private final long memory;
      private final int boxStart;
      private final int lookStart;
      private final int newStart;
      private final int tableStart;
      private final int size;
      private int newBytes;
      private int boxes;
      private int[] lines;
      private int[] taken;
      private int[] firsts;
      private int takenCount;
      private boolean watched;
      /** Start and end of every piece the processor still writes. */
      private int[] rest = new int[64];
      private int restCount;
      private int done;

      private Batch(CardCorners card, Slot slot, long memory, int boxStart, int lookStart, int newStart, int tableStart, int size) {
         this.card = card;
         this.slot = slot;
         this.table = card.table;
         this.memory = memory;
         this.boxStart = boxStart;
         this.lookStart = lookStart;
         this.newStart = newStart;
         this.tableStart = tableStart;
         this.size = size;
      }

      long poses() {
         return this.memory;
      }

      long looks() {
         return this.memory + this.lookStart;
      }

      int boxes() {
         return this.boxes;
      }

      /** What compares this upload with the processor's corners, mostly null. */
      @Nullable CardWatch watch() {
         return this.watched ? this.card.watch : null;
      }

      private int entry(int i) {
         int at = Arrays.binarySearch(this.firsts, 0, this.takenCount, i);
         return at < 0 ? -at - 2 : at;
      }

      /** Which entry the box belongs to. This and the next two only until the next upload is put together. */
      int box(int i) {
         return this.taken[this.entry(i)];
      }

      /** The first box of the same entry. */
      int firstOf(int i) {
         return this.firsts[this.entry(i)];
      }

      /** In bytes from the start of the vertex buffer. */
      int target(int i) {
         return this.lines[i * 4 + 3] * 4;
      }

      private void skip(int start, int length) {
         if (start > this.done) {
            if (this.restCount * 2 == this.rest.length) {
               this.rest = Arrays.copyOf(this.rest, this.rest.length * 2);
            }

            this.rest[this.restCount * 2] = this.done;
            this.rest[this.restCount++ * 2 + 1] = start;
         }

         this.done = start + length;
      }

      /** Takes the place of the game's copy of the whole vertex buffer. */
      public void send(GpuBufferSlice source, GpuBufferSlice target) {
         if (this.card.device == null) {
            this.sendWithMetal(source, target.buffer(), target.offset());
            return;
         }

         // written -> read as corners
         this.send(VulkanAccess.vkBuffer(source.buffer()), source.offset(), VulkanAccess.vkBuffer(target.buffer()), target.offset(), 4L, 4L);
      }

      /** For the check: nothing but corners of the card, read by the processor. */
      void send(StorageBuffer target) {
         if (this.card.device == null) {
            this.sendWithMetal(null, target.metal(), 0L);
         } else {
            // written -> read by the processor
            this.send(0L, 0L, target.vkBuffer(), 0L, 16384L, 8192L);
         }
      }

      private void sendWithMetal(@Nullable GpuBufferSlice source, GpuBuffer to, long toOffset) {
         for (int i = 0; i < this.restCount; i++) {
            int start = this.rest[i * 2];
            MetalAccess.copy(source.buffer(), source.offset() + start, to, toOffset + start, this.rest[i * 2 + 1] - start);
         }

         if (this.newBytes > 0) {
            MetalAccess.copy(this.slot.memory.metal(), this.newStart, this.table.metal(), this.tableStart * 4L, this.newBytes);
         }

         MetalAccess.compute("Corners of mobs", pass -> {
            pass.use(this.slot.metalProgram).buffer(0, this.slot.memory.metal(), 0L).buffer(1, this.table.metal(), 0L).buffer(2, to, toOffset);
            try (MemoryStack stack = MemoryStack.stackPush()) {
               pass.constants(stack.malloc(12).putInt(this.boxStart / 4).putInt(this.boxes).putInt(this.lookStart / 4).flip());
            }

            pass.run(((this.slot.single ? this.boxes * CORNERS : this.boxes) + GROUP - 1) / GROUP, 1);
         });
         if (this.watched) {
            this.card.watch.copyWithMetal(to, toOffset);
            this.card.watch.sent(null);
         }

         Slot slot = this.slot;
         MetalAccess.later(() -> slot.busy = false);
      }

      private void send(long from, long fromOffset, long to, long toOffset, long readBy, long readAs) {
         VulkanAccess.submitCompute(this.card.device, "Corners of mobs", cmd -> this.record(cmd, from, fromOffset, to, toOffset, readBy, readAs));
         if (this.watched) {
            this.card.watch.sent(this.card.device);
         }

         Slot slot = this.slot;
         this.card.device.createCommandEncoder().queueForDestroy(() -> slot.busy = false);
      }

      private void record(VkCommandBuffer cmd, long from, long fromOffset, long to, long toOffset, long readBy, long readAs) {
         try (MemoryStack stack = MemoryStack.stackPush()) {
            if (this.restCount > 0) {
               try (VkBufferCopy.Buffer pieces = VkBufferCopy.calloc(this.restCount)) {
                  for (int i = 0; i < this.restCount; i++) {
                     int start = this.rest[i * 2];
                     pieces.get(i).srcOffset(fromOffset + start).dstOffset(toOffset + start).size(this.rest[i * 2 + 1] - start);
                  }

                  VK12.vkCmdCopyBuffer(cmd, from, to, pieces);
               }
            }

            if (this.newBytes > 0) {
               // an earlier step may still read the table, though never this part of it
               VulkanAccess.barrier(cmd, stack, 2048L, 0L, 4096L, 4096L);
               VkBufferCopy.Buffer shapes = VkBufferCopy.calloc(1, stack).srcOffset(this.newStart).dstOffset(this.tableStart * 4L).size(this.newBytes);
               VK12.vkCmdCopyBuffer(cmd, this.slot.memory.vkBuffer(), this.table.vkBuffer(), shapes);
               // copy written -> compute reads, and writes beside what was copied
               VulkanAccess.barrier(cmd, stack, 4096L, 4096L, 2048L, 25769803776L);
            }

            ComputePipeline program = this.slot.program;
            program.resetSlot(0);
            long set = program.allocateDescriptorSet(0, stack);
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            ComputePipeline.writeStorageBuffer(writes.get(0), stack, set, 0, this.slot.memory.vkBuffer(), 0L, -1L);
            ComputePipeline.writeStorageBuffer(writes.get(1), stack, set, 1, this.table.vkBuffer(), 0L, -1L);
            // toOffset is 0 in the game. A binding's own offset has to fit the card's alignment, 0 always does.
            ComputePipeline.writeStorageBuffer(writes.get(2), stack, set, 2, to, toOffset, this.size);
            program.updateDescriptorSets(writes);
            program.bind(cmd, stack, set);
            program.pushConstants(cmd, stack.malloc(12).putInt(this.boxStart / 4).putInt(this.boxes).putInt(this.lookStart / 4).flip());
            ComputePipeline.dispatch1D(cmd, this.slot.single ? this.boxes * CORNERS : this.boxes, GROUP);
            if (this.watched) {
               this.card.watch.record(cmd, stack, to, toOffset);
            }

            // by the copy and by the program
            VulkanAccess.barrier(cmd, stack, 4096L | 2048L, 4096L | 17179869184L, readBy, readAs);
         }
      }
   }
}
