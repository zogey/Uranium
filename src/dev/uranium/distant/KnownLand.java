package dev.uranium.distant;

import dev.uranium.Uranium;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.StandardOpenOption;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.FileUtil;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.jspecify.annotations.Nullable;

public final class KnownLand implements AutoCloseable {
   private static final int LEVELS = 11;
   private static final int SIZE = 32;
   private static final int LAST_LAMPS = 2;
   private static final int IN_MEMORY = 512;
   /** At most 12 KB each. */
   private static final int MOST_CLOSED = 1024;
   private static final long MILLIS_BETWEEN_SAVES = 10000L;
   private static final int ENOUGH_TO_DECIDE = 9;
   private static final Map<Path, Thread> WRITING = new ConcurrentHashMap<>();
   /** About 100 MB. A long flight has a tenth of it, a server that sends new land without end would fill the memory. */
   private static final int MOST_CHANGED = 1 << 20;
   private final Path folder;
   private final RegionStorageInfo info;
   private RegionFileStorage @Nullable [] files;
   private final HolderGetter<Biome> biomes;
   /** Chorus plants of explored land are only shown in the game's own End. Any other one, and any server's, looks as before there were any. */
   private final boolean chorus;
   private final Long2ObjectLinkedOpenHashMap<Surface> squares = new Long2ObjectLinkedOpenHashMap();
   /** Of pieces of level 0 to 2, see SeenCrowns. Taken away when the square or one beside it changes. */
   private final Long2ObjectLinkedOpenHashMap<SeenCrowns.Ends> crownEnds = new Long2ObjectLinkedOpenHashMap();
   private final LongOpenHashSet unsaved = new LongOpenHashSet();
   /** Squares on their way into the files, as they were when that began. Whoever needs one meanwhile takes it from here. */
   private final Map<Long, CompoundTag> writing = new ConcurrentHashMap<>();
   /** Held while a file is read or written. Taken inside the lock of this object, never the other way round. */
   private final Object disk = new Object();
   private final ConcurrentLinkedQueue<KnownLand.Seen> seen = new ConcurrentLinkedQueue<>();
   private final Map<Long, Long> changed = new ConcurrentHashMap<>();
   private final AtomicLong version = new AtomicLong();
   private final Thread thread;
   private volatile boolean closed;
   private volatile long decided;
   private boolean broken;
   private @Nullable Thread before;
   private @Nullable FileChannel lock;
   private Path opened;
   private boolean asked;
   private boolean taken;

   public KnownLand(Path folder, boolean several, RegionStorageInfo info, HolderGetter<Biome> biomes) {
      this(folder, several, info, biomes, false);
   }

   public KnownLand(Path folder, boolean several, RegionStorageInfo info, HolderGetter<Biome> biomes, boolean chorus) {
      this.chorus = chorus;
      this.biomes = biomes;
      this.folder = folder;
      this.info = info;
      if (!several) {
         this.files = this.open(folder);
      }

      this.thread = new Thread(this::run, "Uranium explored land");
      this.thread.setDaemon(true);
      this.thread.setPriority(1);
      this.before = WRITING.put(folder, this.thread);
      this.thread.start();
   }

   private RegionFileStorage[] open(Path folder) {
      this.opened = folder;
      RegionFileStorage[] files = new RegionFileStorage[11];

      for (int level = 0; level < 11; level++) {
         files[level] = new RegionFileStorage(this.info, folder.resolve(Integer.toString(level)), false);
      }

      return files;
   }

   /** Takes the folder whose land is the same as here. Where nothing can be compared, the start of the world has to be the same. */
   private synchronized void decide(List<KnownLand.Seen> first) {
      try {
         this.choose(first);
      } catch (RuntimeException | Error e) {
         // What is open and in memory may belong to another world.
         this.squares.clear();
         this.crownEnds.clear();
         if (this.files != null) {
            this.closeFiles();
            this.files = null;
         }

         throw e;
      }
   }

