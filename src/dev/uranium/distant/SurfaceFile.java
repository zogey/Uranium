package dev.uranium.distant;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

final class SurfaceFile {
   private static final int VERSION = 1;

   private SurfaceFile() {
   }

   static CompoundTag write(Surface surface) {
      CompoundTag tag = new CompoundTag();
      tag.putInt("version", 1);
      tag.putByteArray("flags", surface.flags.clone());
      tag.putByteArray("ground", bytes(surface.ground));
      tag.putByteArray("water", bytes(surface.water));
      tag.putByteArray("crown", bytes(surface.crown));
      tag.putByteArray("under", bytes(surface.under));
      byte[] cover = new byte[surface.cover.length];

      for (int i = 0; i < cover.length; i++) {
         cover[i] = (byte)Surface.percent(surface.cover[i]);
      }

      tag.putByteArray("cover", cover);
      SurfaceFile.Names<BlockState> blocks = new SurfaceFile.Names<>(block -> (Tag)BlockState.CODEC.encodeStart(NbtOps.INSTANCE, block).getOrThrow());
      tag.putByteArray("top", blocks.numbers(surface.top));
      tag.putByteArray("deep", blocks.numbers(surface.deep));
      tag.putByteArray("wet", blocks.numbers(surface.wet));
      tag.putByteArray("leaves", blocks.numbers(surface.leaves));
      tag.putByteArray("trunk", blocks.numbers(surface.trunk));
      if (surface.trunkEnds() != null) {
         tag.putByteArray("trunk_end", bytes(surface.trunkEnds()));
      }

      Hollows hollows = surface.hollows;
      if (hollows != null) {
         tag.putByteArray("hollow_roof", bytes(hollows.roof));
         tag.putByteArray("hollow_ground", bytes(hollows.ground));
         tag.putByteArray("hollow_water", bytes(hollows.water));
         tag.putByteArray("hollow_top", blocks.numbers(hollows.top));
         tag.putByteArray("hollow_wet", blocks.numbers(hollows.wet));
      }

      Islands islands = surface.islands;
      if (islands != null) {
         tag.putByteArray("island_count", islands.count);

         for (int number = 0; number < Islands.MOST && islands.reaches(number); number++) {
            tag.putByteArray("island_top" + number, bytes(islands.tops(number)));
            tag.putByteArray("island_bottom" + number, bytes(islands.bottoms(number)));
            tag.putByteArray("island_block" + number, blocks.numbers(islands.blocks(number)));
         }
      }

      Footing footing = surface.footing;
      if (footing != null) {
         tag.putByteArray("footing_y", bytes(footing.y));
         tag.putByteArray("footing", blocks.numbers(footing.block));
      }

      if (!surface.lamps.isEmpty()) {
         tag.putLongArray("lamps", surface.lamps.toLongArray());
      }

      Middle middle = surface.middle;
      if (middle != null && Middle.on) {
         // After everything else, so that the numbers of all other blocks are the same as without it.
         long[] entries = middle(surface, middle, blocks);
         if (entries.length > 0 && entries.length <= Middle.MOST) {
            tag.putLongArray("middle", entries);
         }
      }

      if (surface.gaps != null && Gaps.on && surface.gaps.count() > 0) {
         tag.putLongArray("gaps", gaps(surface.gaps, blocks));
      }

      tag.put("blocks", blocks.names);
      SurfaceFile.Names<Holder<Biome>> biomes = new SurfaceFile.Names<>(biome -> StringTag.valueOf(biome.unwrapKey().orElseThrow().identifier().toString()));
      tag.putByteArray("biome", biomes.numbers(surface.biome));
      tag.put("biomes", biomes.names);
      return tag;
   }

