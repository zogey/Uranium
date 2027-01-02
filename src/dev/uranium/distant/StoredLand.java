package dev.uranium.distant;

import dev.uranium.Uranium;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

/**
 * Finished pieces of distant land on disk. Whatever isn't surely right counts as not there, and the piece is made anew. Each game writes files of its own, so a
 * crash costs at most the record it was at.
 */
public final class StoredLand implements AutoCloseable {
   private static final long FILE = 0x55524C414E443031L;
   private static final int RECORD = 0x50494543;
   public static final int MADE_WITH = 32;
   private static final int HEADER = 8 + MADE_WITH;
   private static final int RECORD_HEADER = 4 + 8 + 4 + 4 + 4;
   /** No piece comes near it. A damaged length must not ask for all memory. */
   private static final int LARGEST = 1 << 26;
   private static final int MOST_WAITING = 512;
   private static final int FILES = 8;
   static final long FREE = 1L << 30;
   private static final String END = ".land";
   /** In the folder of a dimension, beside what was seen there. */
   public static final String FOLDER = "made";
   private final Path folder;
   private final Supplier<byte @Nullable []> asked;
   private byte[] madeWith = new byte[MADE_WITH];
   private final long room;
   private final Map<Long, Place> places = new ConcurrentHashMap<>();
   private final ArrayDeque<Stored> files = new ArrayDeque<>();
   private final LinkedBlockingQueue<Waiting> waiting = new LinkedBlockingQueue<>(MOST_WAITING);
   private final Thread thread;
   private volatile long limit;
   private volatile boolean closed;
   private volatile boolean full;
   private volatile boolean isRead;
   private @Nullable Stored own;
   private final boolean sharesLimit;
   /** Bytes of the other dimensions. Nobody writes there while this one is open. */
   private long elsewhere;
   private long looked = -1L;

   /** room: so much has to stay free on the disk. */
   StoredLand(Path folder, Supplier<byte @Nullable []> madeWith, long limit, long room) {
      this.folder = folder;
      this.asked = madeWith;
      this.limit = limit;
      this.room = room;
      this.sharesLimit = folder.getFileName().toString().equals(FOLDER);
      this.thread = new Thread(this::run, "Uranium stored land");
      this.thread.setDaemon(true);
      this.thread.setPriority(Thread.MIN_PRIORITY);
      this.thread.start();
   }

   /** madeWith: 32 bytes that say what the land is made with, worked out by the thread of the store. Null: nobody knows, and nothing is stored. */
   public StoredLand(Path folder, Supplier<byte @Nullable []> madeWith, long limit) {
      this(folder, madeWith, limit, FREE);
   }

   /** Never on the render thread. Null: it isn't there or not surely right. */
   public byte @Nullable [] read(long key) {
      Place place = this.places.get(key);
      if (place == null || this.closed) {
         return null;
      }

      try {
         ByteBuffer packed = ByteBuffer.allocate(place.length);
         if (read(place.file.channel, packed, place.at) && sum(key, place.size, packed.array()) == place.sum) {
            byte[] all = new byte[place.size];
            Inflater inflater = new Inflater(true);

            try {
               inflater.setInput(packed.array());
               if (inflater.inflate(all) == all.length) {
                  return all;
               }
            } finally {
               inflater.end();
            }
         }
      } catch (IOException | DataFormatException | RuntimeException e) {
         Uranium.LOGGER.debug("A stored piece of distant land can't be read", e);
      }

      this.places.remove(key, place);
      return null;
   }

   /** The bytes are worked out by the thread that writes them. Null from there: it isn't stored after all. */
   public void write(long key, Supplier<byte @Nullable []> bytes) {
      if (!this.closed && !this.full && this.limit > 0L) {
         this.waiting.offer(new Waiting(key, bytes));
      }
   }

   public boolean has(long key) {
      return this.places.containsKey(key);
   }

   /** 0 deletes everything. */
   public void setLimit(long limit) {
      this.limit = limit;
      this.waiting.offer(new Waiting(0L, () -> null));
   }

   /** Writes what waits. */
   @Override
   public void close() {
      this.closed = true;
      // It may wait for the next piece, and an interrupt would close its files.
      this.waiting.offer(new Waiting(0L, () -> null));
   }

   /** For tests and for a world that is deleted: until all files are closed. */
   public void awaitEnd() throws InterruptedException {
      this.thread.join();
   }

