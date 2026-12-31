package dev.uranium.distant;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * What grew in each chunk on the way to the lists of fixed trees, as the row of blocks that the game's plants laid. A list needs 13 chunks in their order and only 4 of them are its own, so lists side
 * by side grew the same chunks again and again. A chunk looks one chunk around itself at most, and those that come before it are always there, so it is the same in each list. Laying the row again gives
 * the same list to the block. The oldest ones go first, and what is gone grows again.
 */
final class GrownChunks {
   private static final long MOST_BYTES = Math.clamp(Long.getLong("uranium.distant.chunks_mb", Math.clamp(Runtime.getRuntime().maxMemory() >> 26, 8L, 64L)), 0L, 256L) << 20;
   private final Map<Long, GrownChunks.Row> known = new LinkedHashMap<>(16, 0.75F, true);
   private long bytes;
   private long taken;
   private long grown;

   synchronized GrownChunks.@Nullable Row get(int chunkX, int chunkZ) {
      GrownChunks.Row row = this.known.get(key(chunkX, chunkZ));
      if (row == null) {
         this.grown++;
      } else {
         this.taken++;
      }

      return row;
   }

   synchronized void keep(int chunkX, int chunkZ, GrownChunks.Row row) {
      GrownChunks.Row before = this.known.put(key(chunkX, chunkZ), row);
      this.bytes += row.bytes() - (before == null ? 0 : before.bytes());

      for (Iterator<GrownChunks.Row> all = this.known.values().iterator(); this.bytes > MOST_BYTES && all.hasNext(); ) {
         this.bytes -= all.next().bytes();
         all.remove();
      }
   }

   synchronized long bytes() {
      return this.bytes;
   }

   synchronized String report() {
      return "%d chunks grown for them and %d taken again, %.1f MB".formatted(this.grown, this.taken, this.bytes / 1048576.0);
   }

   private static long key(int chunkX, int chunkZ) {
      return (long)chunkX << 32 | chunkZ & 0xFFFFFFFFL;
   }

   /**
    * steps: what happened, one after the other. The upper 4 bits say what, for a block 8 bits each of x and z from the corner of the chunk and 12 bits of height follow. kinds: which block, one for each
    * step that is a block.
    */
   record Row(int[] steps, short[] kinds, BlockState[] blocks) {
      static final int BLOCK = 0;
      static final int PLANT = 1;
      static final int TREE = 2;
      static final int HIDE = 3;
      static final int SHOW = 4;
      /** Added to x and z, so that no number is below 0. */
      static final int BESIDE = 128;

      int bytes() {
         return 150 + 4 * this.steps.length + 2 * this.kinds.length + 4 * this.blocks.length;
      }
   }
}
