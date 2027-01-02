package dev.uranium.client.developer;

import com.mojang.blaze3d.platform.Window;
import dev.uranium.client.distant.Detail;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.distant.Haze;
import dev.uranium.client.distant.Range;
import dev.uranium.client.distant.SoftChanges;
import dev.uranium.client.distant.Workload;
import dev.uranium.client.sky.CloudRange;
import dev.uranium.client.view.SmoothEdges;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.LandBuildings;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Shapes;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Modules;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;

/** What somebody has to know to compare two texts of the Benchmark: settings that change the picture, and how much of far land was there. In English, like all of the report. */
public final class Conditions {
   private static final String[] FINE = new String[]{"Coarse", "Fair", "Fine", "Very Fine", "Every Pixel"};
   private static final String[] HAZE = new String[]{"Off", "Light", "Strong"};
   private static final String[] CLOUDS = new String[]{"As in Minecraft", "Like the Land", "Further"};

   private Conditions() {
   }

   /**
    * With what a scene was measured. It is asked at both ends of each scene and never when the text is made: a window that was made smaller in between
    * would else count for scenes that ran in the large one.
    */
   public record Scene(
      int width,
      int height,
      int distance,
      int effectiveDistance,
      String limit,
      boolean vsync,
      int fpsLimit,
      String land,
      String edges,
      String lod,
      String off,
      List<String> offList,
      List<Setting> lodSettings
   ) {
      /** All of it, as the text begins. */
      String lines() {
         return this.frame() + "\nSmooth Edges: " + this.edges + "\nLOD Settings: " + this.lod + "\nSwitched off: " + this.off + "\n";
      }

      private String frame() {
         return this.width + " x " + this.height + ", view distance " + this.distance + ", limit " + this.limit + ", distant land " + this.land;
      }

      /** Without far land: the Benchmark itself switches it for some scenes and puts it back at its end. */
      String unlikeByPlayer(Scene other) {
         return new Scene(
               this.width,
               this.height,
               this.distance,
               this.effectiveDistance,
               this.limit,
               this.vsync,
               this.fpsLimit,
               other.land,
               this.edges,
               this.lod,
               this.off,
               this.offList,
               this.lodSettings
            )
            .unlike(other);
      }

      /** Only what is another thing here than there. Empty if nothing is. */
      String unlike(Scene other) {
         List<String> all = new ArrayList<>();
         if (this.width != other.width || this.height != other.height) {
            all.add(this.width + " x " + this.height);
         }

         if (this.distance != other.distance) {
            all.add("view distance " + this.distance);
         }

         if (this.effectiveDistance != other.effectiveDistance) {
            all.add("effective view distance " + this.effectiveDistance);
         }

         if (!this.limit.equals(other.limit)) {
            all.add("limit " + this.limit);
         }

         if (!this.land.equals(other.land)) {
            all.add("distant land " + this.land);
         }

         if (!this.edges.equals(other.edges)) {
            all.add("Smooth Edges " + this.edges);
         }

         if (!this.lod.equals(other.lod)) {
            all.add("LOD Settings " + this.lod);
         }

         if (!this.off.equals(other.off)) {
            all.add("switched off " + this.off);
         }

         return String.join(", ", all);
      }
   }

   public static Scene now() {
      Minecraft minecraft = Minecraft.getInstance();
      Window window = minecraft.getWindow();
      List<String> offList = Modules.all().stream().map(module -> module.id()).filter(id -> !UraniumMixinPlugin.states().isOn(id)).toList();
      String off = String.join(", ", offList);
      boolean vsync = minecraft.options.enableVsync().get();
      int fpsLimit = minecraft.options.framerateLimit().get();
      return new Scene(
         window.getWidth(),
         window.getHeight(),
         minecraft.options.renderDistance().get(),
         minecraft.options.getEffectiveRenderDistance(),
         vsync ? "VSync" : String.valueOf(fpsLimit),
         vsync,
         fpsLimit,
         DistantLand.isOn() ? "to " + Range.blocks() + " blocks" : "off",
         SmoothEdges.report(),
         different(landWithoutRange()),
         off.isEmpty() ? "nothing" : off,
         offList,
         land()
      );
   }