   boolean awaitRead() throws InterruptedException {
      while (!this.isRead && this.thread.isAlive()) {
         Thread.sleep(1L);
      }

      return this.isRead;
   }

   private void run() {
      try {
         byte[] with = this.asked.get();
         if (with == null || with.length != MADE_WITH) {
            return;
         }

         this.madeWith = with;
         this.find();
         this.isRead = true;
         this.trim();

         while (!this.closed || !this.waiting.isEmpty()) {
            Waiting next = this.waiting.poll(1L, TimeUnit.SECONDS);
            if (next != null) {
               byte[] bytes = next.bytes.get();
               if (bytes != null && !this.full && this.limit > 0L) {
                  this.add(next.key, bytes);
               }
            }

            this.trim();
         }
      } catch (IOException | InterruptedException | RuntimeException e) {
         Uranium.LOGGER.warn("Finished distant land isn't stored any more in this game: {}", e.toString());
      } finally {
         this.full = true;
         this.closed = true;
         this.places.clear();

         for (Stored file : this.files) {
            file.close();
         }
      }
   }

   private void find() throws IOException {
      if (!Files.isDirectory(this.folder)) {
         return;
      }

      List<Stored> found = new ArrayList<>();

      try (Stream<Path> entries = Files.list(this.folder)) {
         for (Path path : entries.filter(path -> number(path) >= 0L).sorted(Comparator.comparingLong(StoredLand::number)).toList()) {
            Stored file = null;

            try {
               file = new Stored(path, FileChannel.open(path, StandardOpenOption.READ));
               ByteBuffer header = ByteBuffer.allocate(HEADER);
               byte[] with = new byte[MADE_WITH];
               boolean isOurs = read(file.channel, header, 0L) && header.flip().getLong() == FILE;
               if (isOurs) {
                  header.get(with);
               }

               if (isOurs && Arrays.equals(with, this.madeWith)) {
                  found.add(file);
                  file = null;
               }
            } catch (IOException e) {
               Uranium.LOGGER.debug("Stored distant land {} can't be opened", path, e);
            }

            if (file != null) {
               file.close();
               Files.deleteIfExists(path);
            }
         }
      }

      this.files.addAll(found);

      for (Stored file : found) {
         this.index(file);
      }
   }

   /** The last record of a key counts. Behind one that isn't whole nobody knows where the next begins. */
   private void index(Stored file) throws IOException {
      long size = file.channel.size();
      file.size = size;
      ByteBuffer header = ByteBuffer.allocate(RECORD_HEADER);

      for (long at = HEADER; at + RECORD_HEADER <= size && !this.closed;) {
         header.clear();
         if (!read(file.channel, header, at)) {
            return;
         }

         header.flip();
         int magic = header.getInt();
         long key = header.getLong();
         int length = header.getInt(), unpacked = header.getInt(), sum = header.getInt();
         at += RECORD_HEADER;
         if (magic != RECORD || length <= 0 || length > LARGEST || unpacked <= 0 || unpacked > LARGEST || at + length > size) {
            return;
         }

         this.places.put(key, new Place(file, at, length, unpacked, sum));
         at += length;
      }
   }

   private void add(long key, byte[] all) throws IOException {
      Stored file = this.own;
      if (file == null || file.size >= Math.max(1L, this.limit / FILES)) {
         if (!this.hasRoom()) {
            return;
         }

         file = this.begin();
         this.trimOthers();
      }

      byte[] packed = new byte[all.length + all.length / 1000 + 64];
      Deflater deflater = new Deflater(1, true);
      int length;

      try {
         deflater.setInput(all);
         deflater.finish();
         length = deflater.deflate(packed);
         if (!deflater.finished()) {
            return;
         }
      } finally {
         deflater.end();
      }

      byte[] exact = Arrays.copyOf(packed, length);
      int sum = sum(key, all.length, exact);
      ByteBuffer record = ByteBuffer.allocate(RECORD_HEADER + length).putInt(RECORD).putLong(key).putInt(length).putInt(all.length).putInt(sum).put(exact).flip();
      long at = file.size;
      file.size += record.remaining();

      while (record.hasRemaining()) {
         file.channel.write(record, file.size - record.remaining());
      }

      this.places.put(key, new Place(file, at + RECORD_HEADER, length, all.length, sum));
   }

