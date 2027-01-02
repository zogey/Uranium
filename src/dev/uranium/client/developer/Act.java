package dev.uranium.client.developer;

import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.view.Zoom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;

public enum Act {
   CLIMB(true, "uranium.shows.climb", "uranium.shows.climb.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.add(Step.run(() -> stage.land(true, 30000000)));
         steps.addAll(Act.go(0.0, 140.0, 0.0, -90.0, 8.0));
         steps.add(Act.land(12.0));
         steps.add(this.measured("uranium.shows.climb", 14.0, seconds -> {
            double part = Act.smooth(seconds / 11.0);
            double height = 140.0 * Math.pow(7142.857142857143, part);
            Director.place(0.0, height, 0.0, -90.0 + 6.0 * seconds, 8.0 + 27.0 * part);
            this.say(Act.number(height));
         }));
      }
   },
   ZOOM(true, "uranium.shows.zoom", "uranium.shows.zoom.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.add(Step.run(() -> stage.land(true, 30000000)));
         steps.addAll(Act.go(0.0, 200000.0, 0.0, -90.0, 60.0));
         steps.add(Act.land(12.0));
         steps.add(this.measured("uranium.shows.zoom", 15.0, seconds -> {
            double round = seconds / 5.0;
            double inRound = (round - Math.floor(round)) * 5.0;
            double part = inRound < 1.5 ? Act.smooth(inRound / 1.5) : (inRound < 4.0 ? 1.0 : 1.0 - Act.smooth(inRound - 4.0));
            double turn = Math.floor(round) + Act.smooth(Math.max(0.0, inRound - 4.0));
            double times = Math.pow(400.0, part);
            Zoom.hold(times);
            Director.place(0.0, 200000.0, 0.0, -90.0 + 40.0 * turn + 4.0 * inRound / times, 60.0 - 9.0 * turn);
            this.say(Act.number(times));
         }));
         steps.add(Step.run(() -> Zoom.hold(0.0)));
      }
   },
   JUMPS(true, "uranium.shows.jumps", "uranium.shows.jumps.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.add(Step.run(() -> stage.land(true, 30000000)));
         steps.addAll(Act.go(0.0, 165.0, 0.0, -90.0, 12.0));
         steps.add(Act.land(12.0));
         int[] mark = new int[1];
         steps.add(Step.run(() -> mark[0] = Director.begin()));
         int[][] places = new int[][]{{1500000, -700000}, {-9000000, 4000000}, {24000000, 18000000}, {-3000, -29000000}, {60000, 90000}};

         for (int[] place : places) {
            steps.add(Step.commands("tp @a " + place[0] + " 165 " + place[1] + " -90 12"));
            double[] all = new double[]{0.0};
            steps.add(seconds -> {
               if (all[0] == 0.0 && seconds > 0.15 && (DistantLand.progress().shown() && DistantLand.progress().missing() == 0 || !DistantLand.isAvailable())) {
                  all[0] = seconds;
               }

               this.say(Act.number(Math.hypot(place[0], place[1])), String.format(Locale.ROOT, "%.1f", all[0] == 0.0 ? seconds : all[0]));
               return seconds > 3.0 && all[0] > 0.0 || seconds > 10.0;
            });
         }

         steps.add(Step.run(() -> Director.note(this.id(), I18n.get("uranium.shows.jumps"), Meter.since(mark[0]), null)));
      }
   },
   FLIGHT(true, "uranium.shows.flight", "uranium.shows.flight.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.add(Step.run(() -> stage.land(true, 30000000)));
         steps.addAll(Act.go(0.0, 165.0, 0.0, -90.0, 12.0));
         steps.add(Act.land(12.0));
         steps.add(this.measured("uranium.shows.flight", 12.0, seconds -> {
            double way = seconds < 2.0 ? 125.0 * seconds * seconds / 2.0 : 250.0 * (seconds - 1.0);
            Director.place(way, 165.0, 0.0, -90.0, 12.0);
            this.say(Act.number(way));
         }));
      }
   },
   CROWD(true, "uranium.shows.crowd", "uranium.shows.crowd.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         Act.crowd(steps, 1000);
         steps.add(this.measured("uranium.shows.crowd", 10.0, seconds -> {
            double angle = Math.toRadians(seconds * 18.0);
            Director.place(40.0 - 30.0 * Math.sin(angle), 203.0, 64.0 - 30.0 * Math.cos(angle), -Math.toDegrees(angle), 25.0);
            this.say(Act.number(1000.0));
         }));
         steps.add(Step.commands("kill @e[type=!player]"));
      }
   },
   TURNING(false, "uranium.tests.turning", "uranium.tests.turning.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.addAll(Act.go(0.0, 140.0, 0.0, -90.0, 15.0));
         steps.add(Step.until("chunks_settled", 60.0, TestWorld::isSettled));
         steps.add(Step.until("distant_land_finished", 90.0, () -> !DistantLand.isOn() || !DistantLand.isAvailable() || DistantLand.isFinished()));
         steps.add(this.measured("uranium.tests.turning", 9.0, seconds -> Director.place(0.0, 140.0, 0.0, -90.0 + seconds * 40.0, 15.0)));
      }
   },
   FLYING(false, "uranium.tests.flying", "uranium.tests.flying.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.addAll(Act.go(0.0, 140.0, 0.0, -90.0, 15.0));
         steps.add(Step.until("chunks_settled", 60.0, TestWorld::isSettled));
         steps.add(Step.move(10.0, seconds -> Director.place(seconds * 40.0, 140.0, 0.0, -90.0, 15.0)));
         steps.add(this.measured("uranium.tests.flying", 10.0, seconds -> Director.place(400.0 - seconds * 40.0, 140.0, 0.0, 90.0, 15.0)));
      }
   },
   NEW_LAND(false, "uranium.tests.newland", "uranium.tests.newland.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         int length = NewLand.seconds();
         int speed = NewLand.speed();
         steps.add(Step.run(() -> stage.land(false, stage.range())));
         steps.addAll(Act.go(0.0, 165.0, 0.0, -90.0, 12.0));
         steps.add(Step.until("chunks_settled", 60.0, TestWorld::isSettled));
         steps.add(Step.run(NewLand::resetCount));
         
         //we don't need initial move like in FLYING because we are testing new land generation, so 
         //we want to start at 0,0 and move away from it
         steps.add(this.measured("uranium.tests.newland", length, seconds -> {
            double way = speed * (seconds);
            Director.place(way, 165.0, 0.0, -90.0, 12.0);
            this.say(Act.number(way));
            NewLand.count(Minecraft.getInstance().level, way);
         }, NewLand::result));
      }
   },
   MOBS(false, "uranium.tests.mobs", "uranium.tests.mobs.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         Act.crowd(steps, 600);
         steps.add(this.measured("uranium.tests.mobs", 9.0, seconds -> Director.place(40.0, 200.0, 40.0, 0.0, 35.0)));
         steps.add(Step.commands("kill @e[type=!player]"));
      }
   },
   PARTICLES(false, "uranium.tests.particles", "uranium.tests.particles.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.addAll(Act.go(40.0, 200.0, 40.0, 0.0, 35.0));
         steps.add(TestWorld.build(Buildings.FLOOR));
         double[] last = new double[]{0.0};
         DoubleConsumer smoke = seconds -> {
            Director.place(40.0, 200.0, 40.0, 0.0, 35.0);
            if (Math.abs(seconds - last[0]) >= 0.05) {
               last[0] = seconds;
               Step.command(
                  List.of("particle minecraft:campfire_cosy_smoke 40 194 56 6 3 6 0.01 150 force", "particle minecraft:flame 40 194 56 6 3 6 0.01 400 force")
               );
            }
         };
         steps.add(Step.move(5.0, smoke));
         steps.add(this.measured("uranium.tests.particles", 7.0, smoke));
      }
   },
   HEIGHT(false, "uranium.tests.height", "uranium.tests.height.line") {
      @Override
      void add(List<Step> steps, Stage stage) {
         steps.add(Step.run(() -> stage.land(true, 30000000)));
         steps.addAll(Act.go(0.0, 1000000.0, 0.0, -90.0, 35.0));
         steps.add(Act.land(15.0));
         steps.add(this.measured("uranium.tests.height", 9.0, seconds -> Director.place(0.0, 1000000.0, 0.0, -90.0 + seconds * 40.0, 35.0)));
      }
   };

   private static final double HIGHEST = 1000000.0;
   private static final double CLOSEST = 400.0;
   private static final int LOW = 165;
   private static final String[] ANIMALS = new String[]{"cow", "sheep", "pig", "chicken", "villager", "zombie", "skeleton", "creeper"};
   private final boolean show;
   private final String key;
   private final String lineKey;

   Act(boolean show, String key, String lineKey) {
      this.show = show;
      this.key = key;
      this.lineKey = lineKey;
   }

   public boolean isShow() {
      return this.show;
   }

   public String key() {
      return this.key;
   }

   /** The name a saved Benchmark run uses for this scene, in every language. */
   String id() {
      String id = this.key.substring(this.key.lastIndexOf('.') + 1);
      return id.equals("newland") ? "new_land" : id;
   }

   abstract void add(List<Step> var1, Stage var2);

   public static void play(List<Act> acts, Runnable finished) {
      List<Step> steps = new ArrayList<>(TestWorld.open(acts.contains(Act.NEW_LAND)));
      Stage stage = new Stage();
      // A fresh world would otherwise wait on its loading screen for land that the test then turns off.
      if (acts.contains(Act.NEW_LAND)) {
         steps.add(0, Step.run(() -> stage.land(false, stage.range())));
      }
      steps.add(Director.act());
      steps.add(Step.run(() -> {
         stage.set();
         Director.clearResults();
         Meter.turn(true);
      }));

      for (Act act : acts) {
         steps.add(Step.run(() -> {
            Director.scene(act.id());
            Director.say(I18n.get(act.key), "");
            stage.land(stage.hasLand(), stage.range());
         }));
         act.add(steps, stage);
      }

      steps.add(Step.run(() -> Minecraft.getInstance().schedule(finished)));
      Director.play(steps, stage::restore);
      if (acts.stream().noneMatch(Act::isShow)) {
         Director.beginRun(acts.stream().map(Act::id).toList());
      }
   }

   public static void visit(TestScene scene) {
      List<Step> steps = new ArrayList<>(TestWorld.open(false));
      steps.addAll(TestWorld.visit(scene));
      Director.play(steps, null);
   }

   void say(Object... numbers) {
      Director.say(I18n.get(this.key), I18n.get(this.lineKey, numbers));
   }

   Step measured(String name, double length, DoubleConsumer path) {
      return this.measured(name, length, path, () -> null);
   }

   /** Like above, for a test that has more to tell than frame times. It is asked once, when the time is over. */
   Step measured(String name, double length, DoubleConsumer path, Supplier<Director.Extra> extra) {
      int[] mark = new int[]{-1};
      return seconds -> {
         mark[0] = mark[0] < 0 ? Director.begin() : mark[0];
         path.accept(Math.min(seconds, length));
         if (seconds < length) {
            return false;
         }

         Director.note(this.id(), I18n.get(name), Meter.since(mark[0]), extra.get());
         return true;
      };
   }

   private static List<Step> go(double x, double y, double z, double yaw, double pitch) {
      String place = x + " " + y + " " + z + " " + yaw + " " + pitch;
      return List.of(
         Step.commands("gamemode spectator @a", "time set 6000", "weather clear", "execute in minecraft:overworld run tp @a " + place),
         Step.until(
            "position",
            60.0,
            () -> TestWorld.isReady() && Math.abs(Minecraft.getInstance().player.getY() - y) < 1.0 && Math.abs(Minecraft.getInstance().player.getX() - x) < 1.0
         )
      );
   }

   private static Step land(double longest) {
      return seconds -> {
         boolean ready = !DistantLand.isOn()
            || !DistantLand.isAvailable()
            || seconds > 0.3 && DistantLand.progress().shown() && DistantLand.progress().missing() == 0;
         if (seconds > longest && !ready) {
            Director.waitExpired("distant_land_shown", longest);
         }

         return seconds > longest || ready;
      };
   }

   private static void crowd(List<Step> steps, int many) {
      steps.addAll(go(40.0, 200.0, 40.0, 0.0, 35.0));
      steps.add(TestWorld.build(Buildings.FLOOR));
      List<String> commands = new ArrayList<>(List.of("difficulty normal", "kill @e[type=!player]"));

      for (int i = 0; i < many; i++) {
         commands.add(
            "summon "
               + ANIMALS[i % ANIMALS.length]
               + " "
               + (22.0 + i % 25 * 1.5)
               + " 191 "
               + (46.0 + i / 25 % 25 * 1.5)
               + " {PersistenceRequired:1b,Invulnerable:1b}"
         );
      }

      steps.add(Step.commands(commands));
      steps.add(Step.pause(4.0));
   }

   private static double smooth(double part) {
      double inside = Math.clamp(part, 0.0, 1.0);
      return inside * inside * (3.0 - 2.0 * inside);
   }

   private static String number(double number) {
      return String.format(Locale.ROOT, "%,d", Mth.lfloor(number));
   }
}
