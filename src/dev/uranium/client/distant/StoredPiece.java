package dev.uranium.client.distant;

import dev.uranium.distant.ExactLists;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandView;
import it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/** A finished piece as StoredLand keeps it. The numbers of paints are given out anew in every game, so each piece has a list of its own paints. */
final class StoredPiece {
   private static final int TEXTURED = 32768;
   private static final int INTS_OF_PAINT = 13;
   /** The versions of a piece, in the two bits above its level. */
   private static final int ALONE = 1, GUESSED = 2, EXACT = 3;

   private StoredPiece() {
   }

   /** Under which key a piece with these trees is stored, or 0 for one that isn't: only some of its lists are exact. isAlone: made without the trees of its neighbors. */
   static long key(long key, boolean isAlone, int mask) {
      int level = LandView.level(key);
      int version = isAlone ? ALONE : mask == 0 ? GUESSED : mask == ExactLists.all(level) ? EXACT : 0;
      return version == 0 ? 0L : key | (long)version << 61;
   }

   /** What depends on where the player stands or waits for something isn't stored. */
   static boolean isLasting(LandWorkers.Finished f) {
      return !f.quick() && !f.lacksBuilding() && !f.withoutTrees() && !f.planted() && !f.hung() && !f.quads().hasShapes();
   }

   /** isShaped: asked for with real shapes. One that has them in the simple form would be asked for again at once, and read again, without end. */
   static boolean fits(LandWorkers.Finished f, boolean isShaped) {
      return !isShaped || !f.quads().isPlain();
   }

   static byte @Nullable [] bytes(LandWorkers.Finished f, LandPaints paints) {
      LandQuads shape = f.quads();
      int count = shape.count();
      Int2IntLinkedOpenHashMap numbers = new Int2IntLinkedOpenHashMap();
      numbers.defaultReturnValue(-1);

      for (int i = 0; i < count; i++) {
         int color = LandQuads.color(shape.quad(i));
         if ((color & TEXTURED) != 0 && !take(color & 32767, numbers, paints)) {
            return null;
         }
      }

      int extra = shape.extra(), lamps = shape.lamps().length;
      ByteBuffer out = ByteBuffer.allocate(4 * (20 + INTS_OF_PAINT * numbers.size()) + 8 * (lamps + extra + count));
      out.putInt((f.byCard() ? 1 : 0) | (f.calm() ? 2 : 0) | (f.lit() ? 4 : 0) | (f.shaded() ? 8 : 0) | (f.isAlone() ? 16 : 0) | (f.isLonely() ? 32 : 0) | (f.isBare() ? 64 : 0) | (f.isGuessed() ? 128 : 0)
         | (shape.hasHangings() ? 256 : 0) | (shape.isLit() ? 512 : 0) | (shape.isPlain() ? 1024 : 0) | (!shape.hasPicture() ? 2048 : 0));
      out.putInt(f.blend()).putInt(f.exactMask()).putInt(shape.bottom()).putInt(shape.top()).putInt(shape.floor()).putInt(shape.sprouts).putInt(lamps).putInt(extra).putInt(numbers.size());

      for (int i = 0; i <= 8; i++) {
         out.putInt(shape.start(i));
      }

      for (int number : numbers.keySet()) {
         LandPaints.Paint paint = paints.paint(number);
         int look = paint.look();
         // The one below comes before it in the list. 0 is none.
         look = hasBelow(look) ? look & (1 << LandPaints.BELOW) - 1 | numbers.get(below(look)) + 1 << LandPaints.BELOW : look;
         out.putInt(look).putInt(paint.tint()).putLong(paint.box()).putInt(paints.average(TEXTURED | number)).putInt((paint.turns() ? 1 : 0) | (paint.over() == null ? 0 : 2));
         put(out, paint.base());
         put(out, paint.over());
      }

      for (long lamp : shape.lamps()) {
         out.putLong(lamp);
      }

      for (int i = 0; i < extra; i++) {
         out.putLong(shape.picture(i));
      }

      // All first bytes, then all second ones: that packs to four fifths.
      byte[] all = out.array();
      int at = out.position();

      for (int i = 0; i < count; i++) {
         long quad = shape.quad(i);
         int color = LandQuads.color(quad);
         quad = (color & TEXTURED) == 0 ? quad : LandQuads.withColor(quad, TEXTURED | numbers.get(color & 32767));

         for (int b = 0; b < 8; b++) {
            all[at + b * count + i] = (byte)(quad >>> 8 * b);
         }
      }

      return java.util.Arrays.copyOf(all, at + 8 * count);
   }

