package dev.uranium.client.distant;

import dev.uranium.Uranium;
import dev.uranium.distant.ExactLists;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.CardLand;
import dev.uranium.distant.KnownLand;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.LandColors;
import dev.uranium.distant.LandLight;
import dev.uranium.distant.LandMesher;
import dev.uranium.distant.LandPlants;
import dev.uranium.distant.LandPrograms;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandSource;
import dev.uranium.distant.LandTile;
import dev.uranium.distant.LandView;
import dev.uranium.distant.Shading;
import dev.uranium.thread.Priorities;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Collectors;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

final class LandWorkers {
   private static final int MOST_WRONG = 4;
   private static final int WRONG_BLOCKS = 2;
   private static final int MOST_READY = 128;
   private static final int QUICK = 4;
   private static final int FREE = 2;
   private static final int MOST_LONG = 16;
   private static final int MOST_LONG_ALONE = 64;
   private static final long SMALL_HEAP_BYTES = 4823449600L;
   private static final int SMALL_HEAP_MAX_THREADS = 6;
   private static final int HEAP_THROTTLE_PERCENT = 82;
   private static final int HEAP_PAUSE_PERCENT = 90;
   private final @Nullable LandSource source;
   /** Instead of a version: nobody draws this piece, only its ground is needed. */
   private static final long ONLY_GROUND = Long.MIN_VALUE;
   private final @Nullable LandPlants plants;
   private final KnownLand known;
   /** Null only in tests without a window. Then all pieces arrive empty. */
   private final @Nullable BlockPalette palette;
   private final Set<Long> taken = ConcurrentHashMap.newKeySet();
   private final Queue<LandWorkers.Finished> finished = new ConcurrentLinkedQueue<>();
   private final AtomicInteger ready = new AtomicInteger();
   private final Queue<LandCard.Answer> answers = new ConcurrentLinkedQueue<>();
   private final Queue<LandCard.Answer> longAnswers = new ConcurrentLinkedQueue<>();
   private final AtomicInteger busyLong = new AtomicInteger();
   private final AtomicInteger askedLong = new AtomicInteger();
   /**
    * Long pieces that are missing in the picture, see LandChoice.first. Up to 24 of them aren't made as a quick guess first, and in one row with the others they came last:
    * behind all answers for land that nobody sees, while the two threads that are kept free for missing land may not take long pieces.
    */
   private final Queue<LandCard.Answer> firstAnswers = new ConcurrentLinkedQueue<>();
   private final AtomicInteger busyFirst = new AtomicInteger();
   private final AtomicInteger askedFirst = new AtomicInteger();
   /** As many as of the others: each keeps a copy of what the card said, and more than that aren't made at the same time on most computers anyway. */
   private static final int MOST_FIRST = 16;
   /** With a single thread nobody is left for the others, so they get every fourth turn. */
   private static final int MOST_FIRST_IN_ROW = 3;
   private final AtomicInteger firstInRow = new AtomicInteger();
   private final Queue<Thread> idle = new ConcurrentLinkedQueue<>();
   private final AtomicIntegerArray tested = new AtomicIntegerArray(4);
   /** For each kind the pieces looked at since one differed, which is the first of them. Only touched with the lock on tested. */
   private final List<List<Place>> doubts = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
   private final AtomicLongArray spent = new AtomicLongArray(20);
   private volatile @Nullable LandCard card;
   private volatile LandWorkers.Wish wish = LandWorkers.Wish.of(0, 0, new long[0], new BitSet(), new BitSet(), new BitSet(), new long[0], new LongOpenHashSet());
   private volatile int allowed = 1;
   private final AtomicInteger working = new AtomicInteger();
   private volatile boolean urgent;
   private volatile boolean isSettled;
   /** Nothing is missing or guessed in the picture. Until then every piece grows its trees alone, because their lists would hold up the first view. */
   private volatile boolean hasView;
   /** Two threads never take long pieces, so that what is missing after a zoom or a jump gets one at once. As long as there is nothing for them, so many of them make trees whole. */
   private static final int TREES = Integer.getInteger("uranium.distant.trees_threads", 2);
   private volatile long[] trees = new long[0];
   private volatile LongOpenHashSet repairs = new LongOpenHashSet();
   private volatile LongOpenHashSet whole = new LongOpenHashSet();
   private volatile LongOpenHashSet building = new LongOpenHashSet();
   private volatile LongOpenHashSet exact = new LongOpenHashSet();
   private volatile UltraTrees.@Nullable Near near;
   private volatile LandWorkers.Exact exactLists = new LandWorkers.Exact(null, null, null);
   private final Queue<LandCard.Answer> treeAnswers = new ConcurrentLinkedQueue<>();
   private final AtomicInteger busyTrees = new AtomicInteger();
   private final AtomicInteger askedTrees = new AtomicInteger();
   /** What is made once more now. If one of them is wanted for another reason meanwhile, it must not wait like a repair. */
   private final Set<Long> repairing = ConcurrentHashMap.newKeySet();
   private final AtomicBoolean dropped = new AtomicBoolean();
   /** Repairs that ended in an error or hung. The piece that is there stays, and isn't tried again before it is wanted for another reason. */
   private final Set<Long> failed = ConcurrentHashMap.newKeySet();
   /** Repairs that ended with trees grown alone once more, because the ground for a list was gone. If this goes on rising in land that is finished, they go round and round. */
   private final AtomicInteger aloneAgain = new AtomicInteger();
   /** Pieces under way that wait for the ground of lists. Only the first who wants a list asks for its ground, and that can be a repair, whose questions come last. */
   private final Set<LandTile> onLists = ConcurrentHashMap.newKeySet();
   private volatile boolean stopped;
   private final AtomicBoolean complained = new AtomicBoolean();
   private final AtomicBoolean toldBlack = new AtomicBoolean();
   /** Most pieces take some milliseconds. A thread that waits this long for anything won't get it, one that still works may only be slow. */
   private static final int MOST_SECONDS_WAITING = 5;
   private static final int MOST_SECONDS_BUSY = 60;
   private static final int MOST_UNNAMED = 16;
   private final Set<LandWorkers.Worker> workers = ConcurrentHashMap.newKeySet();
   private final Queue<LandWorkers.Task> again = new ConcurrentLinkedQueue<>();
   private final Set<Long> hung = new HashSet<>();
   private int started;
   private int unnamed;
   private volatile boolean isOpen;
   private long watchedAt = System.nanoTime();

   /** The heights of the world, for pieces made without the seed (LandTile.showAlone). 0: not known yet. */
   private volatile int minY;
   private volatile @Nullable PieceStore store;
   private volatile int height;

   LandWorkers(@Nullable LandSource source, @Nullable LandPlants plants, KnownLand known, @Nullable BlockPalette palette, int threads) {
      this.source = source;
      this.isOpen = source != null && source.isOpen();
      this.plants = plants;
      this.known = known;
      this.palette = palette;

      for (int i = 1; i <= threads; i++) {
         this.start();
      }
   }

   /** Finished pieces of earlier games, see PieceStore. */
   void useStore(@Nullable PieceStore store) {
      this.store = store;
   }

   /** Whether a stored piece takes the place of this one that was just begun. */
   private boolean isStored(LandTile tile, long key, long version) {
      PieceStore store = this.store;
      LandWorkers.Finished finished = store == null || tile.withoutTrees || tile.planted || tile.hung ? null : store.read(key, tile.isAlone, exactMask(tile, tile.isAlone), version);
      if (finished == null || !StoredPiece.fits(finished, tile.isShaped())) {
         return false;
      }

      this.deliver(finished);
      return true;
   }

   /** Whether what was seen before belongs to a world without a floor. With the seed that is known already. */
   void setOpen(boolean isOpen) {
      this.isOpen = isOpen;
   }

