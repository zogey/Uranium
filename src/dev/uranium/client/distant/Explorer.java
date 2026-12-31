package dev.uranium.client.distant;

import dev.uranium.distant.KnownLand;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

final class Explorer {
   private static final int LOOKS_PER_FRAME = 64;
   private static final int READS_PER_FRAME = 2;
   private static final int MILLIS_BETWEEN_READS = 5000;
   private static final int MILLIS_TO_CLOSE = 50;
   private final ClientLevel level;
   private final KnownLand known;
   /** When each was read last. Weak, because the game forgets some chunks without a word, see gone. */
   private final Map<LevelChunk, Long> read = new WeakHashMap<>();
   private int centerX;
   private int centerZ;
   private int radius;
   private int next;

   Explorer(ClientLevel level, KnownLand known) {
      this.level = level;
      this.known = known;
   }

   void update(int centerX, int centerZ, int radius) {
      if (centerX != this.centerX || centerZ != this.centerZ || radius + 1 != this.radius) {
         this.gone(centerX, centerZ, radius + 1);
      }

      this.centerX = centerX;
      this.centerZ = centerZ;
      this.radius = radius + 1;
      int wide = 2 * this.radius + 1;
      int reads = 2;
      long now = Util.getMillis();

      // Where the player can build first: what is never read before a teleport is lost, see gone.
      for (int i = 0; i < 9 && reads > 0; i++) {
         LevelChunk chunk = this.chunk(centerX - 1 + i / 3, centerZ - 1 + i % 3);
         if (chunk != null && !this.read.containsKey(chunk)) {
            this.read(chunk, now);
            reads--;
         }
      }

      for (int i = 0; i < 64 && reads > 0; i++) {
         this.next = (this.next + 1) % (wide * wide);
         LevelChunk chunk = this.chunk(centerX - this.radius + this.next / wide, centerZ - this.radius + this.next % wide);
         if (chunk != null && this.isNews(chunk) && now - this.read.getOrDefault(chunk, now - 5000L) >= 5000L) {
            this.read(chunk, now);
            reads--;
         }
      }
   }

   /** After a teleport the game doesn't unload the chunks it left until others take their place, and with another render distance never. So what changed there is read as soon as they are out of reach. */
   private void gone(int centerX, int centerZ, int radius) {
      long now = Util.getMillis();

      for (Map.Entry<LevelChunk, Long> entry : this.read.entrySet()) {
         LevelChunk chunk = entry.getKey();
         if (chunk != null && chunk.isUnsaved() && Math.max(Math.abs(chunk.getPos().x() - centerX), Math.abs(chunk.getPos().z() - centerZ)) > radius) {
            chunk.tryMarkSaved();
            entry.setValue(now);
            this.known.remember(chunk, this.level.getSeaLevel());
         }
      }
   }

   private @Nullable LevelChunk chunk(int x, int z) {
      return this.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
   }

   private boolean isNews(LevelChunk chunk) {
      return chunk.isUnsaved() || !this.read.containsKey(chunk);
   }

   private void read(LevelChunk chunk, long now) {
      chunk.tryMarkSaved();
      this.read.put(chunk, now);
      this.known.remember(chunk, this.level.getSeaLevel());
   }

   void leave(LevelChunk chunk) {
      if (this.isNews(chunk)) {
         this.known.remember(chunk, this.level.getSeaLevel());
      }

      this.read.remove(chunk);
   }

   void close() {
      long end = Util.getMillis() + 50L;
      // What changed comes first, because the time may not be enough for all that nobody has read yet.
      this.leaveAll(true, end);
      this.leaveAll(false, end);
      this.known.close();
   }

   private void leaveAll(boolean changed, long end) {
      for (int x = this.centerX - this.radius; x <= this.centerX + this.radius && Util.getMillis() < end; x++) {
         for (int z = this.centerZ - this.radius; z <= this.centerZ + this.radius && Util.getMillis() < end; z++) {
            LevelChunk chunk = this.chunk(x, z);
            if (chunk != null && (changed ? chunk.isUnsaved() : this.isNews(chunk))) {
               this.read(chunk, end);
            }
         }
      }
   }
}