   static @Nullable Surface read(CompoundTag tag, int size, HolderGetter<Biome> biomes) {
      int columns = size * size;
      if (tag.getIntOr("version", 0) != 1) {
         return null;
      }

      Surface surface = new Surface(size);
      byte[] cover = tag.getByteArray("cover").orElse(new byte[0]);
      byte[] flags = tag.getByteArray("flags").orElse(new byte[0]);
      if (cover.length == columns
         && flags.length == columns
         && shorts(tag, "ground", surface.ground)
         && shorts(tag, "water", surface.water)
         && shorts(tag, "crown", surface.crown)
         && shorts(tag, "under", surface.under)) {
         System.arraycopy(flags, 0, surface.flags, 0, columns);

         for (int i = 0; i < columns; i++) {
            surface.cover[i] = cover[i] / 100.0F;
         }

         List<BlockState> blocks = tag.getListOrEmpty("blocks")
            .stream()
            .map(name -> (BlockState)BlockState.CODEC.parse(NbtOps.INSTANCE, name).result().orElse(null))
            .toList();
         List<Holder<Biome>> places = new ArrayList<>();

         for (Tag name : tag.getListOrEmpty("biomes")) {
            Identifier id = name.asString().map(Identifier::tryParse).orElse(null);
            places.add(id == null ? null : biomes.get(ResourceKey.create(Registries.BIOME, id)).orElse(null));
         }

         boolean complete = things(tag, "top", blocks, surface.top)
            & things(tag, "deep", blocks, surface.deep)
            & things(tag, "wet", blocks, surface.wet)
            & things(tag, "leaves", blocks, surface.leaves)
            & things(tag, "trunk", blocks, surface.trunk)
            & things(tag, "biome", places, surface.biome);
         if (!complete) {
            return null;
         }

         for (int i = 0; i < columns; i++) {
            boolean ground = surface.ground[i] == -32768 || surface.top[i] != null && surface.deep[i] != null;
            boolean water = surface.water[i] == -32768 || surface.wet[i] != null;
            if (!ground || !water || surface.biome[i] == null) {
               surface.flags[i] = 0;
            }

            if (surface.leaves[i] == null) {
               surface.cover[i] = 0.0F;
            }
         }

         trunkEnds(tag, surface);
         surface.hollows = hollows(tag, columns, blocks);
         surface.islands = islands(tag, columns, blocks);
         Footing footing = new Footing(columns);
         // Older files have none. They go on as they are until their chunk is seen again.
         surface.footing = shorts(tag, "footing_y", footing.y) && things(tag, "footing", blocks, footing.block) ? footing : null;
         surface.lamps = new LongArrayList(tag.getLongArray("lamps").orElse(new long[0]));
         if (Middle.on) {
            surface.middle = middle(tag.getLongArray("middle").orElse(new long[0]), surface, blocks);
         }

         surface.gaps = gaps(tag.getLongArray("gaps").orElse(new long[0]), columns, blocks);
         surface.lookThroughBarriers();
         return surface;
      } else {
         return null;
      }
   }

   /** Files from before this field, and squares in which no trunk ends above the ground, have none. In those files branches were kept as they lie, and only branches lie on their side. */
   private static void trunkEnds(CompoundTag tag, Surface surface) {
      short[] ends = new short[surface.flags.length];
      boolean has = shorts(tag, "trunk_end", ends);

      for (int i = 0; i < ends.length; i++) {
         if (surface.trunk[i] != null) {
            int end = has ? ends[i] : LandTile.NONE;
            if (end == LandTile.NONE && surface.trunk[i] != LandPlants.upright(surface.trunk[i])) {
               end = surface.under[i] - 1;
            }

            if (end != LandTile.NONE && end < surface.under[i] && end > Math.max(surface.ground[i], surface.water[i]) + 1) {
               surface.endTrunk(i, end);
            }
         }
      }
   }

   private static long[] middle(Surface surface, Middle middle, SurfaceFile.Names<BlockState> blocks) {
      LongArrayList entries = new LongArrayList();

      for (int x = 0; x < surface.size; x++) {
         for (int z = 0; z < surface.size; z++) {
            int i = surface.index(x, z);

            for (int depth = 1; depth <= middle.depth(i); depth++) {
               BlockState block = middle.at(i, depth);
               if (block != null) {
                  entries.add(Middle.entry(x, z, depth, blocks.number(block)));
               }
            }
         }
      }

      return entries.toLongArray();
   }