   private void choose(List<KnownLand.Seen> first) {
      this.waitForOthers();
      String start = first.getLast().start;
      int chosen = -1;
      int number = 0;

      for (; Files.isDirectory(this.folder.resolve(Integer.toString(number))); number++) {
         this.files = this.open(this.folder.resolve(Integer.toString(number)));
         int known = 0;
         int same = 0;

         for (KnownLand.Seen seen : first) {
            Surface square = this.square(0, Math.floorDiv(seen.chunkX, 2), Math.floorDiv(seen.chunkZ, 2), false);

            for (int i = 0; square != null && i < 256; i++) {
               int there = square.index((seen.chunkX & 1) * 16 + (i >> 4), (seen.chunkZ & 1) * 16 + (i & 15));
               if (square.isKnown(there) && (square.ground[there] != -32768 || seen.surface.ground[i] != -32768)) {
                  known++;
                  same += Math.abs(square.ground[there] - seen.surface.ground[i]) <= 2 ? 1 : 0;
               }
            }
         }

         this.squares.clear();
         this.crownEnds.clear();
         this.closeFiles();
         if (known >= 256 && same > known / 2) {
            chosen = number;
            break;
         }

         if (known < 256 && chosen < 0 && this.isStart(number, start)) {
            chosen = number;
         }
      }

      Path folder = this.folder.resolve(Integer.toString(chosen < 0 ? number : chosen));
      this.files = this.open(folder);
      this.decided = this.version.incrementAndGet();

      try {
         Files.createDirectories(folder);
         Files.writeString(folder.resolve("start"), start);
      } catch (IOException e) {
         this.complain(e);
      }
   }

   /** Land of older versions has no such file and may belong to any server. */
   private boolean isStart(int number, String start) {
      Path file = this.folder.resolve(Integer.toString(number)).resolve("start");

      try {
         return !Files.exists(file) || Files.readString(file).equals(start);
      } catch (IOException e) {
         this.complain(e);
         return false;
      }
   }

   private static String start(ChunkAccess chunk) {
      if (!(chunk instanceof LevelChunk real)) {
         return "";
      }

      GlobalPos start = real.getLevel().getRespawnData().globalPos();
      return start.dimension().identifier() + " " + start.pos().toShortString();
   }

   private void closeFiles() {
      synchronized (this.disk) {
         for (RegionFileStorage file : this.files) {
            try {
               file.close();
            } catch (IOException e) {
               this.complain(e);
            }
         }
      }
   }

   public void remember(ChunkAccess chunk, int sea) {
      if (!this.closed) {
         this.seen.add(new KnownLand.Seen(chunk.getPos().x(), chunk.getPos().z(), SurfaceReader.read(chunk, sea, this.chorus), start(chunk)));
         LockSupport.unpark(this.thread);
      }
   }

   public long version() {
      return this.version.get();
   }

   public long changedAt(long key) {
      return Math.max(this.decided, this.changed.getOrDefault(key, 0L));
   }

   private void run() {
      try {
         this.work();
      } finally {
         try {
            synchronized (this) {
               if (this.files != null) {
                  this.closeFiles();
                  this.files = null;
               }

               this.unlock();
            }
         } finally {
            WRITING.remove(this.folder, Thread.currentThread());
         }
      }
   }

   private void work() {
      long lastSave = System.currentTimeMillis();
      List<KnownLand.Seen> first = new ArrayList<>();

      while (true) {
         try {
            KnownLand.Seen next = this.seen.poll();
            if (this.files == null && (next != null || !first.isEmpty())) {
               if (next != null) {
                  first.add(next);
               }

               if (first.size() >= 9 || this.closed) {
                  this.decide(first);
                  first.forEach(this::add);
               }
            } else if (next != null) {
               this.add(next);
            } else if (this.closed) {
               this.saveLast();
               return;
            }

            long now = System.currentTimeMillis();
            if (now - lastSave > 10000L) {
               lastSave = now;
               this.save();
            }

            if (next == null && !this.closed) {
               LockSupport.parkNanos(this, TimeUnit.MILLISECONDS.toNanos(10000L));
               if (Thread.currentThread().isInterrupted()) {
                  return;
               }
            }
         } catch (RuntimeException | Error e) {
            // Without this thread nothing would be saved any more, and the folder would stay locked.
            this.complain(e);
            if (this.closed && this.seen.isEmpty()) {
               return;
            }

            LockSupport.parkNanos(this, TimeUnit.MILLISECONDS.toNanos(50L));
         }
      }
   }

