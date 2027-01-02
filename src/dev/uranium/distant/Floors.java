package dev.uranium.distant;

import dev.uranium.generation.trees.FixedTrees;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * The ground that lists of trees grow on, packed small. It always comes in the same way, so it can be thrown away and come back the same. isExact: the one that fixed trees need, see
 * LandPlants.floorTile. The same place can have both.
 */
final class Floors {
   private static final long USUAL_BYTES = 16L << 20;
   private static final @Nullable Long ASKED_BYTES = Long.getLong("uranium.distant.ground_mb") == null ? null : Math.clamp(Long.getLong("uranium.distant.ground_mb"), 0L, 1024L) << 20;
   /** Longer than any answer of the graphics card that is already here takes. After that the thread works it out by itself. */
   private static final long PATIENCE_MILLIS = 50L;
   private final Map<Floors.Place, Floors.Floor> known = new LinkedHashMap<>(16, 0.75F, true);
   private long bytes;

   /**
    * Exact ground is three times as large, takes twenty times as long, and the lists around it can come much later. So with fixed trees there is more room: 128 MB where Java may use 4 GB,
    * 256 MB from 8 GB on. It only fills up where the land asks for it.
    */
   private static long mostBytes() {
      if (ASKED_BYTES != null) {
         return ASKED_BYTES;
      }

      return FixedTrees.isActive() ? Math.clamp(Runtime.getRuntime().maxMemory() / 32L, USUAL_BYTES, 16L * USUAL_BYTES) : USUAL_BYTES;
   }

   /** True for the first who asks: that one has to see to it that the ground comes. */
   synchronized boolean want(int tileX, int tileZ, boolean isExact) {
      return this.known.putIfAbsent(new Floors.Place(tileX, tileZ, isExact), Floors.Floor.COMING) == null;
   }

   /** Keeps this ground, unless there is one already. */
   synchronized Floors.Floor keep(LandTile tile) {
      Floors.Place place = Floors.Place.of(tile);
      Floors.Floor floor = this.known.get(place);
      if (floor == null || floor == Floors.Floor.COMING) {
         floor = Floors.Floor.of(tile);
         this.known.put(place, floor);
         this.bytes += floor.bytes();

         long most = mostBytes();

         for (var all = this.known.values().iterator(); this.bytes > most && all.hasNext(); ) {
            Floors.Floor oldest = all.next();
            if (oldest != Floors.Floor.COMING) {
               this.bytes -= oldest.bytes();
               all.remove();
            }
         }

         this.notifyAll();
      }

      return floor;
   }

   synchronized Floors.@Nullable Floor get(int tileX, int tileZ, boolean isExact) {
      Floors.Place place = new Floors.Place(tileX, tileZ, isExact);
      Floors.Floor floor = this.known.get(place);
      long end = System.nanoTime() + PATIENCE_MILLIS * 1000000L;

      for (long left = PATIENCE_MILLIS; floor == Floors.Floor.COMING && left > 0; left = (end - System.nanoTime()) / 1000000L) {
         try {
            this.wait(left);
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            break;
         }

         floor = this.known.get(place);
      }

      return floor == Floors.Floor.COMING ? null : floor;
   }

   /** True while the ground of one of these squares is on its way. */
   synchronized boolean isComing(int firstX, int firstZ, int wide, boolean isExact) {
      for (int i = 0; i < wide * wide; i++) {
         if (this.known.get(new Floors.Place(firstX + i / wide, firstZ + i % wide, isExact)) == Floors.Floor.COMING) {
            return true;
         }
      }

      return false;
   }

   /** It doesn't come after all. */
   synchronized void giveUp(LandTile tile) {
      this.known.remove(Floors.Place.of(tile), Floors.Floor.COMING);
      this.notifyAll();
   }

   synchronized long bytes() {
      return this.bytes;
   }

   record Place(int x, int z, boolean isExact) {
      static Floors.Place of(LandTile tile) {
         return new Floors.Place(tile.x >> 5, tile.z >> 5, tile.isForTrees);
      }
   }