   private void start() {
      LandWorkers.Worker worker = new LandWorkers.Worker(++this.started);
      this.workers.add(worker);
      worker.start();
   }

   /**
    * Looks once a second whether a worker hangs. A plant of a mod or data pack can wait for something that never comes, and one after the other all workers would
    * end in it. Its place goes to a new worker, and the piece is made again without that plant.
    */
   void watch() {
      long now = System.nanoTime();
      if (!this.stopped && now - this.watchedAt >= 1000000000L) {
         this.watchedAt = now;

         for (LandWorkers.Worker worker : List.copyOf(this.workers)) {
            LandWorkers.Task task = worker.task;
            if (task == null || task != worker.seen || this.isWaitingForOthers(worker)) {
               worker.seen = task;
               worker.seconds = 0;
               worker.waited = 0;
            } else {
               // Only seconds in a row without doing anything count as waiting: one that was long at buildings may well wait for a moment afterwards.
               // A large building can take long on a slow computer, and the game's own threads have a part in loading it.
               boolean waits = worker.getState() != Thread.State.RUNNABLE && (this.source == null || !this.source.isWorkingOutBuilding(worker)) && !this.isHeldUpByWorker(worker);
               worker.waited = waits ? worker.waited + 1 : 0;
               if (++worker.seconds >= MOST_SECONDS_BUSY || worker.waited >= MOST_SECONDS_WAITING) {
                  this.replace(worker, task);
               }
            }
         }
      }
   }

   /** The other one may only be slow: another worker, or the game thread, which can be busy for long while a world loads. */
   private boolean isWaitingForOthers(Thread worker) {
      return this.plants != null && this.plants.isWaiting(worker)
         || this.palette != null && this.palette.isWaiting(worker)
         || this.source != null && this.source.isWaitingForBuilding(worker);
   }

   /** Two that want the same thing at once: one works it out, the other one stands at its lock. If the first one hangs and is replaced, this ends with it. */
   private boolean isHeldUpByWorker(Thread worker) {
      ThreadInfo info = worker.getState() == Thread.State.BLOCKED ? ManagementFactory.getThreadMXBean().getThreadInfo(worker.threadId()) : null;
      return info != null && this.workers.stream().anyMatch(other -> other != worker && other.threadId() == info.getLockOwnerId());
   }

   private void replace(LandWorkers.Worker worker, LandWorkers.Task task) {
      synchronized (worker) {
         if (worker.task != task) {
            return;
         }

         worker.isLost = true;
      }

      this.workers.remove(worker);
      StackTraceElement[] stack = worker.getStackTrace();
      String plant = this.plants == null ? null : this.plants.leave(worker);
      if (this.source != null) {
         this.source.leaveBuilding(worker);
      }

      LandTile tile = task.answer == null ? tile(task.key, task.quick) : task.answer.question().tile();
      Uranium.LOGGER.error(
         "Distant land hangs at {}, {} (level {}) in {}. {}",
         new Object[]{
            tile.x, tile.z, tile.level, plant == null ? "something that is not a plant" : plant,
            plant == null ? "Another thread goes on" : "Another thread goes on, and this plant stays away from distant land"
         }
      );
      Uranium.LOGGER.error("It hangs here: {}", Arrays.stream(stack).limit(24L).map(String::valueOf).collect(Collectors.joining(" < ")));
      if (task.answer != null && task.answer.question().version() == ONLY_GROUND) {
         this.plants.giveUp(tile);
      } else if (this.hung.add(task.key) || plant != null) {
         this.again.add(new LandWorkers.Task(task.key, null, task.quick, task.isWhole, task.planted, task.hung));
      } else if (this.isRepair(task)) {
         this.fail(task.key);
      } else {
         this.deliver(this.nothing(task));
      }

      this.done(task);
      // Without a name nothing can be left out, so it may happen again and again.
      if (plant != null || this.unnamed++ < MOST_UNNAMED) {
         this.start();
      }

      this.wakeAll();
   }

   private LandWorkers.Finished nothing(LandWorkers.Task task) {
      return new LandWorkers.Finished(task.key, LandQuads.none(), this.known.version(), false, false, CalmColors.isOn(), BlendedColors.now(LandView.level(task.key)), Lamps.isOn(), Shading.isOn(), false, false, false, task.planted, task.hung, false, 0, false, false);
   }

   /** trees: the pieces in the picture that are made once more with whole crowns. repairs: these and all others that may be made once more. Both belong to the next wish, and nobody changes them. */
   void view(boolean isThere, long[] trees, LongOpenHashSet repairs) {
      this.hasView = isThere;
      this.trees = trees;
      this.repairs = repairs;
   }

   /** Which repairs of the next wish are in the picture and get their exact buildings, see LandChoice.building. Nobody changes it afterwards. */
   void build(LongOpenHashSet building) {
      this.building = building;
   }

   /** Which pieces of the next wish get the trees of the real chunks before land further away is finished, see LandChoice.exact. Nobody changes it afterwards. */
   void exact(LongOpenHashSet exact) {
      this.exact = exact;
   }

   /** Where no tree is guessed, see UltraTrees. Null without them. */
   void near(UltraTrees.@Nullable Near near) {
      this.near = near;
      LandPlants.keepMore(near != null || UltraTrees.works());
   }

   /** What a piece begins with in the light of Ultra Trees: the real trees that are shown there by now, if it was asked for them or has them already, or if they cost nothing. Otherwise none. */
   private void begin(LandTile tile, long key, boolean mayWait) {
      UltraTrees.Near near = this.near;
      if (near == null) {
         return;
      }

      if (near.isCoarse(key)) {
         tile.withoutTrees = true;
      } else if (near.isNear(key) && (near.real().contains(key) || !near.guessed().contains(key))) {
         tile.isNear = true;
         tile.stands |= near.real().contains(key);
         tile.isAlone = false;
         tile.isForCrowns = false;
         tile.withoutTrees = tile.quick || exactMask(tile, false) == 0 || !mayWait && !tile.stands && !this.plants.hasLists(tile);
      }
   }

   /** This piece can't wait for the lists of its trees. */
   private static void hurry(LandTile tile) {
      if (tile.isNear && tile.stands) {
         // A wider piece with real trees stays in its place for so long.
         return;
      }

      if (tile.isNear) {
         tile.withoutTrees = true;
      } else {
         tile.isAlone = true;
      }
   }

   /** Which lists of trees are exact in all pieces that are begun from now on, see TreeStages. Null without fixed trees. */
   void exactLists(@Nullable ExactLists lists, TreeStages.@Nullable Stage stage, TreeStages.@Nullable Stage next) {
      this.exactLists = new LandWorkers.Exact(lists, stage, next);
   }

   /** Which of its lists are exact, 0 for one that is only guessed or grew alone. */
   private static int exactMask(LandTile tile, boolean isAlone) {
      if (tile.quick || isAlone || tile.withoutTrees || !LandPlants.hasExact(tile.level)) {
         return 0;
      }

      return tile.exactLists == null ? ExactLists.all(tile.level) : tile.exactLists.mask(tile.level, tile.x / 32 >> tile.level, tile.z / 32 >> tile.level);
   }

   /** Which pieces of the next wish stand there with whole crowns. Nobody changes it afterwards. */
   void stand(LongOpenHashSet whole) {
      this.whole = whole;
   }

   /** Whether the trees of a piece that is begun now grow without those of its neighbors, as long as isAgain doesn't say that it is made for them. Its crowns can end at its border then, so it is made again, see LandChoice. */
   static boolean growsAlone(boolean isWhole, boolean isAgain) {
      return !LandChoice.ONCE && !isWhole && !isAgain;
   }

