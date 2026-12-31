package dev.uranium.distant;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * The trees that stand on each 32 x 32 blocks of land, grown once. Every piece that they reach takes its part of the same lists, whatever its level is, so no
 * crown is cut where two pieces meet, and no tree jumps when the land gets finer. A list only depends on the seed and the ground of its own square, never on the
 * trees next door or on what was there first, so what was thrown away grows back the same. isExact: grown in the order of fixed trees. The same place can have
 * both kinds, because far away nobody can tell them apart, see LandPlants.isExact.
 */
final class Groves {
   private static final long USUAL_BYTES = Math.clamp(Long.getLong("uranium.distant.trees_mb", Math.clamp(Runtime.getRuntime().maxMemory() >> 25, 32L, 128L)), 0L, 1024L) << 20;
   static volatile boolean keepsMore;
   private final Map<Groves.Place, Groves.Slot> known = new LinkedHashMap<>(16, 0.75F, true);
   private final Set<Groves.Place> there = ConcurrentHashMap.newKeySet();
   private final LongAdder count = new LongAdder();
   private final LongAdder nanos = new LongAdder();
   /** The same for the exact ones alone. They cost several times as much, so one number for both says little. */
   private final LongAdder exactCount = new LongAdder();
   private final LongAdder exactNanos = new LongAdder();
   private final LongAdder waited = new LongAdder();
   private final Set<Thread> waiting = ConcurrentHashMap.newKeySet();
   private long bytes;

   /**
    * Only one thread grows a list, the others wait for it. Growing never asks for another list, so nobody waits in a circle.
    * wait: false gives null while another thread is at it. grow may give null, too, and then nothing is kept.
    */
   Groves.@Nullable Grove get(int tileX, int tileZ, boolean isExact, boolean wait, Supplier<Groves.@Nullable Grove> grow) {
      Groves.Place place = new Groves.Place(tileX, tileZ, isExact);
      Groves.Slot slot = this.slot(place);
      if (!slot.growing.tryLock()) {
         if (!wait) {
            return null;
         }

         slot = this.await(place, slot);
      }

      slot.by = Thread.currentThread();

      try {
         if (slot.grove == null) {
            long start = System.nanoTime();
            slot.grove = grow.get();
            long spent = System.nanoTime() - start;
            this.nanos.add(spent);
            if (isExact) {
               this.exactNanos.add(spent);
            }

            if (slot.grove != null) {
               this.count.increment();
               if (isExact) {
                  this.exactCount.increment();
               }

               this.keep(place, slot);
            }
         }

         return slot.grove;
      } finally {
         slot.by = null;
         slot.growing.unlock();
      }
   }

   private Groves.Slot slot(Groves.Place place) {
      synchronized (this.known) {
         return this.known.computeIfAbsent(place, any -> new Groves.Slot());
      }
   }

   /** Gives a slot that this thread has locked. It is another one if the thread that grew the first one got stuck. */
   private Groves.Slot await(Groves.Place place, Groves.Slot slot) {
      Thread thread = Thread.currentThread();
      boolean isInterrupted = false;
      long start = System.nanoTime();
      this.waiting.add(thread);

      try {
         while (true) {
            try {
               if (slot.growing.tryLock(100L, TimeUnit.MILLISECONDS)) {
                  return slot;
               }
            } catch (InterruptedException e) {
               isInterrupted = true;
            }

            slot = this.slot(place);
         }
      } finally {
         this.waited.add(System.nanoTime() - start);
         this.waiting.remove(thread);
         if (isInterrupted) {
            thread.interrupt();
         }
      }
   }

   boolean isWaiting(Thread thread) {
      return this.waiting.contains(thread);
   }

   /** What this thread was growing starts again with the next one who asks. */
   void leave(Thread thread) {
      synchronized (this.known) {
         this.known.values().removeIf(slot -> slot.by == thread && slot.bytes == 0);
      }
   }

   boolean has(int tileX, int tileZ, boolean isExact) {
      synchronized (this.known) {
         Groves.Slot slot = this.known.get(new Groves.Place(tileX, tileZ, isExact));
         return slot != null && slot.bytes > 0;
      }
   }

   /** Only looks: asks for nothing, and what is thrown away next stays the same. It can be gone a moment later. */
   boolean isThere(int tileX, int tileZ, boolean isExact) {
      return this.there.contains(new Groves.Place(tileX, tileZ, isExact));
   }