   private synchronized void add(KnownLand.Seen seen) {
      int columnX = seen.chunkX * 16;
      int columnZ = seen.chunkZ * 16;
      int width = 16;
      Surface fine = this.square(0, Math.floorDiv(columnX, 32), Math.floorDiv(columnZ, 32), true);
      if (fine != null && fine.put(seen.surface, Math.floorMod(columnX, 32), Math.floorMod(columnZ, 32))) {
         long version = this.version.incrementAndGet();
         this.changed(0, columnX, columnZ, width, version);
         this.openCrowns(0, Math.floorDiv(columnX, 32), Math.floorDiv(columnZ, 32));

         for (int level = 1; level < 11; level++) {
            columnX >>= 1;
            columnZ >>= 1;
            width = Math.max(1, width / 2);
            Surface square = this.square(level, Math.floorDiv(columnX, 32), Math.floorDiv(columnZ, 32), true);
            if (square == null) {
               return;
            }

            boolean different = false;

            for (int x = columnX; x < columnX + width; x++) {
               for (int z = columnZ; z < columnZ + width; z++) {
                  different |= square.shrink(level, Math.floorMod(x, 32), Math.floorMod(z, 32), fine, Math.floorMod(2 * x, 32), Math.floorMod(2 * z, 32));
               }
            }

            if (level <= LAST_LAMPS) {
               int wide = 16 << level;
               different |= square.putLamps(fine.lamps, Math.floorMod(Math.floorDiv(2 * columnX, 32), 2) * wide, Math.floorMod(Math.floorDiv(2 * columnZ, 32), 2) * wide, wide);
            }

            if (!different) {
               return;
            }

            this.changed(level, columnX, columnZ, width, version);
            this.openCrowns(level, Math.floorDiv(columnX, 32), Math.floorDiv(columnZ, 32));
            fine = square;
         }
      }
   }

   private void changed(int level, int columnX, int columnZ, int width, long version) {
      this.unsaved.add(LandView.key(level, Math.floorDiv(columnX, 32), Math.floorDiv(columnZ, 32)));
      if (this.changed.size() >= MOST_CHANGED) {
         // From now on everything counts as changed at this moment. That only means looking at all pieces once more.
         this.decided = version;
         this.changed.clear();
      }

      for (int x = Math.floorDiv(columnX - 1, 32); x <= Math.floorDiv(columnX + width, 32); x++) {
         for (int z = Math.floorDiv(columnZ - 1, 32); z <= Math.floorDiv(columnZ + width, 32); z++) {
            this.changed.put(LandView.key(level, x, z), version);
         }
      }
   }

   public synchronized int show(LandTile tile) {
      if (tile.level < 11 && this.files != null) {
         int known = 0;
         int fromX = (tile.x >> tile.level) - 1;
         int fromZ = (tile.z >> tile.level) - 1;

         for (int squareX = Math.floorDiv(fromX, 32); squareX <= Math.floorDiv(fromX + 34 - 1, 32); squareX++) {
            for (int squareZ = Math.floorDiv(fromZ, 32); squareZ <= Math.floorDiv(fromZ + 34 - 1, 32); squareZ++) {
               Surface square = this.square(tile.level, squareX, squareZ, false);
               if (square != null) {
                  for (int x = Math.max(fromX, squareX * 32); x < Math.min(fromX + 34, (squareX + 1) * 32); x++) {
                     for (int z = Math.max(fromZ, squareZ * 32); z < Math.min(fromZ + 34, (squareZ + 1) * 32); z++) {
                        int from = square.index(x - squareX * 32, z - squareZ * 32);
                        int to = (x - fromX) * 34 + z - fromZ;
                        // The land of the seed is better than a red wall. On servers there is none, and the wall is better than a hole.
                        if (square.isKnown(from) && (!square.isBarrier(from) || tile.ground[to] == LandTile.NONE)) {
                           known++;
                           square.show(from, tile, to, this.chorus);
                        }
                     }
                  }
               }
            }
         }

         tile.closeCaves();
         if (known > 0 && SeenCrowns.on && tile.level <= SeenCrowns.LAST_LEVEL) {
            this.closeCrowns(tile, Math.floorDiv(fromX + 1, SIZE), Math.floorDiv(fromZ + 1, SIZE));
         }

         if (tile.level <= LAST_LAMPS) {
            this.showLamps(tile);
         }

         return known;
      } else {
         return 0;
      }
   }