   /** Made only so that its crowns get whole, while other land isn't finished yet. Not by isEarly: a piece that nobody waits for any more keeps that when it leaves the picture. */
   private static boolean isForCrowns(LandTile tile) {
      return tile.isForCrowns && !tile.isAlone && isLong(tile);
   }

   /** A repair that nobody asks for any more, because a zoom, a turn or a jump shows other land. Its lists would keep the threads from what is missing now. The piece that is there stays. */
   private boolean isOver(LandTile tile) {
      return tile.isRepair && !this.repairs.contains(key(tile));
   }

   /** How many pieces were sent off alone (0) or made alone (2), and behind each how many of them had all their lists there. */
   private final AtomicLongArray lonelyPieces = new AtomicLongArray(4);

   private void count(LandTile tile, int step) {
      if (tile.isAlone && isLong(tile) && LandPlants.canShare(tile.level)) {
         this.lonelyPieces.incrementAndGet(step);
         if (this.plants.hasLists(tile)) {
            this.lonelyPieces.incrementAndGet(step + 1);
         }
      }
   }

   private static long key(LandTile tile) {
      return LandView.key(tile.level, tile.x / 32 >> tile.level, tile.z / 32 >> tile.level);
   }

   /** True once all land is there: from then on all pieces take their trees from the shared lists. */
   void settle(boolean isSettled) {
      this.isSettled = isSettled;
   }

   void want(long[] keys, BitSet quick, BitSet planted, BitSet hung, LongList arrived) {
      this.want(0, keys, quick, planted, hung, arrived);
   }

   void want(int first, long[] keys, BitSet quick, BitSet planted, BitSet hung, LongList arrived) {
      this.want(first, 0, keys, quick, planted, hung, arrived);
   }

   /** first: so many of the keys are missing in the picture. aimed: so many of those are what somebody looks at in a zoom. */
   void want(int first, int aimed, long[] keys, BitSet quick, BitSet planted, BitSet hung, LongList arrived) {
      LandWorkers.Wish wish = LandWorkers.Wish.of(first, aimed, keys, quick, planted, hung, this.trees, this.anew(keys));
      wish.arrived.addAll(arrived);
      this.wish = wish;
      LandCard card = this.card;
      if (card != null) {
         card.sort(this::place);
      }

      // What was missing in the picture may be out of it now, and the other way round.
      for (Queue<LandCard.Answer> row : List.of(this.firstAnswers, this.longAnswers, this.treeAnswers)) {
         // Over a copy: line may put it back at the end of the same row, and this would meet it again without end.
         for (LandCard.Answer answer : new ArrayList<>(row)) {
            LandCard.Question question = answer.question();
            LandTile tile = question.tile();
            if ((wish.first.contains(question.key()) != tile.isFirst || tile.isRepair && wish.anew.contains(question.key())) && row.remove(answer)) {
               this.line(answer);
            }
         }
      }

      this.wakeAll();
   }

   /** Which of the repairs under way are in the list for another reason now: the piece was given away and is missing, or it is outdated, or wants its plants. */
   private LongOpenHashSet anew(long[] keys) {
      LongOpenHashSet over = new LongOpenHashSet();

      for (long key : this.repairing) {
         if (!this.repairs.contains(key)) {
            over.add(key);
         }
      }

      LongOpenHashSet anew = new LongOpenHashSet();

      for (int i = 0; !over.isEmpty() && i < keys.length; i++) {
         if (over.contains(keys[i])) {
            anew.add(keys[i]);
         }
      }

      return anew;
   }

   /**
    * A piece that is missing in the picture doesn't wait for the ground of up to 36 lists, some of which a repair may have asked for. Its trees grow alone, and once more when nothing is
    * missing. Otherwise a jump or a turn took many times as long whenever the land from before still counted as settled.
    */
   private boolean lacksLists(LandTile tile) {
      return !LandChoice.ONCE && this.plants != null && isLong(tile) && LandPlants.canShare(tile.level) && !this.plants.hasLists(tile);
   }

   /** The count of those that are asked for, to which this piece belongs. */
   private AtomicInteger asked(LandTile tile) {
      return tile.isFirst ? this.askedFirst : isForCrowns(tile) ? this.askedTrees : this.askedLong;
   }

   private Queue<LandCard.Answer> row(LandTile tile) {
      return tile.isFirst ? this.firstAnswers : isForCrowns(tile) ? this.treeAnswers : this.longAnswers;
   }

   /**
    * Where this belongs now, whatever it was when it was asked for. Whoever calls this has it alone at that moment. A repair that is wanted for another reason is no repair
    * any more: it waits behind nobody, and grows its trees alone, because the ground for its lists may still stand behind everything else.
    */
   private void place(LandCard.Question question) {
      LandTile tile = question.tile();
      if (question.version() == ONLY_GROUND) {
         for (LandTile piece : this.onLists) {
            if (!piece.canWait && (tile.canWait || piece.isFirst && !tile.isFirst) && LandPlants.needs(piece, tile)) {
               tile.canWait = false;
               tile.isFirst |= piece.isFirst;
            }
         }
      } else {
         LandWorkers.Wish wish = this.wish;
         boolean isFirst = wish.first.contains(question.key());
         boolean isAnew = tile.isRepair && (isFirst || wish.anew.contains(question.key()));
         if (isFirst != tile.isFirst || isAnew) {
            AtomicInteger before = this.asked(tile);
            tile.isFirst = isFirst;
            // Begun when nobody saw it. Now it doesn't wait for its buildings either.
            tile.isEarly |= isFirst;
            if (isFirst && this.lacksLists(tile)) {
               hurry(tile);
            }

            if (isAnew) {
               tile.isRepair = false;
               tile.canWait = false;
               // Or it would still stand in the last row, behind all others.
               tile.isForCrowns = false;
               if (tile.isNear) {
                  tile.withoutTrees |= !tile.stands && this.lacksLists(tile);
               } else {
                  tile.isAlone = !tile.stands && !LandChoice.ONCE;
               }
            }

            if (isLong(tile)) {
               before.decrementAndGet();
               this.asked(tile).incrementAndGet();
            }
         }
      }
   }

   /** The answer for a long piece into the row where it belongs now. */
   private void line(LandCard.Answer answer) {
      while (true) {
         LandWorkers.Wish wish = this.wish;
         this.place(answer.question());
         Queue<LandCard.Answer> row = this.row(answer.question().tile());
         row.add(answer);
         // If another wish came just now, want may not have seen it here.
         if (this.wish == wish || !row.remove(answer)) {
            return;
         }
      }
   }

   /** Whether a repair was given up since the last time. The list has gone past its place, so somebody has to look again, or it is missing until something else happens. */
   boolean hasDropped() {
      return this.dropped.getAndSet(false);
   }

   private boolean isRepair(LandWorkers.Task task) {
      return task.answer != null ? task.answer.question().tile().isRepair : !task.isFirst && this.repairs.contains(task.key);
   }

   /** Nothing is handed in: that would be an empty piece in the place of a good one. */
   private void fail(long key) {
      this.failed.add(key);
      this.repairing.remove(key);
      this.taken.remove(key);
   }

   /** For tests: what is known of a piece that doesn't come. */
   String about(long key) {
      int listed = -1;

      for (int i = 0; i < this.wish.keys.length && listed < 0; i++) {
         listed = this.wish.keys[i] == key ? i : -1;
      }

      return "taken " + this.taken.contains(key) + " failed " + this.failed.contains(key) + " repair " + this.repairs.contains(key) + " building " + this.building.contains(key)
         + " exact " + this.exact.contains(key) + " place " + listed + " of " + this.wish.keys.length + " next " + this.wish.others.get() + " asked " + this.askedLong.get() + ", " + this.askedTrees.get();
   }

