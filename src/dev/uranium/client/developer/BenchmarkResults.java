package dev.uranium.client.developer;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.DeviceInfo;
import dev.uranium.Uranium;
import dev.uranium.client.distant.DistantLand;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * One local JSON file for a Benchmark run, only when the player asks for it. It is made after timing has ended and written away from the game thread.
 * It has no seed, coordinates, player name or path.
 */
public final class BenchmarkResults {
   private static final String FOLDER = "uranium-benchmarks";
   private static boolean saves;

   private BenchmarkResults() {
   }

   public static boolean saves() {
      return saves;
   }

   public static void save(boolean save) {
      saves = save;
   }

   static void write(
      List<String> expected, List<Director.Result> results, List<Director.Wait> pendingWaits, boolean complete, Conditions.@Nullable Scene afterRun
   ) {
      Minecraft game = Minecraft.getInstance();
      String json;
      try {
         json = new GsonBuilder().setPrettyPrinting().create().toJson(of(expected, results, pendingWaits, complete, afterRun)) + "\n";
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("Could not make the Benchmark results file", e);
         game.showDebugChat(Component.translatable("uranium.tests.save.failed"));
         return;
      }

      Path folder = game.gameDirectory.toPath().resolve(FOLDER);
      String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss.SSS"));
      Util.ioPool().execute(() -> {
         try {
            Path file = write(folder, time, json);
            game.execute(() -> {
               Component link = Component.literal(FOLDER + "/" + file.getFileName())
                  .withStyle(style -> style.applyFormat(ChatFormatting.UNDERLINE).withClickEvent(new ClickEvent.OpenFile(file.toAbsolutePath())));
               game.showDebugChat(Component.translatable("uranium.tests.save.saved", link));
            });
         } catch (IOException | RuntimeException e) {
            Uranium.LOGGER.warn("Could not write the Benchmark results file", e);
            game.execute(() -> game.showDebugChat(Component.translatable("uranium.tests.save.failed")));
         }
      });
   }

