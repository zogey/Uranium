package dev.uranium.client.distant;

import dev.uranium.distant.Horizon;
import dev.uranium.distant.Sight;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandView;
import java.util.Arrays;
import java.util.List;

final class LandOrder {
   private static final int SHIFT = 16;
   private static final int GROUPS = 32768;
   static final int ROW = 20;
   static final int CHANGING = 128;
   private static final float ROUNDING = 1.0E-6F;
   private final int[] counts = new int[32769];
   private int size;
   private double originX;
   private double originZ;
   private float[] cameNear = new float[0];
   private float[] cameFar = new float[0];
   private float[][] came = new float[7][0];
   private int[] placeOf = new int[0];
   int[] piece = new int[0];
   float[] minX = new float[0];
   float[] minZ = new float[0];
   float[] maxX = new float[0];
   float[] maxZ = new float[0];
   float[] bottom = new float[0];
   float[] top = new float[0];
   float[] floor = new float[0];
   float[] near = new float[0];
   float[] far = new float[0];
   int[] ending = new int[0];
   private float[] inside = new float[0];
   /** What the graphics card gets to know of each piece, in this order. Written by the thread that chooses, so that drawing only has to copy it. */
   private int[] table = new int[0];

   void clear(int most, double originX, double originZ) {
      this.size = 0;
      this.originX = originX;
      this.originZ = originZ;
      if (this.piece.length < most) {
         int room = most + most / 2;
         this.cameNear = new float[room];
         this.cameFar = new float[room];
         this.came = new float[7][room];
         this.placeOf = new int[room];
         this.piece = new int[room];
         this.minX = new float[room];
         this.minZ = new float[room];
         this.maxX = new float[room];
         this.maxZ = new float[room];
         this.bottom = new float[room];
         this.top = new float[room];
         this.floor = new float[room];
         this.near = new float[room];
         this.far = new float[room];
         this.ending = new int[room];
         this.inside = new float[room];
         this.table = new int[ROW * room];
      }
   }

   int size() {
      return this.size;
   }

   double originX() {
      return this.originX;
   }

   double originZ() {
      return this.originZ;
   }

   void add(double fromX, double fromZ, double toX, double toZ, double bottom, double top, double floor) {
      double minX = fromX - this.originX;
      double minZ = fromZ - this.originZ;
      double maxX = toX - this.originX;
      double maxZ = toZ - this.originZ;
      int at = this.size++;
      this.cameNear[at] = (float)Horizon.near(minX, minZ, maxX, maxZ);
      this.cameFar[at] = (float)Horizon.far(minX, minZ, maxX, maxZ);
      this.came[0][at] = (float)minX;
      this.came[1][at] = (float)minZ;
      this.came[2][at] = (float)maxX;
      this.came[3][at] = (float)maxZ;
      this.came[4][at] = (float)bottom;
      this.came[5][at] = (float)top;
      this.came[6][at] = (float)floor;
   }

   /** Another piece takes the place of the one with this number. */
   void change(int number, LandPiece piece) {
      int place = this.placeOf[number];
      this.bottom[place] = (float)piece.box.minY;
      this.top[place] = (float)piece.box.maxY;
      this.floor[place] = piece.shape.floor();
      this.write(piece, this.table, place);
   }

   void write(List<LandPiece> chosen) {
      for (int place = 0; place < this.size; place++) {
         this.write(chosen.get(this.piece[place]), this.table, place);
      }
   }

   int[] table() {
      return this.table;
   }

   /** One row, without the mark for a piece that is changing just now. */
   void write(LandPiece piece, int[] table, int place) {
      LandQuads shape = piece.shape;
      int at = ROW * place;
      table[at] = Float.floatToRawIntBits((float)(piece.box.minX - this.originX));
      table[at + 1] = Float.floatToRawIntBits((float)piece.box.minY);
      table[at + 2] = Float.floatToRawIntBits((float)(piece.box.minZ - this.originZ));
      table[at + 3] = piece.first * 128;
      table[at + 4] = Float.floatToRawIntBits((float)(piece.box.maxX - this.originX));
      table[at + 5] = Float.floatToRawIntBits((float)piece.box.maxY);
      table[at + 6] = Float.floatToRawIntBits((float)(piece.box.maxZ - this.originZ));
      table[at + 7] = LandView.level(piece.key) & 31 | (shape.seams() > 0 ? 32 : 0) | (shape.hasHangings() ? 64 : 0) | (shape.hasShapes() ? 256 : 0);
      table[at + 8] = LandView.tileX(piece.key);
      table[at + 9] = LandView.tileZ(piece.key);

      for (int i = 0; i < 8; i++) {
         table[at + 10 + i] = shape.start(i);
      }

      table[at + 18] = shape.count();
      table[at + 19] = 0;
   }

   void sort() {
      this.sort(this.cameNear, this.piece);
      int place = 0;

      while (place < this.size) {
         this.placeOf[this.piece[place]] = place++;
      }

      this.inOrder(this.cameNear, this.near);
      this.inOrder(this.cameFar, this.far);
      float[][] sorted = new float[][]{this.minX, this.minZ, this.maxX, this.maxZ, this.bottom, this.top, this.floor};

      for (int i = 0; i < sorted.length; i++) {
         this.inOrder(this.came[i], sorted[i]);
      }

      this.sort(this.far, this.ending);
   }

   private void inOrder(float[] from, float[] to) {
      for (int place = 0; place < this.size; place++) {
         to[place] = from[this.piece[place]];
      }
   }

   private void sort(float[] distances, int[] order) {
      Arrays.fill(this.counts, 0);

      for (int i = 0; i < this.size; i++) {
         this.counts[group(distances[i]) + 1]++;
      }

      for (int i = 0; i < 32768; i++) {
         this.counts[i + 1] = this.counts[i + 1] + this.counts[i];
      }

      int i = 0;

      while (i < this.size) {
         order[this.counts[group(distances[i])]++] = i++;
      }
   }

   private static int group(float distance) {
      return Float.floatToRawIntBits(distance) >>> 16;
   }

   float nearest(int place) {
      return Float.intBitsToFloat(group(this.near[place]) << 16);
   }

   void look(Sight sight, double x, double y, double z) {
      Arrays.fill(this.inside, 0, this.size, Float.MAX_VALUE);

      for (int side = 0; side < 4; side++) {
         double sideX = sight.x(side);
         double sideY = sight.y(side);
         double sideZ = sight.z(side);
         fold(
            this.inside,
            this.size,
            sideX > 0.0 ? this.maxX : this.minX,
            sideY > 0.0 ? this.top : this.bottom,
            sideZ > 0.0 ? this.maxZ : this.minZ,
            (float)sideX,
            (float)sideY,
            (float)sideZ,
            (float)(-(sideX * x + sideY * y + sideZ * z))
         );
      }
   }

   private static void fold(float[] inside, int size, float[] xs, float[] ys, float[] zs, float x, float y, float z, float rest) {
      for (int i = 0; i < size; i++) {
         inside[i] = Math.min(inside[i], x * xs[i] + y * ys[i] + z * zs[i] + rest);
      }
   }

   boolean isInView(int place) {
      return this.inside[place] >= -0.5F - 1.0E-6F * this.far[place];
   }
}