   private boolean isHopeless(long key) {
      return this.failed.contains(key) && this.repairs.contains(key);
   }

   private void drop(long key) {
      this.repairing.remove(key);
      this.taken.remove(key);
      this.dropped.set(true);
   }

   private void wakeAll() {
      // Only those waiting now. A worker that finds nothing to do queues up again at once, and waking until the queue is empty never ends.
      int waiting = this.idle.size();
      for (Thread thread = waiting-- > 0 ? this.idle.poll() : null; thread != null; thread = waiting-- > 0 ? this.idle.poll() : null) {
         LockSupport.unpark(thread);
      }
   }

   void use(LandCard card) {
      this.card = card;
   }

   void answer(List<LandCard.Answer> answers) {
      for (LandCard.Answer answer : answers) {
         if (isLong(answer.question().tile())) {
            this.line(answer);
         } else {
            this.answers.add(answer);
         }
      }

      this.wakeAll();
   }

   void wake() {
      // The ground that a missing piece waited for can be there by now, and nobody else would wake the threads for it.
      if (this.wish.left() > 0 && (this.canAsk() || this.hasFirst()) || !this.firstAnswers.isEmpty()) {
         this.wakeAll();
      }
   }

   private boolean canAsk() {
      if (this.ready.get() >= 128) {
         return false;
      }

      LandCard card = this.card;
      return card == null || !card.isHelping() || card.hasRoom();
   }

   private boolean canAskLater() {
      LandCard card = this.card;
      return card == null || !card.isHelping() || card.hasRoomLater();
   }

   LandWorkers.Finished poll() {
      LandWorkers.Finished result = this.finished.poll();
      if (result != null) {
         this.ready.decrementAndGet();
         this.wish.arrived.add(result.key);
         this.taken.remove(result.key);
      }

      return result;
   }

   static int share(int threads, int percent) {
      return threads == 0 ? 0 : Math.max(1, threads * percent / 100);
   }

   static int heapThreadCap(int wantedThreads, long usedBytes, long maxBytes) {
      if (wantedThreads > 0 && maxBytes > 0L) {
         long usedPercent = Math.max(0L, usedBytes) * 100L / maxBytes;
         if (usedPercent >= 90L) {
            return 0;
         } else if (usedPercent >= 82L) {
            return 1;
         } else {
            return maxBytes <= 4823449600L ? Math.min(wantedThreads, 6) : wantedThreads;
         }
      } else {
         return wantedThreads;
      }
   }

   static boolean isHeapPressured(long usedBytes, long maxBytes) {
      return maxBytes > 0L && Math.max(0L, usedBytes) * 100L >= maxBytes * 82L;
   }

   void allow(int threads) {
      if (threads != this.allowed) {
         this.allowed = threads;
         this.wakeAll();
      }
   }

   void hurry(boolean urgent) {
      if (urgent != this.urgent) {
         this.urgent = urgent;
         // Also those in the middle of a piece, which can take long.
         this.workers.forEach(this::order);
      }
   }

   private void order(Thread thread) {
      boolean urgent;

      do {
         urgent = this.urgent;
         thread.setPriority(urgent ? Priorities.LAND_IN_A_HURRY : Priorities.LAND);
      } while (urgent != this.urgent);
   }

   int left() {
      return this.wish.left() + this.taken.size();
   }

   private void spend(LandTile tile, int step, long amount) {
      this.spent.addAndGet(4 * (tile.quick ? 4 : Math.min(tile.level, 3)) + step, amount);
   }

   boolean isEveryoneBusy() {
      return this.working.get() >= this.allowed;
   }

   /** What is held up where, and the first pieces of the list: whether they are begun, and whether they are still to come. */
   String state() {
      LandWorkers.Wish wish = this.wish;
      StringBuilder text = new StringBuilder(
         "%d of %d threads work, %d pieces left in the list, %d begun, %d ready, missing in view: %d asked, %d answered, other close ones: %d asked, %d answered, far ones: %d answered, first".formatted(
            this.working.get(), this.allowed, wish.left(), this.taken.size(), this.ready.get(), this.askedFirst.get(), this.firstAnswers.size(), this.askedLong.get(), this.longAnswers.size(), this.answers.size()
         )
      );

      for (int i = 0; i < Math.min(3, wish.keys.length); i++) {
         text.append(i == 0 ? " " : ", ").append("level ").append(LandView.level(wish.keys[i])).append(this.taken.contains(wish.keys[i]) ? " begun" : wish.arrived.contains(wish.keys[i]) ? " there" : i < (i < wish.missing ? wish.next : wish.others).get() ? " passed over" : " waits");
      }

      return text.toString();
   }

   /** One line for each worker: what it has in hand and since when, where it is in the code, and whose lock it waits for. For the log when land stands still, so it may take a moment. */
   List<String> doing() {
      List<String> lines = new ArrayList<>();
      long now = System.nanoTime();

      for (LandWorkers.Worker worker : this.workers) {
         LandWorkers.Task task = worker.task;
         StringBuilder line = new StringBuilder(worker.getName()).append(": ");
         if (task == null) {
            line.append("nothing");
         } else {
            LandTile tile = task.answer == null ? null : task.answer.question().tile();
            boolean isGround = task.answer != null && task.answer.question().version() == ONLY_GROUND;
            line.append(isGround ? tile.isForTrees ? "exact ground for trees" : "ground for trees" : task.quick ? "simple piece" : "piece").append(" of level ").append(LandView.level(task.key));
            line.append(task.isFirst || tile != null && tile.isFirst ? ", missing in view" : "").append(tile != null && tile.isRepair ? ", made once more" : "");
            line.append(task.answer == null ? ", to begin" : task.answer.land() == null ? ", without the graphics card" : ", answered").append(", for ").append((now - worker.begunAt) / 1000000L).append(" ms");
         }

         ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(worker.threadId(), 24);
         if (info != null) {
            line.append(", ").append(info.getThreadState());
            if (info.getLockOwnerName() != null) {
               line.append(" by ").append(info.getLockOwnerName());
            }

            line.append(Arrays.stream(info.getStackTrace()).filter(step -> step.getClassName().startsWith("dev.uranium.")).limit(8L)
               .map(step -> step.getClassName().substring(step.getClassName().lastIndexOf('.') + 1) + "." + step.getMethodName()).collect(Collectors.joining(" < ", " in ", "")));
         }

         lines.add(line.toString());
      }

      return lines;
   }

   String report() {
      StringBuilder text = new StringBuilder(this.allowed + " threads");

      for (int kind = 0; kind <= 4; kind++) {
         long count = this.spent.get(4 * kind + 3);
         float pieces = (float)Math.max(1L, count) * 1000000.0F;
         text.append(
            "; %d: %d x %.3f + %.3f + %.3f ms"
               .formatted(
                  kind,
                  count,
                  (float)this.spent.get(4 * kind) / pieces,
                  (float)this.spent.get(4 * kind + 1) / pieces,
                  (float)this.spent.get(4 * kind + 2) / pieces
               )
         );
      }

      text.append(this.isSettled ? "; settled" : "; not settled");
      text.append("; repairs: %d failed, %d grown alone again".formatted(this.failed.size(), this.aloneAgain.get()));
      if (this.plants != null) {
         text.append(this.plants.report());
         text.append("; sent off alone %d, %d of them with all lists there; made alone %d, %d of them with all lists there".formatted(this.lonelyPieces.get(0), this.lonelyPieces.get(1), this.lonelyPieces.get(2), this.lonelyPieces.get(3)));
      }

      return text.toString();
   }

   void stop() {
      this.stopped = true;

      for (Queue<LandCard.Answer> queue : List.of(this.answers, this.firstAnswers, this.longAnswers, this.treeAnswers)) {
         for (LandCard.Answer answer = queue.poll(); answer != null; answer = queue.poll()) {
            answer.close();
         }
      }

      this.wakeAll();
   }

