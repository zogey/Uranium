package dev.uranium.client.developer;

import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.timer.FrameTimes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

public final class Director {
   private static final ArrayDeque<Step> STEPS = new ArrayDeque<>();
   private static final List<Director.Result> RESULTS = new ArrayList<>();
   private static @Nullable Step now;
   /** What sees with which settings a scene runs. Only tests put another one here. */
   static Supplier<Conditions.Scene> eye = Conditions::now;
   private static Conditions.@Nullable Scene before;
   private static DistantLand.Stand landBefore = new DistantLand.Stand(false, false, 0, 0, 0, 0, 0, false, 0.0, 0);
   private static long began;
   private static boolean inside;
   private static boolean acting;
   private static @Nullable Runnable atEnd;
   private static String title = "";
   private static String line = "";
   private static List<String> runScenes = List.of();
   private static final List<Director.Result> runResults = new ArrayList<>();
   private static final List<Director.Wait> runWaits = new ArrayList<>();
   private static boolean saveRun;
   private static @Nullable String runScene;

   private Director() {
   }

   static boolean isBusy() {
      return now != null || !STEPS.isEmpty();
   }

   static void play(List<Step> steps, @Nullable Runnable atEnd) {
      stop();
      Director.atEnd = atEnd;
      STEPS.addAll(steps);
   }

   /** A Benchmark run, if its results are to be saved. Shows and scene visits never call this. */
   static void beginRun(List<String> scenes) {
      runScenes = List.copyOf(scenes);
      runResults.clear();
      runWaits.clear();
      runScene = null;
      saveRun = BenchmarkResults.saves();
   }

   static void scene(String id) {
      runScene = id;
   }

   static void waitExpired(String wait, double longest) {
      if (saveRun) {
         runWaits.add(new Director.Wait(runScene, wait, longest));
      }
   }

   static void stop() {
      FrameTimes.end(0);
      if (saveRun) {
         List<Director.Result> results = List.copyOf(runResults);
         boolean complete = results.stream().map(Director.Result::id).toList().equals(runScenes);
         Conditions.Scene afterRun = results.isEmpty() ? null : eye.get();
         BenchmarkResults.write(runScenes, results, List.copyOf(runWaits), complete, afterRun);
      }

      saveRun = false;
      runScenes = List.of();
      runResults.clear();
      runWaits.clear();
      runScene = null;
      STEPS.clear();
      now = null;
      inside = false;
      acting = false;
      title = "";
      line = "";
      Runnable last = atEnd;
      atEnd = null;
      if (last != null) {
         last.run();
      }
   }

   static Step enter() {
      return Step.run(() -> inside = true);
   }

   static Step act() {
      return Step.run(() -> acting = true);
   }

   static void say(String title, String line) {
      Director.title = title;
      Director.line = line;
   }

   public static String title() {
      return title;
   }

   public static String line() {
      return line;
   }

   static void clearResults() {
      RESULTS.clear();
   }

   /** From here on a scene is measured. */
   static int begin() {
      landBefore = DistantLand.stand();
      before = eye.get();
      FrameTimes.begin();
      return Meter.mark();
   }

   static void note(String id, String name, Meter.Speed speed, Director.@Nullable Extra extra) {
      FrameTimes.Times times = FrameTimes.end(speed.frames());
      Conditions.Scene after = eye.get();
      DistantLand.Stand landAfter = DistantLand.stand();
      List<Director.Wait> waits = runWaits.stream().filter(wait -> id.equals(wait.scene())).toList();
      runWaits.removeIf(wait -> id.equals(wait.scene()));
      Director.Result result = new Director.Result(
         id, name, speed, times, Conditions.land(landBefore, landAfter), landBefore, landAfter, before == null ? after : before, after, extra, waits
      );
      RESULTS.add(result);
      if (saveRun) {
         runResults.add(result);
      }
   }

   public static List<Director.Result> results() {
      return List.copyOf(RESULTS);
   }

   static void beforeFrame() {
      if (now != null || !STEPS.isEmpty()) {
         Screen screen = Minecraft.getInstance().gui.screen();
         if ((!inside || Minecraft.getInstance().level != null) && (!acting || screen == null || !screen.isPauseScreen())) {
            for (int i = 0; i < 16; i++) {
               if (now == null) {
                  now = STEPS.poll();
                  began = System.nanoTime();
                  if (now == null) {
                     stop();
                     return;
                  }
               }

               Step step = now;
               if (!step.frame((System.nanoTime() - began) / 1.0E9) || now != step) {
                  return;
               }

               now = null;
            }
         } else {
            stop();
         }
      }
   }

   static void place(double x, double y, double z, double yaw, double pitch) {
      LocalPlayer player = Minecraft.getInstance().player;
      if (player != null) {
         player.getAbilities().flying = true;
         player.setDeltaMovement(Vec3.ZERO);
         player.snapTo(new Vec3(x, y, z), (float)yaw, (float)pitch);
      }
   }

   public record Result(
      String id,
      String name,
      Meter.Speed speed,
      FrameTimes.Times times,
      String land,
      DistantLand.Stand landStart,
      DistantLand.Stand landEnd,
      Conditions.Scene before,
      Conditions.Scene after,
      Director.@Nullable Extra extra,
      List<Director.Wait> expiredWaits
   ) {
   }

   /** A wait that ran out before a scene was measured. The scene is empty for a wait while the world was opening. */
   public record Wait(@Nullable String scene, String name, double limitSeconds) {
   }

   /** What only one test measures: a whole sentence for the report, and a short row for the results page. */
   public record Extra(String report, String label, String value) {
   }
}