   private static Path write(Path folder, String time, String json) throws IOException {
      Files.createDirectories(folder);

      for (int i = 1; ; i++) {
         String name = "benchmark-" + time + (i == 1 ? "" : "-" + i) + ".json";
         Path file = folder.resolve(name);
         Path part = folder.resolve(name + ".part");
         try {
            Files.writeString(part, json, StandardCharsets.UTF_8);
            try {
               Files.move(part, file, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
               Files.move(part, file);
            }

            return file;
         } catch (FileAlreadyExistsException e) {
            Files.deleteIfExists(part);
         }
      }
   }

   private static JsonObject of(
      List<String> expected, List<Director.Result> results, List<Director.Wait> pendingWaits, boolean complete, Conditions.@Nullable Scene afterRun
   ) {
      DeviceInfo device = RenderSystem.getDevice().getDeviceInfo();
      JsonObject root = new JsonObject();
      root.addProperty("schemaVersion", 1);
      root.addProperty("kind", "uranium-benchmark");
      root.addProperty("savedAt", Instant.now().toString());
      root.addProperty("complete", complete);
      root.addProperty("incomplete", !complete);
      root.add("expectedScenes", strings(expected));
      root.add("completedScenes", strings(results.stream().map(Director.Result::id).toList()));

      JsonObject build = new JsonObject();
      build.addProperty("uranium", version("uranium"));
      build.addProperty("commit", commit());
      build.addProperty("minecraft", SharedConstants.getCurrentVersion().name());
      build.addProperty("fabricLoader", version("fabricloader"));
      root.add("build", build);

      JsonObject system = new JsonObject();
      system.addProperty("gpu", device.name());
      system.addProperty("gpuVendor", device.vendorName());
      system.addProperty("driver", device.driverInfo());
      system.addProperty("graphicsApi", device.backendName());
      system.addProperty("threads", Runtime.getRuntime().availableProcessors());
      system.addProperty("javaMemoryMb", Runtime.getRuntime().maxMemory() >> 20);
      system.add("otherMods", strings(otherMods()));
      root.add("system", system);

      JsonObject validity = new JsonObject();
      validity.addProperty("anySettingsChangedWhileMeasured", results.stream().anyMatch(result -> !result.after().unlike(result.before()).isEmpty()));
      validity.addProperty(
         "anySceneUnlikeFirst", !results.isEmpty() && results.stream().anyMatch(result -> !result.before().unlike(results.getFirst().before()).isEmpty())
      );
      String changedAfter = results.isEmpty() || afterRun == null ? "" : afterRun.unlikeByPlayer(results.getLast().after());
      if (changedAfter.isEmpty()) {
         validity.add("settingsChangedAfterLastScene", JsonNull.INSTANCE);
      } else {
         validity.addProperty("settingsChangedAfterLastScene", changedAfter);
      }

      validity.add("expiredWaitsBeforeScenes", waits(pendingWaits));
      root.add("validity", validity);

      JsonArray rounds = new JsonArray();
      for (int i = 0; i < results.size(); i++) {
         rounds.add(round(i + 1, results.get(i), results.getFirst()));
      }

      root.add("rounds", rounds);
      return root;
   }

   private static JsonObject round(int number, Director.Result result, Director.Result first) {
      JsonObject round = new JsonObject();
      round.addProperty("round", number);
      round.addProperty("sceneId", result.id());
      round.addProperty("sceneName", result.name());
      round.addProperty("frames", result.speed().frames());
      round.addProperty("fps", result.speed().fps());
      round.addProperty("onePercentLowFps", result.speed().low());
      round.addProperty("longestFrameMs", result.speed().worst());

      JsonObject settings = new JsonObject();
      settings.add("before", scene(result.before()));
      settings.add("after", scene(result.after()));
      round.add("settings", settings);

      JsonObject land = new JsonObject();
      land.add("start", stand(result.landStart()));
      land.add("end", stand(result.landEnd()));
      land.addProperty("text", result.land());
      round.add("distantLand", land);

      JsonObject validity = new JsonObject();
      String changed = result.after().unlike(result.before());
      validity.addProperty("settingsChangedWhileMeasured", !changed.isEmpty());
      if (changed.isEmpty()) {
         validity.add("changedSettings", JsonNull.INSTANCE);
      } else {
         validity.addProperty("changedSettings", changed);
      }

      String unlike = result.before().unlike(first.before());
      if (unlike.isEmpty()) {
         validity.add("unlikeFirstScene", JsonNull.INSTANCE);
      } else {
         validity.addProperty("unlikeFirstScene", unlike);
      }

      validity.add("expiredWaits", waits(result.expiredWaits()));
      round.add("validity", validity);

      if (result.extra() == null) {
         round.add("extra", JsonNull.INSTANCE);
      } else {
         JsonObject extra = new JsonObject();
         extra.addProperty("report", result.extra().report());
         extra.addProperty("label", result.extra().label());
         extra.addProperty("value", result.extra().value());
         round.add("extra", extra);
      }

      return round;
   }

   private static JsonObject scene(Conditions.Scene scene) {
      JsonObject settings = new JsonObject();
      settings.addProperty("width", scene.width());
      settings.addProperty("height", scene.height());
      settings.addProperty("renderDistance", scene.distance());
      settings.addProperty("effectiveRenderDistance", scene.effectiveDistance());
      settings.addProperty("fpsLimit", scene.fpsLimit());
      settings.addProperty("vsync", scene.vsync());
      settings.addProperty("limit", scene.limit());
      settings.addProperty("distantLand", scene.land());
      settings.addProperty("smoothEdges", scene.edges());
      settings.addProperty("lodSettingsSummary", scene.lod());

      JsonArray lod = new JsonArray();
      for (Conditions.Setting setting : scene.lodSettings()) {
         JsonObject one = new JsonObject();
         one.addProperty("name", setting.name());
         one.addProperty("value", setting.now());
         one.addProperty("usual", setting.usual());
         lod.add(one);
      }

      settings.add("lodSettings", lod);
      settings.add("disabledOptimizations", strings(scene.offList()));
      settings.addProperty("disabledOptimizationsText", scene.off());
      return settings;
   }

   private static JsonObject stand(DistantLand.Stand stand) {
      JsonObject object = new JsonObject();
      object.addProperty("on", stand.on());
      object.addProperty("exists", stand.exists());
      object.addProperty("blocks", stand.blocks());
      object.addProperty("missing", stand.missing());
      object.addProperty("simple", stand.simple());
      object.addProperty("leftToMake", stand.left());
      object.addProperty("percentShown", stand.percent());
      object.addProperty("finished", stand.finished());
      object.addProperty("columnPixels", stand.pixels());
      object.addProperty("coarserForMemory", stand.coarser());
      object.addProperty("text", Conditions.stand(stand));
      return object;
   }

   private static JsonArray waits(List<Director.Wait> waits) {
      JsonArray array = new JsonArray();
      for (Director.Wait wait : waits) {
         JsonObject one = new JsonObject();
         if (wait.scene() == null) {
            one.add("sceneId", JsonNull.INSTANCE);
         } else {
            one.addProperty("sceneId", wait.scene());
         }

         one.addProperty("wait", wait.name());
         one.addProperty("limitSeconds", wait.limitSeconds());
         array.add(one);
      }

      return array;
   }

   private static JsonArray strings(List<String> values) {
      JsonArray array = new JsonArray();
      values.forEach(array::add);
      return array;
   }

   private static List<String> otherMods() {
      return FabricLoader.getInstance()
         .getAllMods()
         .stream()
         .filter(mod -> mod.getContainingMod().isEmpty())
         .map(mod -> mod.getMetadata().getId())
         .filter(id -> !id.equals("uranium") && !id.equals("minecraft") && !id.equals("java") && !id.equals("fabricloader"))
         .sorted()
         .toList();
   }

   private static String version(String mod) {
      return FabricLoader.getInstance().getModContainer(mod).map(found -> found.getMetadata().getVersion().getFriendlyString()).orElse("?");
   }

   private static String commit() {
      try (InputStream in = BenchmarkResults.class.getResourceAsStream("/uranium/commit.txt")) {
         return in == null ? "not known" : new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
      } catch (IOException e) {
         Uranium.LOGGER.debug("No commit in the jar", e);
         return "not known";
      }
   }
}