   /** Not the ground for lists of trees, which isn't quick with fixed trees: nobody counts it, and those that take long wait for it. */
   static boolean isLong(LandTile tile) {
      return !tile.quick && !tile.isForTrees && !LandPrograms.isFar(tile.level);
   }

   private static boolean isLong(long key, boolean quick) {
      return !quick && !LandPrograms.isFar(LandView.level(key));
   }

   private LandWorkers.@Nullable Task take() {
      Thread thread = Thread.currentThread();

      while (!this.stopped) {
         LandWorkers.Task task = this.next();
         if (task == null) {
            this.idle.add(thread);
            task = this.next();
            if (task == null && !this.stopped) {
               LockSupport.park(this);
            }

            this.idle.remove(thread);
         }

         if (task != null) {
            this.order(thread);
            return task;
         }
      }

      return null;
   }

   private LandWorkers.@Nullable Task next() {
      for (int working = this.working.get(); working < this.allowed; working = this.working.get()) {
         if (this.working.compareAndSet(working, working + 1)) {
            boolean mayTakeLong = this.busyLong.get() < Math.max(1, this.allowed - 2);
            LandCard.Answer answer = this.answers.poll();
            LandWorkers.Task task = answer == null ? null : task(answer, false);
            // One thread stays with the others, so that they get done as well while there is always something missing, as in a flight.
            boolean mayTakeFirst = this.allowed == 1 ? this.firstInRow.get() < MOST_FIRST_IN_ROW : this.busyFirst.get() < this.allowed - 1;
            if (task == null && mayTakeFirst) {
               task = this.nextFirst();
            }

            if (task == null && mayTakeLong) {
               answer = this.longAnswers.poll();
               task = answer == null ? this.again.poll() : task(answer, false);
            }

            if (task == null) {
               task = this.nextWish(mayTakeLong && this.askedLong.get() < this.mostLong() && this.askedTrees.get() < 16);
            }

            if (task == null && mayTakeLong) {
               answer = this.treeAnswers.poll();
               task = answer == null ? null : task(answer, false);
            }

            if (task == null && !mayTakeLong && this.hasView && !this.isSettled && this.busyTrees.get() < TREES) {
               answer = this.treeAnswers.poll();
               task = answer != null ? task(answer, true, false) : this.askedTrees.get() < 8 ? this.nextTree() : null;
            }

            if (task == null && !mayTakeFirst) {
               task = this.nextFirst();
            }

            if (task == null) {
               this.working.decrementAndGet();
               return null;
            }

            if (task.isFirst) {
               this.busyFirst.incrementAndGet();
               this.firstInRow.incrementAndGet();
            } else {
               this.firstInRow.set(0);
               if (task.isExtra) {
                  this.busyTrees.incrementAndGet();
               } else if (task.isLong()) {
                  this.busyLong.incrementAndGet();
               }
            }

            return task;
         }
      }

      return null;
   }

   private static LandWorkers.Task task(LandCard.Answer answer, boolean isFirst) {
      return task(answer, false, isFirst);
   }

   private static LandWorkers.Task task(LandCard.Answer answer, boolean isExtra, boolean isFirst) {
      LandTile tile = answer.question().tile();
      return new LandWorkers.Task(answer.question().key(), answer, tile.quick || tile.isForTrees, false, tile.planted, tile.hung, isExtra, isFirst);
   }

   private LandWorkers.@Nullable Task nextTree() {
      LandWorkers.Wish wish = this.wish;

      while (this.canAsk() && this.canAskLater()) {
         int at = wish.nextTree.getAndIncrement();
         if (at >= wish.trees.length) {
            return null;
         }

         long key = wish.trees[at];
         if (!this.isHopeless(key) && this.taken.add(key)) {
            if (this.wish == wish && !wish.arrived.contains(key)) {
               // Plants stand only close by, where they are asked for with the list itself.
               int listed = wish.keys.length - 1;

               while (listed >= 0 && wish.keys[listed] != key) {
                  listed--;
               }

               return new LandWorkers.Task(key, null, false, false, listed >= 0 && wish.planted.get(listed), listed >= 0 && wish.hung.get(listed), true, false);
            }

            this.taken.remove(key);
         }
      }

      return null;
   }

   /** Whether something is missing in the picture that nobody has begun and that may be begun now. */
   private boolean hasFirst() {
      LandWorkers.Wish wish = this.wish;
      int at = wish.next.get();
      return at < wish.missing && (isLong(wish.keys[at], wish.quick.get(at)) ? this.ready.get() < MOST_READY && this.askedFirst.get() < MOST_FIRST : this.canAsk());
   }

   /** Whether something is missing in the picture that waits for a thread. Asked between two buildings, so it takes no lock. */
   private boolean isMissing() {
      LandWorkers.Wish wish = this.wish;
      return wish.next.get() < wish.missing || !this.firstAnswers.isEmpty();
   }

   /** What is missing in the picture: first what the card has answered, then what nobody has begun. */
   private LandWorkers.@Nullable Task nextFirst() {
      LandWorkers.Task aimed = this.nextAimed();
      if (aimed != null) {
         return aimed;
      }

      for (LandCard.Answer answer : this.firstAnswers) {
         // The ground for its trees can still be on its way. Then others go on instead of asking for it again and again.
         if ((this.plants == null || !this.plants.isWaiting(answer.question().tile())) && this.firstAnswers.remove(answer)) {
            return task(answer, true);
         }
      }

      while (this.hasFirst()) {
         LandWorkers.Wish wish = this.wish;
         int at = wish.next.getAndIncrement();
         LandWorkers.Task task = at < wish.missing ? this.begun(wish, at, true) : null;
         if (task != null) {
            return task;
         }
      }

      return null;
   }

   /** What somebody looks at in a zoom, in its order. In the usual one it waits behind all answers that came before. */
   private LandWorkers.@Nullable Task nextAimed() {
      LandWorkers.Wish wish = this.wish;

      while (!wish.aimed.isEmpty()) {
         LandCard.Answer best = null;
         int place = Integer.MAX_VALUE;

         for (LandCard.Answer answer : this.firstAnswers) {
            int here = wish.aimed.get(answer.question().key());
            if (here < place && (this.plants == null || !this.plants.isWaiting(answer.question().tile()))) {
               best = answer;
               place = here;
            }
         }

         if (best == null) {
            break;
         }

         if (this.firstAnswers.remove(best)) {
            return task(best, true);
         }
      }

      while (this.wish.next.get() < this.wish.aimed.size() && this.hasFirst()) {
         LandWorkers.Wish now = this.wish;
         int at = now.next.getAndIncrement();
         LandWorkers.Task task = at < now.missing ? this.begun(now, at, true) : null;
         if (task != null) {
            return task;
         }
      }

      return null;
   }

   private LandWorkers.@Nullable Task nextWish(boolean mayTakeLong) {
      for (LandWorkers.Wish wish = this.wish; wish.others.get() < wish.keys.length && this.canAsk(); wish = this.wish) {
         // The others only begin when all that is missing in the picture has begun, or as much of it as may be under way at once.
         if (wish.next.get() < wish.missing && this.askedFirst.get() < MOST_FIRST) {
            return null;
         }

         int first = wish.others.get();
         if (!mayTakeLong && first < wish.keys.length && isLong(wish.keys[first], wish.quick.get(first))) {
            return null;
         }

         // Repairs come last, so nothing else waits behind this one.
         if (first < wish.keys.length && !this.canAskLater() && this.repairs.contains(wish.keys[first]) && !this.building.contains(wish.keys[first]) && !this.exact.contains(wish.keys[first])) {
            return null;
         }

         int at = wish.others.getAndIncrement();
         LandWorkers.Task task = at < wish.keys.length ? this.begun(wish, at, false) : null;
         if (task != null) {
            return task;
         }
      }

      return null;
   }