   private static boolean take(int number, Int2IntLinkedOpenHashMap numbers, LandPaints paints) {
      if (numbers.containsKey(number)) {
         return true;
      }

      LandPaints.Paint paint = paints.paint(number);
      if (paint == null || hasBelow(paint.look()) && !take(below(paint.look()), numbers, paints)) {
         return false;
      }

      numbers.put(number, numbers.size());
      // The place of the one below has to fit into its bits.
      return numbers.size() < LandPaints.MOST_BELOW;
   }

   /** Hanging things, plants and shapes have something else in these bits. */
   private static boolean hasBelow(int look) {
      return (look & (LandPaints.HANGING | LandPaints.CROSS)) == 0 && below(look) != 0;
   }

   private static int below(int look) {
      return look >>> LandPaints.BELOW;
   }

   private static void put(ByteBuffer out, LandPaints.@Nullable Layer layer) {
      if (layer != null) {
         out.putShort((short)layer.x()).putShort((short)layer.y()).putShort((short)layer.width()).putShort((short)layer.height()).putShort((short)(layer.way() | (layer.tinted() ? 256 : 0)));
      }
   }

   private static LandPaints.Layer layer(ByteBuffer in) {
      int x = in.getShort() & 65535, y = in.getShort() & 65535, width = in.getShort() & 65535, height = in.getShort() & 65535, rest = in.getShort();
      return new LandPaints.Layer(x, y, width, height, (rest & 256) != 0, rest & 255);
   }

   /** Null if anything doesn't fit, then it is made anew. */
   static LandWorkers.@Nullable Finished piece(long key, byte[] all, LandPaints paints, long version) {
      try {
         ByteBuffer in = ByteBuffer.wrap(all);
         int flags = in.getInt(), blend = in.getInt(), mask = in.getInt(), bottom = in.getInt(), top = in.getInt(), floor = in.getInt(), sprouts = in.getInt();
         long[] lamps = new long[in.getInt()], picture = new long[in.getInt()];
         int[] numbers = new int[in.getInt()], starts = new int[9];

         for (int i = 0; i < 9; i++) {
            starts[i] = in.getInt();
         }

         for (int i = 0; i < numbers.length; i++) {
            int look = in.getInt(), tint = in.getInt();
            long box = in.getLong();
            int average = in.getInt(), rest = in.getInt();
            LandPaints.Layer base = layer(in), over = (rest & 2) != 0 ? layer(in) : null;
            if (hasBelow(look)) {
               int below = numbers[below(look) - 1] & 32767;
               if (below >= LandPaints.MOST_BELOW) {
                  return null;
               }

               look = look & (1 << LandPaints.BELOW) - 1 | below << LandPaints.BELOW;
            }

            numbers[i] = paints.number(new LandPaints.Paint(base, over, (rest & 1) != 0, look, tint, box), average);
            if ((numbers[i] & TEXTURED) == 0) {
               return null;
            }
         }

         for (int i = 0; i < lamps.length; i++) {
            lamps[i] = in.getLong();
         }

         for (int i = 0; i < picture.length; i++) {
            picture[i] = in.getLong();
         }

         int at = in.position(), count = starts[8];
         if (all.length != at + 8 * count) {
            return null;
         }

         long[] quads = new long[count];

         for (int i = 0; i < count; i++) {
            long quad = 0L;

            for (int b = 0; b < 8; b++) {
               quad |= (all[at + b * count + i] & 255L) << 8 * b;
            }

            int color = LandQuads.color(quad);
            quads[i] = (color & TEXTURED) == 0 ? quad : LandQuads.withColor(quad, numbers[color & 32767]);
         }

         LandQuads shape = LandQuads.of(quads, starts, bottom, top, floor, (flags & 256) != 0, sprouts, (flags & 2048) != 0 ? null : picture, lamps, (flags & 512) != 0, (flags & 1024) != 0, false);
         return new LandWorkers.Finished(key, shape, version, false, (flags & 1) != 0, (flags & 2) != 0, blend, (flags & 4) != 0, (flags & 8) != 0, (flags & 16) != 0, (flags & 32) != 0, false, false, false, (flags & 64) != 0, mask, false, (flags & 128) != 0);
      } catch (BufferUnderflowException | IndexOutOfBoundsException | NegativeArraySizeException e) {
         return null;
      }
   }
}
