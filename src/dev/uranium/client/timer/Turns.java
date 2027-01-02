package dev.uranium.client.timer;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.sun.management.OperatingSystemMXBean;
import dev.uranium.Uranium;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.entity.CampfireFood;
import dev.uranium.client.entity.SignLetters;
import dev.uranium.client.entity.SignSides;
import dev.uranium.client.hud.KeptText;
import dev.uranium.client.hud.SteadyLines;
import dev.uranium.client.hud.TextRate;
import dev.uranium.client.particle.StillLight;
import dev.uranium.client.sky.SkyBehindLand;
import dev.uranium.client.sky.VeilArea;
import dev.uranium.client.terrain.NarrowSight;
import dev.uranium.client.terrain.SeenBoxes;
import dev.uranium.client.vertex.CardCorners;
import dev.uranium.client.vertex.LateModels;
import dev.uranium.client.vertex.WholeModel;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Modules;
import java.io.IOException;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/**
 * Switches parts on and off while the game runs and writes down every frame, with -Duranium.turns=part:seconds. Several parts take
 * turns with a comma between them, a plus switches parts together: a,b+c:5. Each gets the turns off, on, on, off, and while one has its turns all
 * others are off. Without the property nothing of this is loaded, its mixins aren't there either.
 */
public final class Turns {
   /** Switches nothing. What comes out for it is chance. */
   private static final String NOTHING = "nothing";
   private static final Map<String, Switch> SWITCHES = new LinkedHashMap<>();
   private static final boolean[] ORDER = new boolean[]{false, true, true, false};
   private static final int FRAMES = 4;
   /** Of one frame: its start, the wait for the window, the end of this wait, its end. */
   private static final int MARKS = 4;
   private static final int ALL_MARKS = (1 << MARKS) - 1;
   private static final int COLUMNS = 8;
   private static final int ROWS = 16384;
   private static final long BETWEEN_LOOKS = 50_000_000L;
   private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
   private static final long[][] WAITING = new long[FRAMES][COLUMNS];
   private static final int[] MARKED = new int[FRAMES];
   private static final List<List<String>> GROUPS = new ArrayList<>();
   private static @Nullable ExecutorService writer;
   private static @Nullable Path file;
   private static @Nullable GpuQueryPool pool;
   private static double period;
   private static int unusedBits;
   private static long nanosEach;
   private static boolean begun;
   private static boolean broken;
   private static long start;
   private static long lastFrame;
   private static long lastThread;
   private static long lastLook;
   private static long process;
   private static long turnEnds;
   private static int turn = -1;
   private static int ticks;
   private static int slot;
   private static long[] rows = new long[ROWS * COLUMNS];
   private static int rowCount;

   static {
      SWITCHES.put("distant.dense_list", DistantLand::useDenseList);
      SWITCHES.put("distant.hangings", DistantLand::showHangings);
      SWITCHES.put("distant.hide_edge", DistantLand::hideEdge);
      SWITCHES.put("distant.hide_finer", DistantLand::hideFiner);
      SWITCHES.put("distant.hide_sooner", DistantLand::hideSooner);
      SWITCHES.put("entities.card_corners", CardCorners::use);
      SWITCHES.put("entities.single_corners", CardCorners::useSingle);
      SWITCHES.put("entities.early_poses", LateModels::useEarlyPoses);
      SWITCHES.put("entities.kept_turns", LateModels::useKeptTurns);
      SWITCHES.put("entities.flat_poses", LateModels::useFlatPoses);
      SWITCHES.put("entities.whole_models", WholeModel::use);
      SWITCHES.put("particles.kept_light", StillLight::use);
      SWITCHES.put("sky.behind_land", SkyBehindLand::use);
      SWITCHES.put("sky.small_veil", VeilArea::use);
      SWITCHES.put("terrain.campfire_food", CampfireFood::use);
      SWITCHES.put("terrain.seen_boxes", SeenBoxes::use);
      SWITCHES.put("terrain.narrow_sight", NarrowSight::use);
      SWITCHES.put("terrain.sign_letters", SignLetters::use);
      SWITCHES.put("terrain.sign_sides", SignSides::use);
      SWITCHES.put("view.debug_text", on -> {
         KeptText.use(on);
         SteadyLines.use(on);
      });
      SWITCHES.put("view.debug_rate", TextRate::use);
      SWITCHES.put(NOTHING, on -> {
      });
   }