   /** Whether anything was seen in the square of this piece or in one beside it: what stands there can reach into it. */
   public synchronized boolean isNearSeen(int level, int tileX, int tileZ) {
      if (level >= LEVELS || this.files == null) {
         return false;
      }

      for (int i = 0; i < 9; i++) {
         if (this.square(level, tileX - 1 + i / 3, tileZ - 1 + i % 3, false) != null) {
            return true;
         }
      }

      return false;
   }

   /** What was seen beyond the border of a piece with blocks, as far as its light comes from. The squares are those that show has just looked at. */
   synchronized void showAround(LandTile tile) {
      LandBlocks blocks = tile.blocks;
      if (this.files == null || blocks == null || tile.isOpen) {
         return;
      }

      int margin = blocks.margin;
      int squareX = tile.x >> tile.level + 5;
      int squareZ = tile.z >> tile.level + 5;
      Surface[] squares = new Surface[9];

      for (int sideX = -1; sideX <= 1; sideX++) {
         for (int sideZ = -1; sideZ <= 1; sideZ++) {
            Surface square = this.square(tile.level, squareX + sideX, squareZ + sideZ, false);
            squares[sideX * 3 + sideZ + 4] = square;
            if (square == null || sideX == 0 && sideZ == 0) {
               continue;
            }

            for (int x = Math.max(-margin, sideX * 32); x < Math.min(32 + margin, sideX * 32 + 32); x++) {
               for (int z = Math.max(-margin, sideZ * 32); z < Math.min(32 + margin, sideZ * 32 + 32); z++) {
                  int from = square.index(x - sideX * 32, z - sideZ * 32);
                  if ((x < -1 || x > 32 || z < -1 || z > 32) && square.isKnown(from) && !square.isBarrier(from)) {
                     blocks.knowAround(blocks.index(x, z), square, from);
                  }
               }
            }
         }
      }

      RoofLight.spread(blocks, squares, tile.level);
   }

   private void openCrowns(int level, int squareX, int squareZ) {
      for (int x = -1; x <= 1 && level <= SeenCrowns.LAST_LEVEL; x++) {
         for (int z = -1; z <= 1; z++) {
            this.crownEnds.remove(LandView.key(level, squareX + x, squareZ + z));
         }
      }
   }

   /** Show has read nearly all squares that this needs for the same piece already. */
   private void closeCrowns(LandTile tile, int squareX, int squareZ) {
      long key = LandView.key(tile.level, squareX, squareZ);
      SeenCrowns.Ends ends = (SeenCrowns.Ends)this.crownEnds.getAndMoveToFirst(key);
      if (ends == null) {
         ends = SeenCrowns.close(tile.level, (x, z) -> this.square(tile.level, squareX + x, squareZ + z, false),
            (x, z) -> this.square(0, (squareX << tile.level) + x, (squareZ << tile.level) + z, false));
         this.crownEnds.putAndMoveToFirst(key, ends);
         if (this.crownEnds.size() > MOST_CLOSED) {
            this.crownEnds.removeLast();
         }
      }

      for (int i = 0; i < 34 * 34 && ends != SeenCrowns.SAME; i++) {
         int end = ends.under()[i];
         if (end != LandTile.NONE && tile.seen[i] && tile.crown[i] != LandTile.NONE && tile.under[i] > Math.max(tile.ground[i], tile.water[i]) + 2) {
            tile.closeCrown(i, end, ends.air()[i]);
         }
      }
   }