   /**
    * A damaged entry is left out on its own: one that doesn't fit, whose block is unknown or which lies outside what is between the footing and the top of its
    * column. Squares with more than Middle.MOST keep none. Either way the square itself stays.
    */
   private static @Nullable Middle middle(long[] entries, Surface surface, List<BlockState> blocks) {
      Footing footing = surface.footing;
      if (entries.length == 0 || entries.length > Middle.MOST || footing == null) {
         return null;
      }

      BlockState[][] columns = new BlockState[surface.flags.length][];

      for (long entry : entries) {
         int x = Middle.x(entry);
         int z = Middle.z(entry);
         int depth = Middle.depth(entry);
         int number = Middle.number(entry);
         if (!Middle.isEntry(entry) || x >= surface.size || z >= surface.size || number == 0 || number > blocks.size()) {
            continue;
         }

         int i = surface.index(x, z);
         BlockState block = blocks.get(number - 1);
         int between = surface.ground[i] - footing.y[i] - 1;
         if (block == null || block == surface.top[i] || !surface.isKnown(i) || !footing.has(i) || surface.ground[i] == -32768 || depth < 1 || depth > between) {
            continue;
         }

         if (columns[i] == null) {
            columns[i] = new BlockState[between];
         }

         if (columns[i][depth - 1] == null) {
            columns[i][depth - 1] = block;
         }
      }

      Middle middle = new Middle(surface.flags.length);

      for (int i = 0; i < columns.length; i++) {
         middle.set(i, columns[i]);
      }

      return middle.count() > 0 ? middle : null;
   }

   /** Two numbers for each: column, roof, ground and water, then the two blocks. An older version doesn't know them and shows the stretch in Hollows. */
   private static long[] gaps(Gaps gaps, SurfaceFile.Names<BlockState> blocks) {
      LongArrayList entries = new LongArrayList();

      for (int i = 0; i < gaps.size(); i++) {
         Gaps.Gap[] column = gaps.column(i);

         for (int k = 0; column != null && k < column.length; k++) {
            Gaps.Gap gap = column[k];
            entries.add((long)i << 48 | (gap.roof() & 65535L) << 32 | (gap.ground() & 65535L) << 16 | gap.water() & 65535L);
            entries.add((long)(gap.top() == null ? 0 : blocks.number(gap.top())) << 32 | (gap.wet() == null ? 0 : blocks.number(gap.wet())));
         }
      }

      return entries.toLongArray();
   }

   /** One that doesn't fit is left out on its own. */
   private static @Nullable Gaps gaps(long[] entries, int columns, List<BlockState> blocks) {
      if (!Gaps.on || entries.length == 0 || (entries.length & 1) != 0 || entries.length > 2 * Gaps.MOST) {
         return null;
      }

      Gaps gaps = new Gaps(columns);
      List<Gaps.Gap> column = new ArrayList<>();

      for (int at = 0; at < entries.length; at += 2) {
         int i = (int)(entries[at] >>> 48);
         short roof = (short)(entries[at] >> 32);
         short ground = (short)(entries[at] >> 16);
         short water = (short)entries[at];
         BlockState top = block(blocks, (int)(entries[at + 1] >>> 32));
         BlockState wet = block(blocks, (int)entries[at + 1]);
         boolean fits = roof > Math.max(ground, water) + 1 && (ground == -32768 || top != null) && (water == -32768 || wet != null);
         if (i < columns && fits && (column.isEmpty() || roof <= column.getLast().ground())) {
            column.add(new Gaps.Gap(roof, ground, water, top, wet));
         }

         if (i < columns && (at + 2 == entries.length || (int)(entries[at + 2] >>> 48) != i)) {
            gaps.set(i, Gaps.array(column));
            column.clear();
         }
      }

      return gaps.count() > 0 ? gaps : null;
   }

