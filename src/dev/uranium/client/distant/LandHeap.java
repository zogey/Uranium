package dev.uranium.client.distant;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/**
 * How full Java's memory really is. Until Java clears it, garbage counts as used, and ZGC may let it pile up to the limit. Far land must not wait for that:
 * only what was left after the last clearing says whether the memory is running out.
 */
final class LandHeap {
   /** Percent of the memory. With less than this left after clearing, the rest is garbage, and Java clears it when it needs the room. */
   private static final int REALLY_FULL = 70;
   /** Just below where LandWorkers.isHeapPressured begins. */
   private static final int NOT_FULL = 81;
   private static final long LOOK_NANOS = 250000000L;
   private static final List<MemoryPoolMXBean> POOLS = ManagementFactory.getMemoryPoolMXBeans().stream().filter(pool -> pool.getType() == MemoryType.HEAP).toList();
   /** Percent of the memory. ZGC clears while the game goes on, but if the last of it runs out first, every thread stands still, up to 160 ms in a frame. */
   private static final int ALMOST_OUT = 88;
   private static final long WAIT_NANOS = 10000000L;
   private static final int MOST_WAITS = 30;
   private static final boolean CLEARS_BESIDE = ManagementFactory.getGarbageCollectorMXBeans().stream().anyMatch(collector -> collector.getName().startsWith("ZGC"));
   private static long lookedAt;
   private static long kept = -1L;

   private LandHeap() {
   }

   /** Used memory, but garbage never makes it look full. */
   static long used() {
      Runtime runtime = Runtime.getRuntime();
      return used(runtime.totalMemory() - runtime.freeMemory(), kept(), runtime.maxMemory());
   }

   /** kept: 0 as long as nothing has been cleared. Then nobody knows better than before. */
   static long used(long used, long kept, long max) {
      return kept <= 0L || kept >= max / 100L * REALLY_FULL ? used : Math.min(used, max / 100L * NOT_FULL);
   }

   /** What was left after the last clearing, in all parts of the memory together. */
   static long kept() {
      long now = System.nanoTime();
      if (kept < 0L || now - lookedAt >= LOOK_NANOS) {
         lookedAt = now;
         long sum = 0L;

         for (MemoryPoolMXBean pool : POOLS) {
            MemoryUsage left = pool.getCollectionUsage();
            sum += left == null ? 0L : left.getUsed();
         }

         kept = sum;
      }

      return kept;
   }

   /** Before a thread of far land begins something new, which asks for more memory than all others: a short rest while the memory is full of garbage. Never long, if it isn't garbage. */
   static void letClear() {
      for (int i = 0; CLEARS_BESIDE && i < MOST_WAITS && isAlmostOut(Runtime.getRuntime(), kept()); i++) {
         LockSupport.parkNanos(WAIT_NANOS);
      }
   }

   private static boolean isAlmostOut(Runtime runtime, long kept) {
      return isAlmostOut(runtime.totalMemory() - runtime.freeMemory(), kept, runtime.maxMemory());
   }

   static boolean isAlmostOut(long used, long kept, long max) {
      return used >= max / 100L * ALMOST_OUT && kept < max / 100L * REALLY_FULL;
   }

   static String report() {
      Runtime runtime = Runtime.getRuntime();
      return (runtime.totalMemory() - runtime.freeMemory() >> 20) + " of " + (runtime.maxMemory() >> 20) + " MB of Java's memory used, " + (kept() >> 20) + " MB after the last clearing";
   }
}