   private Turns() {
   }

   /** The parts that can be switched while the game runs. */
   public static List<String> parts() {
      return List.copyOf(SWITCHES.keySet());
   }

   /** Only between two frames, on the render thread. */
   public static void turn(String part, boolean on) {
      SWITCHES.get(part).turn(on);
   }

   public static void tick() {
      ticks++;
   }

   /** The frame's commands are on their way and nothing of the next one has begun: here and nowhere else a part may change. */
   public static void betweenFrames() {
      if (!broken) {
         try {
            if (!begun) {
               begun = true;
               begin();
            }

            next(Minecraft.getInstance());
         } catch (IOException | RuntimeException e) {
            broken = true;
            Uranium.LOGGER.error("uranium.turns can't go on", e);
         }
      }
   }

   private static void begin() throws IOException {
      String wish = Modules.TURNS;
      int colon = wish.lastIndexOf(':');
      double seconds = colon < 0 ? 5.0 : Double.parseDouble(wish.substring(colon + 1));
      if (!(seconds >= 0.5)) {
         throw new IllegalArgumentException("a turn takes half a second at least");
      }

      nanosEach = (long)(seconds * 1.0E9);

      for (String group : (colon < 0 ? wish : wish.substring(0, colon)).split(",")) {
         List<String> parts = List.of(group.split("\\+"));

         for (String part : parts) {
            if (!SWITCHES.containsKey(part)) {
               throw new IllegalArgumentException(part + " can't be switched while the game runs, only " + String.join(", ", SWITCHES.keySet()));
            }

            if (!part.equals(NOTHING) && !UraniumMixinPlugin.states().isOn(part)) {
               throw new IllegalArgumentException(part + " is off (" + UraniumMixinPlugin.states().get(part).reason() + "), so there is nothing to switch");
            }
         }

         GROUPS.add(parts);
      }

      DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
      int bits = PassTimers.validBits();
      if (bits > 0 && info.timestampPeriod() > 0.0F) {
         pool = RenderSystem.getDevice().createTimestampQueryPool(FRAMES * MARKS);
         period = info.timestampPeriod();
         unusedBits = 64 - bits;
      }

      Path folder = Minecraft.getInstance().gameDirectory.toPath().resolve("uranium-turns");
      Files.createDirectories(folder);
      file = folder.resolve(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss")) + ".csv");
      start = lastFrame = System.nanoTime();
      StringBuilder head = new StringBuilder("# started ").append(System.currentTimeMillis()).append(" ms, a turn takes ").append(seconds).append(" s, card ")
         .append(PassTimers.line(info.name())).append(pool == null ? ", no clock on the card" : "").append('\n');

      for (int i = 0; i < GROUPS.size(); i++) {
         head.append("# part ").append(i).append(' ').append(String.join("+", GROUPS.get(i))).append('\n');
      }

      Files.writeString(file, head.append("at_us,frame_us,card_us,thread_us,game_cpu_ms,turn,part,on,tick\n"), StandardCharsets.UTF_8);
      writer = Executors.newSingleThreadExecutor(work -> {
         Thread thread = new Thread(work, "Uranium turns");
         thread.setDaemon(true);
         return thread;
      });
      GROUPS.forEach(parts -> parts.forEach(part -> turn(part, false)));
      Uranium.LOGGER.info("uranium.turns: {} every {} s, into {}", wish, seconds, "uranium-turns/" + file.getFileName());
   }

   private static void next(Minecraft game) {
      long now = System.nanoTime();
      long thread = THREADS.getCurrentThreadCpuTime();
      if (now - lastLook > BETWEEN_LOOKS) {
         lastLook = now;
         // It counts in steps of 10 ms, so it is only worth something for a whole turn.
         process = ((OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime();
      }

      if (turn >= 0) {
         long[] frame = WAITING[slot];
         frame[0] = now - start;
         frame[1] = now - lastFrame;
         frame[2] = -1L;
         frame[3] = thread - lastThread;
         frame[4] = process;
         // Behind a menu or without a world the frames are others.
         frame[5] = game.level != null && !game.isPaused() && game.gui.overlay() == null ? turn : -1;
         frame[6] = 1L;
         frame[7] = ticks;
      }

      lastFrame = now;
      lastThread = thread;
      ticks = 0;
      slot = (slot + 1) % FRAMES;
      finish(slot);
      if (game.level != null && now >= turnEnds) {
         turnEnds = now + nanosEach;
         turn++;
         List<String> parts = GROUPS.get(turn / ORDER.length % GROUPS.size());
         boolean on = ORDER[turn % ORDER.length];
         parts.forEach(part -> turn(part, on));
         // Written at the start of a turn, which is left out anyway.
         handOut();
      }

      mark(0, encoder());
   }

   /** The card is done with this frame long ago, nobody waits for its times. */
   private static void finish(int slot) {
      long[] frame = WAITING[slot];
      if (frame[6] != 0L) {
         if (pool != null && MARKED[slot] == ALL_MARKS) {
            OptionalLong[] times = pool.getValues(slot * MARKS, MARKS);
            if (times[0].isPresent() && times[1].isPresent() && times[2].isPresent() && times[3].isPresent()) {
               frame[2] = nanos(times[0], times[1]) + nanos(times[2], times[3]);
            }
         }

         System.arraycopy(frame, 0, rows, rowCount++ * COLUMNS, COLUMNS);
         frame[6] = 0L;
         if (rowCount == ROWS) {
            handOut();
         }
      }

      MARKED[slot] = 0;
   }

   private static long nanos(OptionalLong from, OptionalLong to) {
      long ticks = to.getAsLong() - from.getAsLong() << unusedBits >> unusedBits;
      return (long)(Math.max(0L, ticks) * period);
   }

   private static CommandEncoder encoder() {
      return RenderSystem.getDevice().createCommandEncoder();
   }

   private static void mark(int which, CommandEncoder encoder) {
      if (pool != null && (MARKED[slot] & 1 << which) == 0) {
         encoder.writeTimestamp(pool, slot * MARKS + which);
         MARKED[slot] |= 1 << which;
      }
   }

   public static void beforeWindow() {
      if (begun && !broken) {
         mark(1, encoder());
      }
   }

   public static void afterWindow() {
      if (begun && !broken) {
         mark(2, encoder());
      }
   }

   public static void beforeSubmit() {
      if (begun && !broken) {
         mark(3, encoder());
      }
   }

   private static void handOut() {
      if (rowCount > 0) {
         long[] done = rows;
         int count = rowCount;
         rows = new long[ROWS * COLUMNS];
         rowCount = 0;
         writer.execute(() -> write(done, count));
      }
   }

   private static void write(long[] rows, int count) {
      StringBuilder text = new StringBuilder(count * 48);

      for (int i = 0; i < count; i++) {
         int at = i * COLUMNS;
         long turn = rows[at + 5];
         text.append(rows[at] / 1000L).append(',').append(tenths(rows[at + 1])).append(',');
         if (rows[at + 2] >= 0L) {
            text.append(tenths(rows[at + 2]));
         }

         text.append(',').append(tenths(rows[at + 3])).append(',').append(rows[at + 4] / 1000000L).append(',').append(turn).append(',');
         if (turn >= 0L) {
            text.append(turn / ORDER.length % GROUPS.size()).append(',').append(ORDER[(int)(turn % ORDER.length)] ? 1 : 0);
         } else {
            text.append(',');
         }

         text.append(',').append(rows[at + 7]).append('\n');
      }

      try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.APPEND)) {
         out.append(text);
      } catch (IOException e) {
         Uranium.LOGGER.warn("Could not write down the turns", e);
      }
   }

   private static String tenths(long nanos) {
      long tenths = nanos / 100L;
      return tenths / 10L + "." + tenths % 10L;
   }

   /** When the game closes, while the graphics card is still there. */
   public static void close() {
      broken = true;
      if (writer != null) {
         handOut();
         writer.shutdown();

         try {
            writer.awaitTermination(5L, TimeUnit.SECONDS);
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
         }
      }

      if (pool != null) {
         pool.close();
         pool = null;
      }
   }

   private interface Switch {
      void turn(boolean on);
   }
}