   /** Heights are numbers above the lowest one, in a byte each where that is enough. What is the same everywhere has no list of places. */
   record Floor(
      int lowest,
      byte @Nullable [] low,
      short @Nullable [] ground,
      short @Nullable [] water,
      byte @Nullable [] top,
      BlockState[] tops,
      byte @Nullable [] biome,
      Holder<Biome>[] biomes,
      int @Nullable [] below,
      short @Nullable [] layerRows,
      byte @Nullable [] layers,
      BlockState @Nullable [] layerKinds
   ) {
      private static final Floors.Floor COMING = new Floors.Floor(0, null, null, null, null, new BlockState[0], null, new Holder[0], null, null, null, null);

      static Floors.Floor of(LandTile tile) {
         int columns = tile.ground.length;
         byte[] top = new byte[columns];
         byte[] biome = new byte[columns];
         BlockState[] tops = pack(tile.top, top, new BlockState[8]);
         Holder<Biome>[] biomes = pack(tile.biome, biome, new Holder[8]);
         boolean isDeep = false;

         for (int i = 0; i < columns; i++) {
            isDeep |= tile.below[i] != 0;
         }

         int lowest = Integer.MAX_VALUE;
         int highest = Integer.MIN_VALUE;

         for (short y : tile.ground) {
            lowest = Math.min(lowest, y);
            highest = Math.max(highest, y);
         }

         byte[] low = null;
         if (highest - lowest < 256) {
            low = new byte[columns];

            for (int i = 0; i < columns; i++) {
               low[i] = (byte)(tile.ground[i] - lowest);
            }
         }

         short[] rows = tile.layers == null ? null : new short[columns];
         short[] water = tile.water.clone();
         return new Floors.Floor(
            lowest,
            low,
            low == null ? tile.ground.clone() : null,
            isSame(water) ? new short[]{water[0]} : water,
            tops.length == 1 ? null : top,
            tops,
            biomes.length == 1 ? null : biome,
            biomes,
            isDeep ? tile.below.clone() : null,
            rows,
            rows == null ? null : rows(tile, rows),
            tile.layerKinds
         );
      }

      /** Most columns have the same blocks below them. Each different row of them is kept once, and to tells which one a column has. */
      private static byte[] rows(LandTile tile, short[] to) {
         int length = LandTile.LAYERS;
         byte[] all = tile.layers;
         byte[] rows = new byte[16 * length];
         short[] table = new short[4096];
         int count = 0;

         for (int column = 0; column < to.length; column++) {
            int from = tile.layerRow(column) * length;
            int hash = 1;

            for (int i = from; i < from + length; i++) {
               hash = 31 * hash + all[i];
            }

            int at = (hash ^ hash >>> 12) & table.length - 1;

            // One more than the row, because 0 is an empty place.
            while (table[at] != 0 && !Arrays.equals(rows, (table[at] - 1) * length, table[at] * length, all, from, from + length)) {
               at = at + 1 & table.length - 1;
            }

            if (table[at] == 0) {
               rows = (count + 1) * length > rows.length ? Arrays.copyOf(rows, 2 * rows.length) : rows;
               System.arraycopy(all, from, rows, count * length, length);
               table[at] = (short)++count;
            }

            to[column] = (short)(table[at] - 1);
         }

         return Arrays.copyOf(rows, count * length);
      }

      private static boolean isSame(short[] all) {
         for (short one : all) {
            if (one != all[0]) {
               return false;
            }
         }

         return true;
      }

      private static <T> T[] pack(@Nullable T[] all, byte[] places, T[] kinds) {
         int count = 0;

         for (int i = 0; i < all.length; i++) {
            int kind = i > 0 && all[i] == all[i - 1] ? places[i - 1] & 0xFF : 0;

            while (kind < count && kinds[kind] != all[i]) {
               kind++;
            }

            if (kind == count && count < 256) {
               kinds = count == kinds.length ? Arrays.copyOf(kinds, 2 * count) : kinds;
               kinds[count++] = all[i];
            }

            places[i] = (byte)Math.min(kind, 255);
         }

         return Arrays.copyOf(kinds, count);
      }

      short ground(int i) {
         return this.low == null ? this.ground[i] : (short)(this.lowest + (this.low[i] & 0xFF));
      }

      short water(int i) {
         return this.water[this.water.length == 1 ? 0 : i];
      }

      @Nullable BlockState top(int i) {
         return this.tops[this.top == null ? 0 : this.top[i] & 0xFF];
      }

      @Nullable Holder<Biome> biome(int i) {
         return this.biomes[this.biome == null ? 0 : this.biome[i] & 0xFF];
      }

      int below(int i) {
         return this.below == null ? 0 : this.below[i];
      }

      /** As in LandTile.layer, the first block below the top is at depth one. */
      @Nullable BlockState layer(int column, int deep) {
         if (this.layers == null || deep > LandTile.LAYERS) {
            return null;
         }

         int row = this.layerRows == null ? column : this.layerRows[column];
         return this.layerKinds[this.layers[row * LandTile.LAYERS + deep - 1] & 0xFF];
      }

      LandTile tile(int level, int tileX, int tileZ) {
         LandTile tile = LandTile.floor(level, tileX, tileZ);

         for (int i = 0; i < tile.ground.length; i++) {
            tile.ground[i] = this.ground(i);
            tile.water[i] = this.water(i);
            tile.top[i] = this.top(i);
            tile.biome[i] = this.biome(i);
         }

         if (this.below != null) {
            System.arraycopy(this.below, 0, tile.below, 0, this.below.length);
         }

         // Shared with the cached floor, not copied: read-only once kept, nobody writes them.
         tile.layerRows = this.layerRows;
         tile.layers = this.layers;
         tile.layerKinds = this.layerKinds;
         return tile;
      }

      private int bytes() {
         return 300
            + (this.low == null ? 2 * this.ground.length : this.low.length)
            + 2 * this.water.length
            + (this.top == null ? 0 : this.top.length)
            + (this.biome == null ? 0 : this.biome.length)
            + 4 * (this.tops.length + this.biomes.length)
            + (this.below == null ? 0 : 4 * this.below.length)
            + (this.layers == null ? 0 : 2 * this.layerRows.length + this.layers.length + 4 * this.layerKinds.length);
      }
   }
}