   private static @Nullable BlockState block(List<BlockState> blocks, int number) {
      return number > 0 && number <= blocks.size() ? blocks.get(number - 1) : null;
   }

   private static @Nullable Hollows hollows(CompoundTag tag, int columns, List<BlockState> blocks) {
      Hollows hollows = new Hollows(columns);
      boolean complete = shorts(tag, "hollow_roof", hollows.roof)
         && shorts(tag, "hollow_ground", hollows.ground)
         && shorts(tag, "hollow_water", hollows.water)
         && things(tag, "hollow_top", blocks, hollows.top)
         && things(tag, "hollow_wet", blocks, hollows.wet);
      if (!complete) {
         return null;
      }

      for (int i = 0; i < columns; i++) {
         if (hollows.ground[i] != -32768 && hollows.top[i] == null || hollows.water[i] != -32768 && hollows.wet[i] == null) {
            hollows.clear(i);
         }
      }

      return hollows;
   }

   private static @Nullable Islands islands(CompoundTag tag, int columns, List<BlockState> blocks) {
      byte[] count = tag.getByteArray("island_count").orElse(new byte[0]);
      if (count.length != columns) {
         return null;
      }

      Islands islands = new Islands(columns);
      short[] top = new short[columns];
      short[] bottom = new short[columns];
      BlockState[] block = new BlockState[columns];

      for (int number = 0; number < Islands.MOST; number++) {
         if (!shorts(tag, "island_top" + number, top) || !shorts(tag, "island_bottom" + number, bottom) || !things(tag, "island_block" + number, blocks, block)) {
            break;
         }

         for (int i = 0; i < columns; i++) {
            if (number < count[i]) {
               islands.add(i, top[i], bottom[i], block[i]);
            }
         }
      }

      return islands;
   }

   private static byte[] bytes(short[] values) {
      byte[] bytes = new byte[values.length * 2];

      for (int i = 0; i < values.length; i++) {
         bytes[i] = (byte)values[i];
         bytes[values.length + i] = (byte)(values[i] >> 8);
      }

      return bytes;
   }

   private static boolean shorts(CompoundTag tag, String name, short[] to) {
      byte[] bytes = tag.getByteArray(name).orElse(new byte[0]);
      if (bytes.length != to.length * 2) {
         return false;
      }

      for (int i = 0; i < to.length; i++) {
         to[i] = (short)(bytes[i] & 0xFF | bytes[to.length + i] << 8);
      }

      return true;
   }

   private static <T> boolean things(CompoundTag tag, String name, List<T> all, @Nullable T[] to) {
      short[] numbers = new short[to.length];
      if (!shorts(tag, name, numbers)) {
         return false;
      }

      for (int i = 0; i < to.length; i++) {
         int number = numbers[i] & '\uffff';
         to[i] = number != 0 && number <= all.size() ? all.get(number - 1) : null;
      }

      return true;
   }

   private static final class Names<T> {
      private final ListTag names = new ListTag();
      private final Reference2IntOpenHashMap<T> numbers = new Reference2IntOpenHashMap();
      private final Function<T, Tag> write;

      Names(Function<T, Tag> write) {
         this.write = write;
      }

      int number(T thing) {
         int number = this.numbers.getInt(thing);
         if (number == 0) {
            this.names.add(this.write.apply(thing));
            number = this.names.size();
            this.numbers.put(thing, number);
         }

         return number;
      }

      byte[] numbers(@Nullable T[] things) {
         short[] result = new short[things.length];

         for (int i = 0; i < things.length; i++) {
            T thing = things[i];
            if (thing != null) {
               int number = this.numbers.getInt(thing);
               if (number == 0) {
                  this.names.add(this.write.apply(thing));
                  number = this.names.size();
                  this.numbers.put(thing, number);
               }

               result[i] = (short)number;
            }
         }

         return SurfaceFile.bytes(result);
      }
   }
}
