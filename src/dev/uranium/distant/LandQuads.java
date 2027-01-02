package dev.uranium.distant;

import java.util.Arrays;
import org.jspecify.annotations.Nullable;

public final class LandQuads {
   public static final int NORTH = 0;
   public static final int WEST = 1;
   public static final int UP = 2;
   public static final int EAST = 3;
   public static final int SOUTH = 4;
   public static final int DIRECTIONS = 5;
   public static final int DOWN = 5;
   public static final int SEAM = 6;
   public static final int WATER = 7;
   private static final int GROUPS = 8;
   private static final int WATER_TOP = 5;
   private static final int CEILING = 6;
   public static final int LOWEST = -2048;
   public static final int TALLEST = 1023;
   /** Goes with a color without a texture that is mostly leaves. For flat ones it lies among the corners, which only single blocks have. */
   static final int LEAFY = 65536;
   static final int LEAFY_CORNERS = 1;
   final long @Nullable [] quads;
   final int[] starts;
   final int bottom;
   final int top;
   private final int floor;
   private final boolean hasHangings;
   /** For reports: how many rectangles belong to small plants, see Sprouts. */
   public final int sprouts;
   static final long[] DARK = new long[0];
   private long[] lamps = DARK;
   private boolean isLit;
   private boolean isPlain;
   private boolean hasShapes;
   /** How dark the shape of the land makes it, see Shading. It lies behind the rectangles on the graphics card. Null without Distant Shading. */
   final long @Nullable [] picture;
   private final int extra;

   private LandQuads(long @Nullable [] quads, int[] starts, int bottom, int top, int floor, boolean hasHangings, int sprouts, long @Nullable [] picture, int extra) {
      this.picture = picture;
      this.extra = extra;
      this.quads = quads;
      this.starts = starts;
      this.bottom = bottom;
      this.top = top;
      this.floor = floor;
      this.hasHangings = hasHangings;
      this.sprouts = sprouts;
   }

   /** Everything but the picture numbers in the rectangles, which the caller has already translated. For StoredPiece. */
   public static LandQuads of(long[] quads, int[] starts, int bottom, int top, int floor, boolean hasHangings, int sprouts, long @Nullable [] picture, long[] lamps, boolean isLit, boolean isPlain, boolean hasShapes) {
      return new LandQuads(quads, starts, bottom, top, floor, hasHangings, sprouts, picture, picture == null ? 0 : picture.length).shining(lamps, isLit).shaped(isPlain, hasShapes);
   }

   /** The color of a rectangle, or the number of its paint with LandColors.TEXTURED. */
   public static int color(long quad) {
      return (int)(quad >>> 47) & 65535;
   }

   public static long withColor(long quad, int color) {
      return quad & ~(65535L << 47) | (long)color << 47;
   }

   public static LandQuads none() {
      return new LandQuads.Builder().build();
   }

   private LandQuads shaped(boolean isPlain, boolean hasShapes) {
      this.isPlain = isPlain;
      this.hasShapes = hasShapes;
      return this;
   }

   /** Whether it has blocks with a shape of their own that are shown in the simple one, see Shapes. */
   public boolean isPlain() {
      return this.isPlain;
   }

   /** Whether it shows some of them as they are. */
   public boolean hasShapes() {
      return this.hasShapes;
   }

   private LandQuads shining(long[] lamps, boolean isLit) {
      this.lamps = lamps;
      this.isLit = isLit;
      return this;
   }

   /** The lights of the buildings on it, see Lamps. */
   public long[] lamps() {
      return this.lamps;
   }

   /** Whether any light in or around it can change how bright its faces are. */
   public boolean isLit() {
      return this.isLit;
   }

   public int count() {
      return this.starts[8];
   }

   public LandQuads withoutQuads() {
      return new LandQuads(null, this.starts, this.bottom, this.top, this.floor, this.hasHangings, this.sprouts, null, this.extra).shining(this.lamps, this.isLit).shaped(this.isPlain, this.hasShapes);
   }

   /** How many numbers its picture has. They need room like as many rectangles. */
   public int extra() {
      return this.extra;
   }

   public boolean hasPicture() {
      return this.picture != null;
   }

   public long picture(int index) {
      return this.picture[index];
   }

   public long quad(int index) {
      return this.quads[index];
   }

   public int start(int direction) {
      return this.starts[direction];
   }

   public int seams() {
      return this.starts[7] - this.starts[6];
   }

   public int bottom() {
      return this.bottom;
   }

   public int top() {
      return this.top;
   }

   /** Whether it has something with holes that the shader has to leave open, see Hangings. */
   public boolean hasHangings() {
      return this.hasHangings;
   }

   public int floor() {
      return this.floor;
   }

   // The light is a number of LandLight. The highest of its 5 bits is the highest of the rectangle, the others lie where there was room:
   // for walls above the look and in the highest bit of the height, for flat ones above the corners.
   static long flat(int x, int z, int sizeX, int sizeZ, int y, int color, int dark, boolean water, boolean glows) {
      int light = glows ? LandLight.GLOWS : dark >> 8;
      // Lava has no bed that anybody could see. Water always has a depth there, so the shader can tell them apart where water has as much light.
      return pack(x, z, sizeX, sizeZ, y, water ? 5 : 2, (water && glows ? 0 : dark & 0xFF) | (light & 15) << 8, color, light);
   }