   private void showLamps(LandTile tile) {
      int wide = 32 << tile.level;
      LongArrayList known = new LongArrayList();

      for (int x = -1; x <= 1; x++) {
         for (int z = -1; z <= 1; z++) {
            Surface square = this.square(tile.level, Math.floorDiv(tile.x, wide) + x, Math.floorDiv(tile.z, wide) + z, false);

            for (int i = 0; square != null && i < square.lamps.size(); i++) {
               long lamp = square.lamps.getLong(i);
               int blockX = Lamps.x(lamp) + x * wide;
               int blockZ = Lamps.z(lamp) + z * wide;
               if (Math.min(blockX, blockZ) >= -Lamps.AROUND && Math.max(blockX, blockZ) < wide + Lamps.AROUND) {
                  known.add(Lamps.move(lamp, x * wide, z * wide));
               }
            }
         }
      }

      if (tile.lamps != null || !known.isEmpty()) {
         tile.lamps = Lamps.join(tile.lamps, lamp -> this.isSeen(tile.level, tile.x + Lamps.x(lamp) >> tile.level, tile.z + Lamps.z(lamp) >> tile.level), known);
      }
   }

   /** For reports: whether a column of a tile was explored or has to be worked out. */
   public synchronized boolean isSeen(int level, int columnX, int columnZ) {
      Surface square = this.files == null || level >= LEVELS ? null : this.square(level, Math.floorDiv(columnX, SIZE), Math.floorDiv(columnZ, SIZE), false);
      return square != null && square.isKnown(square.index(Math.floorMod(columnX, SIZE), Math.floorMod(columnZ, SIZE)));
   }

   public synchronized String explain(int x, int z) {
      Surface square = this.files == null ? null : this.square(0, Math.floorDiv(x, 32), Math.floorDiv(z, 32), false);
      int i = square == null ? 0 : square.index(Math.floorMod(x, 32), Math.floorMod(z, 32));
      return square != null && square.isKnown(i)
         ? "seen with ground "
            + square.ground[i]
            + " of "
            + square.top[i]
            + ", water "
            + square.water[i]
            + " of "
            + square.wet[i]
            + ", crown "
            + square.crown[i]
            + (square.hollows != null && square.hollows.has(i) ? ", air below " + square.hollows.roof[i] + " down to " + square.hollows.surface(i) : "")
         : "never seen";
   }

   /** Null if nothing is known there. Also with create if the file has something that can't be read, for whatever reason: a new square would be written over it. */
   private @Nullable Surface square(int level, int x, int z, boolean create) {
      long key = LandView.key(level, x, z);
      Surface square = (Surface)this.squares.getAndMoveToFirst(key);
      if (square != null) {
         return square;
      }

      this.waitForOthers();
      this.lock();
      if (this.taken) {
         this.openAgain();
      }

      try {
         CompoundTag tag = this.writing.get(key);
         if (tag == null) {
            synchronized (this.disk) {
               ChunkPos place = new ChunkPos(x, z);
               tag = this.files[level].read(place);
               if (tag == null && create) {
                  // Minecraft also says null for a square that is there, but cut off, and for a file it could not look for.
                  RegionFile file = this.files[level].getRegionFile(place, false);
                  Path path = this.opened.resolve(level + "/r." + place.getRegionX() + "." + place.getRegionZ() + ".mca");
                  if (file == null ? !Files.notExists(path) : file.hasChunk(place)) {
                     throw new IOException("A square of explored land is damaged and stays as it is: level " + level + ", " + place);
                  }
               }
            }
         }

         square = tag == null ? null : SurfaceFile.read(tag, 32, this.biomes);
         if (tag != null && square == null) {
            throw new IOException("A square of explored land is damaged or of another version and stays as it is: level " + level + ", " + x + " " + z);
         }
      } catch (IOException | RuntimeException | OutOfMemoryError e) {
         this.complain(e);
         return null;
      }

      if (square == null && create) {
         square = new Surface(32);
      }

      if (square != null) {
         this.squares.putAndMoveToFirst(key, square);

         while (this.squares.size() > 512) {
            long last = this.squares.lastLongKey();
            this.save(last);
            if (this.unsaved.contains(last) && this.squares.size() <= 1024) {
               break;
            }

            this.unsaved.remove(last);
            this.squares.removeLast();
         }
      }

      return square;
   }