   /**
    * The answers for so many pieces may be under way at once. Each batch of the card is only free again when all its pieces are made, and pieces that wait for the ground of lists hold it. As long as
    * land is missing, 16 are too few at 30 frames a second, where an answer takes 100 ms and most threads have nothing to do.
    */
   private int mostLong() {
      return DistantLand.isAwaited() || !this.isSettled && this.hasIdleThreads() ? MOST_LONG_ALONE : MOST_LONG;
   }

   private boolean hasIdleThreads() {
      return this.allowed > 2 && 2 * this.working.get() <= this.allowed;
   }

   /**
    * A simple piece costs a thread a third of a finished one, but the graphics card as much, and it goes through both once more later. So where the threads wait for the card, as at few frames a
    * second or in tall worlds, it is finished with what the card has just said, and never shows guessed trees. Half of the threads stay free. The card doesn't know the ground that
    * buildings shape around a simple piece, so there it stays simple, and nobody can take that for a mistake of the card.
    */
   private LandTile finishedAtOnce(LandTile simple) {
      if (!simple.quick || !this.hasIdleThreads()) {
         return simple;
      }

      LandTile tile = new LandTile(simple.level, simple.x / 32 >> simple.level, simple.z / 32 >> simple.level);
      // Also one beside the piece: it shapes the ground here.
      if (this.source.hasBuildings(tile) || this.source.houses(tile).length > 0) {
         return simple;
      }

      tile.planted = simple.planted;
      tile.hung = simple.hung;
      tile.exactLists = simple.exactLists;
      tile.isFirst = simple.isFirst;
      tile.isEarly = tile.isPatient = true;
      tile.isNear = simple.isNear;
      tile.withoutTrees = simple.withoutTrees;
      tile.isAlone = !tile.isNear;
      return tile;
   }

   /** Null if this piece is under way already or there. */
   private LandWorkers.@Nullable Task begun(LandWorkers.Wish wish, int at, boolean isFirst) {
      if (!this.isHopeless(wish.keys[at]) && this.taken.add(wish.keys[at])) {
         if (this.wish == wish && !wish.arrived.contains(wish.keys[at])) {
            return new LandWorkers.Task(wish.keys[at], null, wish.quick.get(at), this.isSettled, wish.planted.get(at), wish.hung.get(at), false, isFirst);
         }

         this.taken.remove(wish.keys[at]);
      }

      return null;
   }

   private void done(LandWorkers.Task task) {
      this.working.decrementAndGet();
      if (task.isFirst) {
         this.busyFirst.decrementAndGet();
      } else if (task.isExtra) {
         this.busyTrees.decrementAndGet();
      } else if (task.isLong()) {
         this.busyLong.decrementAndGet();
      }
   }

   private void work(LandWorkers.Worker worker) {
      LandColors colors = this.palette == null ? null : this.palette.forOneThread();

      for (LandWorkers.Task task = this.take(); task != null; task = this.take()) {
         LandHeap.letClear();
         worker.begunAt = System.nanoTime();
         worker.task = task;

         try {
            this.work(task, colors);
         } catch (RuntimeException | LinkageError | StackOverflowError | OutOfMemoryError e) {
            this.complain(tile(task.key, false), e);
            if (this.isRepair(task)) {
               this.fail(task.key);
            } else {
               this.deliver(this.nothing(task));
            }
         } finally {
            synchronized (worker) {
               worker.task = null;
               if (!worker.isLost) {
                  this.done(task);
               }
            }
         }

         if (worker.isLost) {
            // It came back after all, but another one has its place.
            return;
         }
      }
   }

   private void work(LandWorkers.Task task, LandColors colors) {
      if (task.answer != null && this.isOver(task.answer.question().tile())) {
         LandTile tile = task.answer.question().tile();
         if (isLong(tile)) {
            this.asked(tile).decrementAndGet();
            this.onLists.remove(tile);
         }

         task.answer.close();
         this.drop(task.key);
      } else if (task.isExtra && task.answer == null && !this.hasView) {
         this.taken.remove(task.key);
      } else if (task.answer == null) {
         this.begin(task.key, task.quick, task.isWhole, task.planted, task.hung, task.isFirst, colors);
      } else if (task.isLong() && !this.stopped && this.plants.isWaiting(task.answer.question().tile())) {
         // The ground beside it is still with the graphics card or another worker. Until then something else can be done.
         boolean isAlone = this.firstAnswers.peek() == null && this.row(task.answer.question().tile()).peek() == null;
         this.line(task.answer);
         if (isAlone) {
            LockSupport.parkNanos(this, 100000L);
         }
      } else {
         try (LandCard.Answer answer = task.answer) {
            LandCard.Question question = answer.question();
            if (task.isLong()) {
               this.asked(question.tile()).decrementAndGet();
               this.onLists.remove(question.tile());
            }

            if (question.version() == ONLY_GROUND) {
               this.findGround(question.tile(), answer.land());
               return;
            }

            LandTile tile = answer.land() == null ? question.tile() : this.finishedAtOnce(question.tile());
            this.finish(question.key(), this.make(tile, answer.land(), question.known()), question.version(), tile.isAlone, colors);
         }
      }
   }

   private LandTile tile(long key, boolean quick) {
      LandTile tile = new LandTile(LandView.level(key), LandView.tileX(key), LandView.tileZ(key), quick);
      tile.setOpen(this.isOpen);
      tile.exactLists = tile.level <= 1 ? this.exactLists.of(key, this.near != null) : null;
      return tile;
   }

   void heights(int minY, int height) {
      this.minY = minY;
      this.height = height;
   }