   static long ceiling(int x, int z, int sizeX, int sizeZ, int y, int color, int dark, boolean glows) {
      int light = glows ? LandLight.GLOWS : dark >> 8;
      return pack(x, z, sizeX, sizeZ, y, 6, dark & 0xFF | (light & 15) << 8, color, light);
   }

   static long wall(int direction, int x, int z, int length, int top, int bottom, int color, boolean water, boolean stands, int shade, boolean glows) {
      int light = glows ? LandLight.GLOWS : shade;
      // 4: the upper end of lava, or without water mixed leaves, see distant_land.vsh.
      return pack(x, z, length, (water && glows || (color & LEAFY) != 0 ? 4 : stands ? 3 : 1) + 4 * (light & 7), top, direction, top - bottom | (light & 8) << 7 | (water ? 2048 : 0), color & ~LEAFY, light);
   }

   static long trunk(int direction, int x, int z, int top, int bottom, int color, boolean glows) {
      int light = glows ? LandLight.GLOWS : LandLight.OPEN;
      return pack(x, z, 1, 2 + 4 * (light & 7), top, direction, top - bottom | (light & 8) << 7, color, light);
   }

   /** One face of something without a body. isFront: it looks away from what it hangs on. Its paint says that it is one, and whether it stands across. */
   static long hanging(int direction, int x, int z, int top, int bottom, int color, boolean isFront, int shade) {
      return pack(x, z, 1, (isFront ? 2 : 1) + 4 * (shade & 7), top, direction, top - bottom | (shade & 8) << 7, color, shade);
   }

   /**
    * One face of a block with a shape of its own (Shapes), packed as a hanging: its paint says where on the block it lies. stands: a whole block lies in front
    * of its foot, so it gets darker towards the ground as a wall that stands on something (distant_land.vsh), and as the game's corners do.
    */
   static long shape(int direction, int x, int z, int top, int bottom, int color, boolean stands, int shade) {
      return pack(x, z, 1, (stands ? 3 : 1) + 4 * (shade & 7), top, direction, top - bottom | (shade & 8) << 7, color, shade);
   }

   static int x(long quad) {
      return (int)quad & 31;
   }

   static int z(long quad) {
      return (int)quad >> 5 & 31;
   }

   static int width(long quad) {
      return ((int)quad >> 10 & 31) + 1;
   }

   /** Only for flat ones. */
   static int length(long quad) {
      return ((int)quad >> 15 & 31) + 1;
   }

   static int y(long quad) {
      return ((int)quad >>> 20) + LOWEST;
   }

   /** Only for walls, like isTrunk. */
   static int tall(long quad) {
      return (int)(quad >>> 35) & TALLEST;
   }

   static boolean isTrunk(long quad) {
      return ((int)quad >> 15 & 3) == 1;
   }

   /** For reports: the number of LandLight in a rectangle, found as distant_land.vsh does. */
   public static int light(long quad) {
      int second = (int)(quad >>> 32);
      int kind = second & 7;
      boolean flat = kind == UP || kind == WATER_TOP || kind == CEILING;
      return (second < 0 ? 16 : 0) | (flat ? second >>> 11 & 15 : (int)quad >>> 17 & 7 | second >>> 10 & 8);
   }

   private static long pack(int x, int z, int width, int length, int y, int kind, int tall, int color, int light) {
      long first = x | z << 5 | width - 1 << 10 | length - 1 << 15 | y - -2048 << 20;
      long second = kind | tall << 3 | color << 15 | (light > 15 ? Integer.MIN_VALUE : 0);
      return first & 4294967295L | second << 32;
   }

   static final class Builder {
      private final long[][] quads = new long[8][256];
      private final int[] counts = new int[8];
      private int bottom = Integer.MAX_VALUE;
      private int top = Integer.MIN_VALUE;
      int floor = -2048;
      boolean hasHangings;
      boolean isPlain;
      boolean hasShapes;
      int sprouts;
      long[] lamps = DARK;
      boolean isLit;
      long @Nullable [] picture;

      void add(int direction, long quad, int bottom, int top) {
         int count = this.counts[direction]++;
         if (count == this.quads[direction].length) {
            this.quads[direction] = Arrays.copyOf(this.quads[direction], count * 2);
         }

         this.quads[direction][count] = quad;
         this.bottom = Math.min(this.bottom, bottom);
         this.top = Math.max(this.top, top);
      }

      int count(int direction) {
         return this.counts[direction];
      }

      long quad(int direction, int index) {
         return this.quads[direction][index];
      }

      void shine(LandTile tile) {
         this.lamps = tile.lamps == null ? DARK : tile.lamps.own(tile);
         this.isLit = tile.lamps != null;
      }

      LandQuads build() {
         int[] starts = new int[9];

         for (int i = 0; i < 8; i++) {
            starts[i + 1] = starts[i] + this.counts[i];
         }

         long[] all = new long[starts[8]];

         for (int i = 0; i < 8; i++) {
            System.arraycopy(this.quads[i], 0, all, starts[i], this.counts[i]);
         }

         return new LandQuads(all, starts, this.bottom, this.top, this.floor, this.hasHangings, this.sprouts, this.picture, this.picture == null ? 0 : this.picture.length).shining(this.lamps, this.isLit).shaped(this.isPlain, this.hasShapes);
      }
   }
}