   /** The list if it is there, without growing it or waiting for it. */
   Groves.@Nullable Grove peek(int tileX, int tileZ, boolean isExact) {
      synchronized (this.known) {
         Groves.Slot slot = this.known.get(new Groves.Place(tileX, tileZ, isExact));
         return slot == null || slot.bytes == 0 ? null : slot.grove;
      }
   }

   /** With Ultra Trees the same place can have both kinds, and all exact ones within 1,280 blocks take 25 MB, and what is thrown away while it is needed grows again and again. */
   private static long mostBytes() {
      return keepsMore ? Math.clamp(Runtime.getRuntime().maxMemory() / 64L, USUAL_BYTES, 3L * USUAL_BYTES) : USUAL_BYTES;
   }

   private void keep(Groves.Place place, Groves.Slot slot) {
      long most = mostBytes();
      synchronized (this.known) {
         slot.bytes = slot.grove.bytes();
         if (this.known.get(place) == slot) {
            this.bytes += slot.bytes;
            this.there.add(place);
         }

         // The oldest come first. One that is still growing has no size yet and stays.
         for (var all = this.known.entrySet().iterator(); this.bytes > most && all.hasNext(); ) {
            Map.Entry<Groves.Place, Groves.Slot> next = all.next();
            Groves.Slot oldest = next.getValue();
            if (oldest.bytes > 0) {
               this.bytes -= oldest.bytes;
               this.there.remove(next.getKey());
               all.remove();
            }
         }
      }
   }

   /** For reports: how long all threads together have waited for lists that others were growing. */
   long waitedNanos() {
      return this.waited.sum();
   }

   String report() {
      long count = this.count.sum();
      long exact = this.exactCount.sum();
      return "%d lists of trees x %.1f ms, %.1f MB".formatted(count, this.nanos.sum() / 1.0E6 / Math.max(1L, count), this.bytes() / 1048576.0)
         + (exact == 0L ? "" : ", %d of them exact x %.1f ms".formatted(exact, this.exactNanos.sum() / 1.0E6 / exact));
   }

   long bytes() {
      synchronized (this.known) {
         return this.bytes;
      }
   }

   /**
    * Two pieces side by side never have the same number. Where their trees are in each other's way, those of the lower number stay. Always the one
    * further west would be simpler, but then crowns are missing along the same side of every piece.
    */
   static int rank(int tileX, int tileZ) {
      return (tileX & 1) * 2 + (tileZ & 1);
   }

   private static final class Slot {
      private Groves.@Nullable Grove grove;
      private int bytes;
      private volatile @Nullable Thread by;
      private final ReentrantLock growing = new ReentrantLock();
   }

   private record Place(int x, int z, boolean isExact) {
   }

   /**
    * One list. Each block, or a few equal ones above each other, is a number: 15 bits column in the square around the piece, 8 how high above the foot of
    * its tree, 2 how many, 7 which block. They are sorted by trees, and tree t goes from starts[t] to starts[t + 1].
    */
   record Grove(
      int minX, int minZ, int size, int[] runs, int[] starts, int[] feet, short[] footY, int[] reach, BlockState[] kinds, short[] ground, short @Nullable [] water, boolean isExact
   ) {
      static final int BELOW = 64;
      static final int KINDS = 128;
      static final int LONGEST = 4;
      /** Instead of a foot: something without a trunk, such as an iceberg. */
      static final int NO_FOOT = -1;

      static int run(int column, int above, int length, int kind) {
         return column << 17 | above << 9 | length - 1 << 7 | kind;
      }

      static int column(int run) {
         return run >>> 17;
      }

      static int above(int run) {
         return run >>> 9 & 255;
      }

      static int length(int run) {
         return (run >>> 7 & 3) + 1;
      }

      static int kind(int run) {
         return run & 127;
      }

      int trees() {
         return this.feet.length;
      }

      private int bytes() {
         return 200 + 4 * (this.runs.length + this.starts.length + this.feet.length + this.reach.length + this.kinds.length) + 2 * (this.footY.length + this.ground.length + (this.water == null ? 0 : this.water.length));
      }

      boolean isSame(Groves.Grove other) {
         return Arrays.equals(this.runs, other.runs)
            && Arrays.equals(this.starts, other.starts)
            && Arrays.equals(this.feet, other.feet)
            && Arrays.equals(this.footY, other.footY)
            && Arrays.equals(this.kinds, other.kinds);
      }
   }
}