   private void begin(long key, boolean quick, boolean isWhole, boolean planted, boolean hung, boolean isFirst, LandColors colors) {
      // Up to five seconds of buildings, so never with a piece in hand that is missing in the picture, and only by those that may take long: the others stay free for such pieces.
      if (isWhole && !isFirst && isLong(key, quick) && this.source != null) {
         this.source.finishBuildings(() -> this.stopped || this.isMissing());
      }

      long version = this.known.version();
      LandTile tile = tile(key, false);
      int known = this.known.show(tile);
      tile.planted = planted;
      tile.hung = hung;
      // Only the ground from the seed says where a high plant ends, see LandTile.show.
      boolean hasCanes = this.source != null && this.plants != null && tile.hasSeenBamboo();
      // Shapes of explored land without the seed: servers and flat worlds, and pieces seen whole that grow nothing from the seed. Only what the shapes need.
      boolean alone = this.height > 0
         && known == 1156
         && (tile.hasVisitedShapes() || tile.hasRings() || tile.hasGaps() || tile.hasWideRoof())
         && (this.source == null || this.plants == null || !planted && !hung && !hasCanes && !this.source.hasBuildings(tile));
      if (alone) {
         tile.showAlone(this.source, this.known, this.minY, this.height);
         this.finish(key, tile, version, false, colors);
      } else if (this.source != null && this.plants != null && (known != 1156 || planted || hung || hasCanes || tile.needsBlocks() || this.source.hasBuildings(tile))) {
         LandCard card = this.card;
         if (card != null && card.isHelping()) {
            tile = tile(key, quick);
            tile.planted = planted;
            tile.hung = hung;
            // What stands there with whole crowns stays until the new one has whole ones too, whatever that is made for.
            tile.stands = !isFirst && this.whole.contains(key);
            boolean isForBuilding = !isFirst && this.building.contains(key);
            boolean isExact = LandChoice.ONCE || !isFirst && this.exact.contains(key);
            // One that is made for its building doesn't wait for lists as well, unless its crowns are whole already. With fixed trees it keeps the trees that it has, or they would be cut again.
            tile.isAlone = !tile.stands && !isExact && !(isForBuilding && tile.exactLists != null) && growsAlone(isWhole, this.hasView && this.wish.lonely.contains(key)) || isFirst && this.lacksLists(tile);
            tile.isForCrowns = !isWhole && !tile.isAlone && !tile.stands && !isForBuilding && !isExact;
            this.begin(tile, key, isExact || isForBuilding);
            if (this.isStored(tile, key, version)) {
               return;
            }

            this.count(tile, 0);
            // Early: it doesn't wait for its buildings. If one isn't worked out yet, the piece awaits it and is made once more when nothing is missing any more.
            tile.isEarly = (!isWhole || isFirst) && !isForBuilding;
            tile.isRepair = !isFirst && this.repairs.contains(key);
            tile.canWait = tile.isRepair && !isForBuilding && !isExact;
            // Who isn't patient works the ground for a list out by itself if it got lost, instead of growing alone.
            tile.isPatient = !tile.stands && !isExact && !tile.isNear;
            tile.keepsOld = isExact || tile.isNear;
            tile.isFirst = isFirst;
            if (tile.isRepair) {
               this.repairing.add(key);
            }

            float[] houses = this.source.houses(tile);
            if (isLong(key, quick)) {
               // Its trees come from lists that others share, so the ground of those comes first.
               for (LandTile next : this.plants.missing(tile)) {
                  long place = LandView.key(next.level, next.x / 32 >> next.level, next.z / 32 >> next.level);
                  next.canWait = tile.canWait;
                  next.isFirst = isFirst;
                  card.ask(place, next, ONLY_GROUND, 0, this.source.houses(next));
               }

               // Not before: if anything above fails, no answer comes that would count it back.
               this.asked(tile).incrementAndGet();
               this.onLists.add(tile);
            }

            card.ask(key, tile, version, known, houses);
         } else {
            tile = tile(key, false);
            tile.planted = planted;
            tile.hung = hung;
            tile.isEarly = (!isWhole || isFirst) && !this.building.contains(key);
            tile.stands = !isFirst && this.whole.contains(key);
            tile.isAlone = !tile.stands && (isFirst || !this.exact.contains(key)) && growsAlone(isWhole, this.hasView && this.wish.lonely.contains(key));
            this.begin(tile, key, !isFirst && (this.exact.contains(key) || this.building.contains(key)));
            if (this.isStored(tile, key, version)) {
               return;
            }

            this.count(tile, 0);
            tile.isRepair = !isFirst && this.repairs.contains(key);
            this.finish(key, this.make(tile, null, known), version, tile.isAlone, colors);
         }
      } else {
         this.finish(key, tile, version, false, colors);
      }
   }

   private void findGround(LandTile tile, @Nullable CardLand land) {
      long start = System.nanoTime();

      try {
         if (land != null && this.isRight(tile, land)) {
            this.source.fill(tile, land);
            this.plants.keep(tile);
         }
      } catch (RuntimeException | LinkageError | StackOverflowError e) {
         this.complain(tile, e);
      } finally {
         this.plants.giveUp(tile);
      }

      this.spend(tile, 0, System.nanoTime() - start);
   }

   private LandTile make(LandTile tile, @Nullable CardLand land, int known) {
      try {
         boolean right = land != null && this.isRight(tile, land);
         if (!right && tile.quick) {
            LandTile simple = tile;
            tile = new LandTile(tile.level, tile.x / 32 >> tile.level, tile.z / 32 >> tile.level);
            tile.exactLists = simple.exactLists;
            tile.isEarly = true;
            tile.isAlone = simple.isAlone;
            tile.isNear = simple.isNear;
            tile.withoutTrees = simple.withoutTrees;
         }

         long start = System.nanoTime();
         if (right && tile.isFirst && !LandChoice.ONCE && this.plants.lacksBuildings(tile)) {
            // Missing in the picture: rather with trees of its own now, and once more with those of the lists when nothing is missing any more.
            hurry(tile);
         }

         // Without the graphics card nobody else brings the ground for the lists of trees.
         tile.isPatient &= right;
         tile.keepsOld = right && (tile.stands || tile.keepsOld);
         this.count(tile, 2);
         LandTile place = tile;
         this.plants.prepare(tile, this.source, () -> this.isOver(place));
         if (tile.isDropped) {
            return tile;
         }

         if (tile.isRepair && tile.isAlone && LandPlants.canShare(tile.level)) {
            this.aloneAgain.incrementAndGet();
         }

         this.source.fill(tile, right ? land : null);
         long filled = System.nanoTime();
         this.plants.grow(tile);
         tile.isGrown = true;
         this.spend(tile, 0, filled - start);
         this.spend(tile, 1, System.nanoTime() - filled);
      } catch (RuntimeException | LinkageError | StackOverflowError e) {
         this.complain(tile, e);
         if (tile.isRepair) {
            this.failed.add(key(tile));
            tile.isDropped = true;
            return tile;
         }

         if (this.source != null) {
            this.source.mend(tile);
         }
      }

      if (known > 0) {
         tile.show(this.known);
      }

      return tile;
   }

   /** canBeWhole: made alone, although there is a way to let its trees fit to those of its neighbors. */
   private void finish(long key, LandTile tile, long version, boolean canBeWhole, LandColors colors) {
      if (tile.isDropped) {
         this.drop(key);
      } else if (!this.stopped) {
         long start = System.nanoTime();
         this.shade(tile);
         LandQuads quads = LandMesher.mesh(tile, colors);
         if (tile.mended != null || this.palette.hasMended()) {
            this.tellBlack(tile, quads);
         }

         int mask = exactMask(tile, canBeWhole);
         boolean isLonely = (canBeWhole || LandPlants.hasExact(tile.level) && mask != ExactLists.all(tile.level)) && !tile.quick && tile.hasTrees() && LandPlants.canShare(tile.level);
         boolean isAlone = tile.awaitsBuildings || isLonely;
         boolean isWithout = tile.withoutTrees || tile.isNear && !tile.quick && mask != ExactLists.all(tile.level);
         // Also one that grew alone without a crown that could be cut, or without any tree: the real chunks may have others there.
         boolean isGuessed = tile.isGrown && !tile.withoutTrees && !tile.isNear && (tile.quick || !LandPlants.hasExact(tile.level) || mask != ExactLists.all(tile.level));
         LandWorkers.Finished finished = new LandWorkers.Finished(key, quads, version, tile.quick, tile.byCard, tile.calm, BlendedColors.madeWith(tile), tile.lit, tile.shaded, isAlone, isLonely, tile.awaitsBuildings, tile.planted, tile.hasHung, tile.isBare, mask, isWithout, isGuessed);
         PieceStore store = this.store;
         // A tile that something went wrong with never got its plants.
         if (store != null && tile.isGrown && tile.mended == null) {
            store.write(finished, canBeWhole, mask);
         }

         this.deliver(finished);
         this.spend(tile, 2, System.nanoTime() - start);
         this.spend(tile, 3, 1L);
      }
   }