   /** The range stands beside "distant land", and the Benchmark itself changes it for some scenes. */
   private static List<Setting> landWithoutRange() {
      return land().stream().filter(setting -> !setting.name().equals("Distant Range")).toList();
   }

   /** One line of LOD Settings: its name in the menu, what it is and what it is for somebody who never chose. */
   public record Setting(String name, String now, String usual) {
      static Setting of(String name, boolean now, boolean usual) {
         return new Setting(name, now ? "On" : "Off", usual ? "On" : "Off");
      }
   }

   /** All of LOD Settings but Distant Land itself, which has its own place in the text. They count with it off, too: some scenes turn it on. */
   public static List<Setting> land() {
      return List.of(
         new Setting("Distant Range", Range.blocks() + " blocks", Range.USUAL + " blocks"),
         new Setting("Distant Detail", fine(Detail.step(), Detail.pixels()), fine(Detail.step(Detail.USUAL), Detail.USUAL)),
         new Setting("Distant CPU Use", Workload.percent() + "%", Workload.USUAL + "%"),
         new Setting("Distant Haze", HAZE[Haze.step()], HAZE[Haze.USUAL]),
         part("Exact Buildings", LandBuildings.NAME),
         part("Stairs and Fences", Shapes.NAME),
         Setting.of("Calm Colors", CalmColors.isOn(), CalmColors.USUALLY_ON),
         Setting.of("Blended Colors", BlendedColors.isOn(), BlendedColors.USUALLY_ON),
         Setting.of("Distant Shading", Shading.isOn(), Shading.USUALLY_ON),
         Setting.of("Night Lights", Lamps.isOn(), Lamps.USUALLY_ON),
         Setting.of("Soft Changes", SoftChanges.isOn(), SoftChanges.USUALLY_ON),
         new Setting("Distant Clouds", CLOUDS[CloudRange.step()], CLOUDS[0])
      );
   }

   /** What the game runs with. A choice that waits for a restart isn't in it. */
   private static Setting part(String name, String id) {
      return Setting.of(name, UraniumMixinPlugin.states().isOn(id), !Modules.isUnmeasured(id));
   }

   private static String fine(int step, int pixels) {
      return FINE[step] + " (" + pixels + (pixels == 1 ? " pixel)" : " pixels)");
   }

   public static String different(List<Setting> settings) {
      String text = settings.stream()
         .filter(setting -> !setting.now().equals(setting.usual()))
         .map(setting -> setting.name() + " " + setting.now() + " (usually " + setting.usual() + ")")
         .collect(Collectors.joining(", "));
      return text.isEmpty() ? "all as usual" : text;
   }

   /** How far far land was when a scene began to be measured and when that ended. */
   public static String land(DistantLand.Stand before, DistantLand.Stand after) {
      if (!before.on() && !after.on()) {
         return "far land off";
      }

      return "far land to " + after.blocks() + " blocks, at the start " + stand(before) + "; at the end " + stand(after);
   }

   public static String stand(DistantLand.Stand stand) {
      if (!stand.on()) {
         return "off";
      }

      if (!stand.exists()) {
         return "not there";
      }

      return stand.missing() + " pieces missing in view, " + stand.simple() + " simple, " + stand.left() + " still to make, " + stand.percent() + "% shown, "
         + (stand.finished() ? "finished" : "not finished") + ", " + fineness(stand);
   }

   private static String fineness(DistantLand.Stand stand) {
      return (stand.pixels() == 0.0 ? "fineness not known" : String.format(Locale.ROOT, "columns of %.2f pixels (set: %d)", stand.pixels(), Detail.pixels()))
         + ", got coarser " + stand.coarser() + " times for lack of memory";
   }
}
