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

   static void stop() {
      FrameTimes.end(0);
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

   static void note(String name, Meter.Speed speed, Director.@Nullable Extra extra) {
      FrameTimes.Times times = FrameTimes.end(speed.frames());
      Conditions.Scene after = eye.get();
      RESULTS.add(new Director.Result(name, speed, times, Conditions.land(landBefore, DistantLand.stand()), before == null ? after : before, after, extra));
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
      String name, Meter.Speed speed, FrameTimes.Times times, String land, Conditions.Scene before, Conditions.Scene after, Director.@Nullable Extra extra
   ) {
   }

   /** What only one test measures: a whole sentence for the report, and a short row for the results page. */
   public record Extra(String report, String label, String value) {
   }
}