   /**
    * All that has changed. Only the bytes of one square after the other are taken under the lock. Everybody who makes a piece of land asks for explored land first,
    * and stood still for up to 100 ms while some hundred squares were packed and written. A square that changes meanwhile is marked again and written the next time.
    */
   private void save() {
      long[] keys;
      synchronized (this) {
         keys = this.unsaved.toLongArray();
      }

      for (long key : keys) {
         CompoundTag tag;
         RegionFileStorage file;
         synchronized (this) {
            tag = this.unsaved.remove(key) ? this.bytes(key) : null;
            if (tag == null) {
               continue;
            }

            file = this.files[LandView.level(key)];
            this.writing.put(key, tag);
         }

         boolean again = false;
         synchronized (this.disk) {
            // Not if the square had to leave the memory meanwhile: then a newer one is in the file already.
            if (this.writing.get(key) == tag) {
               again = !this.write(file, key, tag);
               if (!again) {
                  this.writing.remove(key, tag);
               }
            }
         }

         if (again) {
            synchronized (this) {
               this.unsaved.add(key);
               this.writing.remove(key, tag);
            }
         }
      }
   }

   /** Nobody comes back later for what can't be written now. */
   private void saveLast() {
      for (int i = 0; i < 3; i++) {
         try {
            this.save();
         } catch (RuntimeException | Error e) {
            this.complain(e);
         }

         synchronized (this) {
            if (this.unsaved.isEmpty()) {
               return;
            }
         }

         LockSupport.parkNanos(this, TimeUnit.MILLISECONDS.toNanos(200L));
      }
   }

   /** One square that has to leave the memory, at once. Also if it is on its way into the file: that may still fail. */
   private void save(long key) {
      if (this.unsaved.remove(key) | this.writing.remove(key) != null) {
         CompoundTag tag = this.bytes(key);
         if (tag != null) {
            synchronized (this.disk) {
               if (!this.write(this.files[LandView.level(key)], key, tag)) {
                  this.unsaved.add(key);
               }
            }
         }
      }
   }

   private @Nullable CompoundTag bytes(long key) {
      Surface square = (Surface)this.squares.get(key);
      if (square != null && !this.taken) {
         try {
            return SurfaceFile.write(square);
         } catch (RuntimeException e) {
            this.complain(e);
         } catch (OutOfMemoryError e) {
            this.unsaved.add(key);
            this.complain(e);
         }
      }

      return null;
   }

   /** False if it should be tried again. */
   private boolean write(RegionFileStorage file, long key, CompoundTag tag) {
      try {
         file.write(new ChunkPos(LandView.tileX(key), LandView.tileZ(key)), tag);
      } catch (IOException | OutOfMemoryError e) {
         this.complain(e);
         return false;
      } catch (RuntimeException e) {
         this.complain(e);
      }

      return true;
   }

   private void waitForOthers() {
      Thread before = this.before;
      if (before != null) {
         this.before = null;

         try {
            before.join();
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
         }
      }
   }

   /** Only one game may write into a folder. Any other one keeps what it sees in memory. */
   private void lock() {
      if (!this.asked) {
         this.asked = true;

         try {
            FileUtil.createDirectoriesSafe(this.folder);
            this.lock = FileChannel.open(this.folder.resolve("in-use"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            this.taken = this.lock.tryLock() == null;
         } catch (OverlappingFileLockException e) {
            this.taken = true;
         } catch (IOException e) {
            this.complain(e);
         }

         if (this.taken) {
            Uranium.LOGGER.warn("Another game uses the explored land in {}. This one does not save any", this.folder);
         }
      }
   }

   /** The other game moves squares inside its files, so what this one knows about their places is old. */
   private void openAgain() {
      this.closeFiles();
      this.files = this.open(this.opened);
   }

   private void unlock() {
      if (this.lock != null) {
         try {
            this.lock.close();
         } catch (IOException e) {
            this.complain(e);
         }
      }
   }

   private void complain(Throwable e) {
      if (!this.broken) {
         this.broken = true;
         Uranium.LOGGER.error("Could not read or write explored land", e);
      }
   }

   @Override
   public void close() {
      this.closed = true;
      LockSupport.unpark(this.thread);
   }

   void awaitClosed() throws InterruptedException {
      this.thread.join();
   }

   private record Seen(int chunkX, int chunkZ, Surface surface, String start) {
   }
}