   private boolean hasRoom() throws IOException {
      Files.createDirectories(this.folder);
      if (Files.getFileStore(this.folder).getUsableSpace() >= this.room + this.limit / FILES) {
         return true;
      }

      this.full = true;
      Uranium.LOGGER.warn("There is little space left on the disk, so finished distant land isn't stored in this game");
      return false;
   }

   private Stored begin() throws IOException {
      Path path = this.folder.resolve((this.files.isEmpty() ? 0L : number(this.files.getLast().path) + 1L) + END);
      Stored file = new Stored(path, FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE));
      ByteBuffer header = ByteBuffer.allocate(HEADER).putLong(FILE).put(this.madeWith).flip();

      while (header.hasRemaining()) {
         file.channel.write(header, header.position());
      }

      file.size = HEADER;
      this.files.add(file);
      this.own = file;
      return file;
   }

   /** The files of the other dimensions of this world, the oldest first. They lie in <world>/<dimension>/<name of this folder>. */
   private List<Path> others() throws IOException {
      Path dimension = this.folder.toAbsolutePath().getParent(), world = dimension == null ? null : dimension.getParent();
      if (!this.sharesLimit || world == null || !Files.isDirectory(world)) {
         return List.of();
      }

      List<Path> others = new ArrayList<>();

      try (Stream<Path> dimensions = Files.list(world)) {
         for (Path other : dimensions.filter(other -> !other.equals(dimension)).map(other -> other.resolve(this.folder.getFileName())).filter(Files::isDirectory).toList()) {
            try (Stream<Path> files = Files.list(other)) {
               files.filter(path -> number(path) >= 0L).forEach(others::add);
            }
         }
      }

      others.sort(Comparator.comparingLong(path -> path.toFile().lastModified()));
      return others;
   }

   private void trimOthers() throws IOException {
      long all = 0L;

      for (Stored file : this.files) {
         all += file.size;
      }

      List<Path> others = this.others();

      for (Path other : others) {
         all += other.toFile().length();
      }

      // A new file of this dimension gets its room at once.
      long most = this.limit - this.limit / FILES;

      for (Path other : others) {
         if (all > most && (this.files.isEmpty() || other.toFile().lastModified() <= this.files.getFirst().path.toFile().lastModified())) {
            all -= other.toFile().length();
            Files.deleteIfExists(other);
         }
      }

      this.elsewhere = this.others().stream().mapToLong(path -> path.toFile().length()).sum();
   }

   private void trim() throws IOException {
      if (this.looked != this.limit) {
         this.looked = this.limit;
         this.trimOthers();
      }

      long all = this.elsewhere;

      for (Stored file : this.files) {
         all += file.size;
      }

      while (all > this.limit && !this.files.isEmpty()) {
         Stored oldest = this.files.removeFirst();
         all -= oldest.size;
         this.own = this.own == oldest ? null : this.own;
         this.places.values().removeIf(place -> place.file == oldest);
         oldest.close();
         Files.deleteIfExists(oldest.path);
      }
   }

   private static long number(Path path) {
      String name = path.getFileName().toString();
      return name.matches("\\d{1,15}\\.land") ? Long.parseLong(name.substring(0, name.length() - END.length())) : -1L;
   }

   private static boolean read(FileChannel channel, ByteBuffer into, long at) throws IOException {
      while (into.hasRemaining()) {
         int read = channel.read(into, at + into.position());
         if (read < 0) {
            return false;
         }
      }

      return true;
   }

   private static int sum(long key, int size, byte[] packed) {
      CRC32 sum = new CRC32();
      sum.update(ByteBuffer.allocate(12).putLong(key).putInt(size).flip());
      sum.update(packed);
      return (int)sum.getValue();
   }

   private record Place(Stored file, long at, int length, int size, int sum) {
   }

   private record Waiting(long key, Supplier<byte @Nullable []> bytes) {
   }

   private static final class Stored {
      final Path path;
      final FileChannel channel;
      volatile long size;

      Stored(Path path, FileChannel channel) {
         this.path = path;
         this.channel = channel;
      }

      void close() {
         try {
            this.channel.close();
         } catch (IOException e) {
            Uranium.LOGGER.debug("Stored distant land {} can't be closed", this.path, e);
         }
      }
   }
}
