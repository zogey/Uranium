package dev.uranium.client.distant;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

final class LandPaints implements AutoCloseable {
   static final int TEXELS = 3;
   private static final int INTS = 6;
   /** What the shader does with it: leaves have others behind their holes, vines have nothing there, and roots stand across their block. */
   static final int LEAVES = 0x100000;
   /** The bit between the average and the rest: this is lava. The shader hands it on, nothing reads it now. */
   static final int LAVA = 0x8000;
   /** The same bit of a paint that turns, which lava never does: the game only mirrors this picture or turns it by half, as that of stone, so its lines always run the same way. */
   static final int NO_QUARTER = 0x8000;
   static final int HANGING = 0x200000;
   static final int CROSS = 0x400000;
   /** Of what stands across: from this bit on the shape of Sprouts, then whether the game moves it a little to the side (1) or also down (2), then whether it is thick, and whether it is the head of a sunflower. */
   static final int SHAPE = 23;
   static final int MOVES = 25;
   static final int THICK = 27;
   static final int HEAD = 28;
   /** Together with HANGING and CROSS: one face of a block with a shape of its own. From FACE on which way it looks, from TURNED on how its picture lies on it. */
   static final int PART = Integer.MIN_VALUE;
   static final int FACE = 23;
   static final int TURNED = 26;
   /** With PART: the face leans, as those of torches on a wall. Its box then holds three of its corners: see BlockPalette.leaning. */
   static final int LEANS = 1 << 29;
   /** From this bit on: the paint that a wall has from its second block on, 0 for the same all the way down. */
   static final int BELOW = 23;
   static final int MOST_BELOW = 512;
   /** A picture without a tint has white there. Any other color is what one sees through it, as behind ice. */
   static final int MOST_BEHIND = 254;

   /** What has to lie behind a block that hides only a part of it, so that both together have the mixed color. */
   static int behind(int mixed, float[] block, float opaque) {
      int behind = 0;
      for (int i = 0; i < 3; i++) {
         float all = (mixed >> 10 - 5 * i & 31) * 255 / 31.0F;
         behind = behind << 8 | Math.clamp(Math.round((all - block[i] * opaque) / (1.0F - opaque)), 0, MOST_BEHIND);
      }

      return behind;
   }

   private final int most = Math.min(32768, RenderSystem.getDevice().getDeviceInfo().limits().maxTexelBufferElements() / 3);
   private final Map<LandPaints.Paint, Integer> numbers = new ConcurrentHashMap<>();
   // Number 0 is the still water of the game. No rectangle names it: the shader takes it for every surface of water. While its average is 0, water stays plain.
   private volatile int count = 1;
   private final int[] all = new int[6 * this.most];
   private final GpuBuffer buffer = RenderSystem.getDevice().createBuffer(() -> "Paints of distant land", 264, this.all.length * 4L);
   private int uploaded;
   private List<LandPaints.Paint> inOrder = List.of();

   // Water keeps the color it has from its landscape, depth and ground. Only what makes a texel lighter or darker than the average comes on top.
   synchronized void water(LandPaints.Layer layer, int average) {
      this.all[1] = average;
      this.put(2, layer);
      this.uploaded = 0;
   }

   /** Whether there is room for looks that only make a border softer. */
   boolean isRoomy() {
      return this.count < this.most / 4 * 3;
   }

   int number(List<LandPaints.Layer> layers, boolean turns, int look, int tint, int average) {
      return this.number(layers, turns, look, tint, average, 0L);
   }

   /** box: for a PART where it begins and ends in its block, three bytes each. */
   int number(List<LandPaints.Layer> layers, boolean turns, int look, int tint, int average, long box) {
      LandPaints.Paint paint = new LandPaints.Paint(layers.getFirst(), layers.size() > 1 && box == 0L ? layers.getLast() : null, turns, look, tint, box);
      Integer known = this.numbers.get(paint);
      return known != null ? 32768 | known : this.add(paint, average);
   }

   private synchronized int add(LandPaints.Paint paint, int average) {
      Integer known = this.numbers.get(paint);
      if (known != null) {
         return 32768 | known;
      }

      int number = this.count;
      if (number == this.most) {
         return average;
      }

      int at = number * 6;
      this.all[at] = average
         | (paint.over == null ? 0 : 65536)
         | (paint.base.tinted ? 131072 : 0)
         | (paint.over != null && paint.over.tinted ? 262144 : 0)
         | (paint.turns ? 524288 : 0)
         | paint.look;
      this.all[at + 1] = paint.tint;
      this.put(at + 2, paint.base);
      this.put(at + 4, paint.over);
      if (paint.box != 0L) {
         this.all[at + 4] = (int)paint.box;
         this.all[at + 5] = (int)(paint.box >>> 32);
      }

      this.count = number + 1;
      this.numbers.put(paint, number);
      return 32768 | number;
   }

   private void put(int at, LandPaints.@Nullable Layer layer) {
      if (layer != null) {
         this.all[at] = layer.x | layer.y << 16;
         this.all[at + 1] = layer.width | (layer.way & 3) << 14 | layer.height << 16 | (layer.way >> 2) << 31;
      }
   }

   /** For reports: the pictures of a number, the lower one first. */
   List<LandPaints.Layer> layers(int color) {
      for (Map.Entry<LandPaints.Paint, Integer> known : this.numbers.entrySet()) {
         if (known.getValue() == (color & 32767)) {
            LandPaints.Paint paint = known.getKey();
            return paint.over == null ? List.of(paint.base) : List.of(paint.base, paint.over);
         }
      }

      return List.of();
   }

   /** What the number stands for, or null. In the order of the numbers, so a paint comes after the one that lies below it. */
   synchronized @Nullable Paint paint(int number) {
      if (this.inOrder.size() < this.count - 1) {
         LandPaints.Paint[] all = new LandPaints.Paint[this.count - 1];
         this.numbers.forEach((paint, at) -> all[at - 1] = paint);
         this.inOrder = List.of(all);
      }

      return number > 0 && number <= this.inOrder.size() ? this.inOrder.get(number - 1) : null;
   }

   /** The number of a paint from another game, with LandColors.TEXTURED. Without it if there is no room left. */
   int number(LandPaints.Paint paint, int average) {
      Integer known = this.numbers.get(paint);
      return known != null ? 32768 | known : this.add(paint, average);
   }

   int average(int color) {
      return (color & 32768) == 0 ? color : this.all[(color & 32767) * 6] & 32767;
   }

   synchronized void upload() {
      int from = this.uploaded;
      int count = this.count - from;
      if (count != 0) {
         ByteBuffer data = MemoryUtil.memAlloc(count * 6 * 4);
         data.asIntBuffer().put(this.all, from * 6, count * 6);
         this.uploaded += count;

         try {
            RenderSystem.getDevice().createCommandEncoder().writeToBuffer(this.buffer.slice(from * 6L * 4L, data.remaining()), data);
         } finally {
            MemoryUtil.memFree(data);
         }
      }
   }

   GpuBuffer buffer() {
      return this.buffer;
   }

   @Override
   public void close() {
      this.buffer.close();
   }

   /** way: how the picture lies on the face, see BlockPalette.turned. A picture is never 16384 pixels wide, so the shader finds it in the free bits of the size. */
   record Layer(int x, int y, int width, int height, boolean tinted, int way) {
      Layer turned(int way) {
         return new LandPaints.Layer(this.x, this.y, this.width, this.height, this.tinted, way);
      }
   }

   record Paint(LandPaints.Layer base, LandPaints.@Nullable Layer over, boolean turns, int look, int tint, long box) {
   }
}
