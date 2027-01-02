package dev.uranium.client.developer;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import dev.uranium.client.distant.DistantLand;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;

public final class Report {
   private Report() {
   }

   public static String text() {
      DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
      StringBuilder text = new StringBuilder();
      text.append("Uranium ")
         .append(version("uranium"))
         .append(", Minecraft ")
         .append(SharedConstants.getCurrentVersion().name())
         .append(", ")
         .append(device.name())
         .append(" with ")
         .append(device.backendName())
         .append(", ")
         .append(Runtime.getRuntime().availableProcessors())
         .append(" threads, ")
         .append(Runtime.getRuntime().maxMemory() >> 20)
         .append(" MB for Java\n");
      List<Director.Result> results = Director.results();
      Conditions.Scene now = Conditions.now();
      text.append(conditions(results, now));
      text.append("Other mods: ")
         .append(
            FabricLoader.getInstance()
               .getAllMods()
               .stream()
               .filter(mod -> mod.getContainingMod().isEmpty())
               .map(mod -> mod.getMetadata().getId())
               .filter(id -> !id.equals("uranium") && !id.equals("minecraft") && !id.equals("java") && !id.equals("fabricloader"))
               .sorted()
               .collect(Collectors.joining(", "))
         )
         .append('\n');
      text.append("Distant land: ").append(DistantLand.report()).append('\n');

      text.append(scenes(results));
      return text.toString();
   }

   /** The settings of the first scene, which were asked while it ran. Without a scene those of this moment. */
   static String conditions(List<Director.Result> results, Conditions.Scene now) {
      if (results.isEmpty()) {
         return now.lines();
      }

      Conditions.Scene first = results.getFirst().before();
      String since = now.unlikeByPlayer(results.getLast().after());
      return first.lines() + (since.isEmpty() ? "" : "Changed after the last scene, so not measured: " + since + "\n");
   }

   static String scenes(List<Director.Result> results) {
      StringBuilder text = new StringBuilder();

      for (Director.Result result : results) {
         text.append(
            String.format(
               Locale.ROOT,
               "%s: %.0f FPS, slowest 1%% %.0f FPS, longest frame %.1f ms%s (%s)",
               result.name(),
               result.speed().fps(),
               result.speed().low(),
               result.speed().worst(),
               result.times().toString().isEmpty() ? "" : "; " + result.times(),
               result.land()
            )
         );
         String unlike = result.before().unlike(results.getFirst().before());
         String changed = result.after().unlike(result.before());
         text.append(unlike.isEmpty() ? "" : " [unlike the first scene: " + unlike + "]");
         text.append(changed.isEmpty() ? "" : " [CHANGED WHILE IT WAS MEASURED, so it doesn't count: " + changed + "]").append('\n');
         if (result.extra() != null) {
            text.append("  ").append(result.extra().report()).append('\n');
         }
      }

      return text.toString();
   }

   private static String version(String mod) {
      return FabricLoader.getInstance().getModContainer(mod).map(found -> found.getMetadata().getVersion().getFriendlyString()).orElse("?");
   }
}