   private void shade(LandTile tile) {
      if (this.source != null) {
         try {
            this.source.shade(tile);
         } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // Without a picture it is only as bright as without Distant Shading.
            this.complain(tile, e);
         }
      }
   }

   private void deliver(LandWorkers.Finished finished) {
      this.repairing.remove(finished.key());
      this.failed.remove(finished.key());
      if (Thread.currentThread() instanceof LandWorkers.Worker worker) {
         synchronized (worker) {
            if (!worker.isLost) {
               this.ready.incrementAndGet();
               this.finished.add(finished);
            }
         }
      } else {
         this.ready.incrementAndGet();
         this.finished.add(finished);
      }
   }

   private final class Worker extends Thread {
      private volatile LandWorkers.@Nullable Task task;
      private volatile boolean isLost;
      /** Only for watch: what it was doing a second ago, and for how many seconds. */
      private LandWorkers.@Nullable Task seen;
      private int seconds;
      private int waited;
      private volatile long begunAt;

      Worker(int number) {
         super("Uranium distant land " + number);
         this.setDaemon(true);
         this.setPriority(Priorities.LAND);
      }

      @Override
      public void run() {
         LandWorkers.this.work(this);
      }
   }

   private boolean isRight(LandTile place, CardLand land) {
      int kind = Math.min(place.level, 3);
      if (this.tested.get(kind) == 0) {
         // The others wait for the verdict once: what they took from a card that turns out to be wrong would stay.
         synchronized (this.tested) {
            if (this.tested.get(kind) == 0) {
               boolean decided = true;
               try {
                  decided = this.decide(place, land, this.doubts.get(kind));
               } finally {
                  if (decided) {
                     this.tested.set(kind, 1);
                  }
               }

               if (!decided) {
                  return false;
               }
            }
         }
      }

      return this.card.isHelping();
   }

   /**
    * One piece that differs can have a reason of its own at its place. Then two more from elsewhere are looked at, the next ones of this kind that come from the card, and it is given
    * up if one of them differs, too. False: not decided yet, and until then the processor makes these pieces.
    */
   private boolean decide(LandTile place, CardLand land, List<Place> doubts) {
      Place here = new Place(place.level, place.x, place.z);
      if (doubts.stream().anyMatch(here::isNear)) {
         return false;
      }

      int wrong = this.wrongHeights(place, land);
      if (wrong * 100 <= 4624) {
         // The first one is right, or both that were looked at after a wrong one.
         if (doubts.size() != 1) {
            return true;
         }
      } else {
         String what = wrong + " heights of a piece of level " + place.level + " are wrong (" + (place.quick ? "quick" : "finished") + ", at " + place.x + ", " + place.z + ")";
         if (!doubts.isEmpty()) {
            this.card.giveUp(LandCard.Why.WRONG, what + ", and so was one at " + doubts.getFirst().x + ", " + doubts.getFirst().z);
            return true;
         }

         Uranium.LOGGER.info("Distant land from the graphics card is looked at twice more: {}", what);
      }

      doubts.add(here);
      return false;
   }

   private int wrongHeights(LandTile place, CardLand land) {
      LandTile ours = new LandTile(place.level, place.x / 32 >> place.level, place.z / 32 >> place.level, place.quick);
      LandTile theirs = new LandTile(place.level, place.x / 32 >> place.level, place.z / 32 >> place.level, place.quick);
      this.source.fillBare(ours, null);
      this.source.fillBare(theirs, land);
      int wrong = 0;

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            wrong += Math.abs(ours.ground(x, z) - theirs.ground(x, z)) > 2 ? 1 : 0;
         }
      }

      return wrong;
   }

   /** Land that would have been black, once for each world: what a report needs to find out why. Only after something went wrong. */
   private void tellBlack(LandTile tile, LandQuads quads) {
      for (int i = quads.start(LandQuads.UP); i < quads.start(LandQuads.UP + 1); i++) {
         int bits = (int)(quads.quad(i) >>> 32);
         int color = bits >>> 15 & 0xFFFF;
         BlockState block = tile.mended != null ? tile.mended : this.palette.mended(color);
         if (block != null) {
            if (!this.toldBlack.getAndSet(true)) {
               int light = LandQuads.light(quads.quad(i));
               Uranium.LOGGER.warn(
                  "Distant land would be black at {}, {} (level {}): {}, {}, light {} from the sky and {} from blocks, worked out by {}. {}",
                  new Object[]{
                     tile.x, tile.z, tile.level, block, BlockPalette.name(color), LandLight.sky(light), LandLight.block(light),
                     tile.byCard ? "the graphics card" : "the processor",
                     tile.mended != null ? "Its block was not known, this one is a guess" : "It gets the color it has on maps"
                  }
               );
            }

            return;
         }
      }
   }

   private void complain(LandTile tile, Throwable e) {
      if (!this.stopped && !this.complained.getAndSet(true)) {
         Uranium.LOGGER.error("Could not work out distant land at {}, {} (level {}). What is missing there stays empty or is a guess", new Object[]{tile.x, tile.z, tile.level, e});
      }
   }

   private record Place(int level, int x, int z) {
      /** Less than four pieces away: the same ravine or hill could be the reason in both. */
      boolean isNear(Place other) {
         int far = 128 << Math.max(this.level, other.level);
         return Math.abs(this.x - other.x) < far && Math.abs(this.z - other.z) < far;
      }
   }

   private record Exact(@Nullable ExactLists lists, TreeStages.@Nullable Stage stage, TreeStages.@Nullable Stage next) {
      /** What only the next stage has takes the lists of that one already. */
      @Nullable ExactLists of(long key, boolean isUltra) {
         if (isUltra && this.stage != null && !this.stage.redraw.contains(key)) {
            // It is shown at once, and the trees of the stage aren't in the picture yet. If it needs them it joins the stage.
            return this.stage.before;
         }

         return this.next != null && this.next.redraw.contains(key) && (this.stage == null || !this.stage.redraw.contains(key)) ? this.next.lists : this.lists;
      }
   }

   record Finished(long key, LandQuads quads, long version, boolean quick, boolean byCard, boolean calm, int blend, boolean lit, boolean shaded, boolean isAlone, boolean isLonely, boolean lacksBuilding, boolean planted, boolean hung, boolean isBare, int exactMask, boolean withoutTrees, boolean isGuessed) {
   }

   /** isExtra: by one of the threads that never take long pieces otherwise. isFirst: it was missing in the picture when a worker took it. */
   private record Task(long key, LandCard.@Nullable Answer answer, boolean quick, boolean isWhole, boolean planted, boolean hung, boolean isExtra, boolean isFirst) {
      Task(long key, LandCard.@Nullable Answer answer, boolean quick, boolean isWhole, boolean planted, boolean hung) {
         this(key, answer, quick, isWhole, planted, hung, false, false);
      }

      boolean isLong() {
         return LandWorkers.isLong(this.key, this.quick);
      }
   }

   /**
    * missing: so many of the keys, from the first on, are missing in the picture. next goes through those and others through the rest. anew: repairs under way that are wanted
    * for another reason now.
    */
   private record Wish(
      int missing, Long2IntOpenHashMap aimed, LongOpenHashSet first, long[] keys, BitSet quick, BitSet planted, BitSet hung, long[] trees, LongOpenHashSet lonely, LongOpenHashSet anew,
      AtomicInteger next, AtomicInteger others, AtomicInteger nextTree, Set<Long> arrived
   ) {
      static LandWorkers.Wish of(int missing, int aimed, long[] keys, BitSet quick, BitSet planted, BitSet hung, long[] trees, LongOpenHashSet anew) {
         Long2IntOpenHashMap places = new Long2IntOpenHashMap();
         places.defaultReturnValue(Integer.MAX_VALUE);

         for (int i = 0; i < aimed; i++) {
            places.put(keys[i], i);
         }

         return new LandWorkers.Wish(
            missing, places, new LongOpenHashSet(keys, 0, missing), keys, quick, planted, hung, trees, new LongOpenHashSet(trees), anew, new AtomicInteger(), new AtomicInteger(missing),
            new AtomicInteger(), ConcurrentHashMap.newKeySet()
         );
      }

      int left() {
         return Math.max(0, this.missing - this.next.get()) + Math.max(0, this.keys.length - this.others.get());
      }
   }
}
