package dev.uranium.client.menu.page.options;

import org.jspecify.annotations.Nullable;
import dev.uranium.client.javacheck.JavaFacts;
import dev.uranium.client.distant.Detail;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.distant.Haze;
import dev.uranium.client.distant.PieceStore;
import dev.uranium.client.distant.Range;
import dev.uranium.client.distant.Workload;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.sky.CloudHeight;
import dev.uranium.client.sky.CloudRange;
import dev.uranium.client.sky.Fog;
import dev.uranium.distant.LandBuildings;
import dev.uranium.generation.trees.FixedTrees;
import java.net.URI;
import java.util.Locale;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.PreferredGraphicsApi;
import net.minecraft.network.chat.Component;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;

/** The sliders for distant land. Uranium's page and the one in Minecraft's look both use them. */
final class DistantSettings {
   /** What Java was started with doesn't change while the game runs. */
   private static final @Nullable String INSTEAD_OF_ZGC = JavaFacts.ask().insteadOfZgc();

   private DistantSettings() {
   }

   /** What there is to say about distant land as it runs here, beside its description. Empty: nothing. */
   static String remark() {
      if (!isAboutZgc()) {
         return DistantLand.madeByProcessor();
      }

      return INSTEAD_OF_ZGC.isEmpty() ? Words.ours("uranium.land.zgc") : Words.ours("uranium.land.zgc_instead", INSTEAD_OF_ZGC);
   }

   /** Whether the remark is the hint about ZGC. Only then there is a button to the page that explains it. */
   static boolean isAboutZgc() {
      return DistantLand.madeByProcessor().isEmpty() && INSTEAD_OF_ZGC != null && DistantLand.isOn();
   }

   /** The game asks before it opens the browser. */
   static void explainZgc(Screen from) {
      ConfirmLinkScreen.confirmLinkNow(from, URI.create("https://github.com/zogey/Uranium/blob/main/docs/zgc.md"));
   }

   /** Why the settings of distant land do nothing: the switch as it is in the menu, "Distant Land: OFF". */
   static String landIsOff() {
      return Options.genericValueLabel(Component.translatable("uranium.quality.distant"), CommonComponents.OPTION_OFF).getString();
   }

   /** Why nothing about distant land can be changed now, or nothing. */
   static String whyLocked() {
      return !DistantLand.isAvailable() ? whyMissing() : (DistantLand.isOn() ? "" : landIsOff());
   }

   /** Why there can't be any distant land in this game, or nothing. */
   static String whyMissing() {
      if (DistantLand.isAvailable()) {
         return "";
      }

      if (!DistantLand.needsVulkan()) {
         return Optimizations.whyOff("distant.land");
      }

      Options options = Minecraft.getInstance().options;
      if (options.isRestartRequiredToApplyVideoSettings()) {
         return I18n.get("options.graphicsApi.restart");
      }

      return Words.ours(options.preferredGraphicsBackend().get() == PreferredGraphicsApi.OPENGL ? "uranium.quality.distant.opengl" : "uranium.quality.distant.no_vulkan");
   }

   /** Distant Haze and Dragon Fight Fog do nothing without Horizon Fog: "Horizon Fog: OFF", or nothing. */
   static String whyNoFog() {
      return Fog.isOn() ? "" : Options.genericValueLabel(Component.translatable("uranium.quality.haze"), CommonComponents.OPTION_OFF).getString();
   }

   /** Fine shapes belong to exact buildings: "Exact Buildings: OFF", or nothing. They also need the plants. */
   static String whyNoShapes() {
      if (!Optimizations.isWanted(LandBuildings.NAME)) {
         return Options.genericValueLabel(Component.translatable("uranium.quality.exact_buildings"), CommonComponents.OPTION_OFF).getString();
      }

      return Optimizations.isWanted("distant.plants") ? "" : Words.ours("uranium.disabled_in_optimizations");
   }

   /** Whether Fixed Trees does what the switch says. Beside a mod that makes new chunks in its own way it never does. */
   static boolean areTreesFixed() {
      return whyNoFixedTrees().isEmpty() && Optimizations.isWanted("generation.fixed_trees");
   }

   static String whyNoFixedTrees() {
      return whyNoFixedTrees(FabricLoader.getInstance()::isModLoaded);
   }

   static String whyNoFixedTrees(Predicate<String> isLoaded) {
      String mod = FixedTrees.besides(isLoaded);
      return mod == null ? "" : Words.ours("uranium.quality.fixed_trees.beside", Optimizations.nameOf(mod));
   }

   static final class HowFar implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)Range.step() / (Range.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         Range.choose((int)Math.round(fraction * (Range.steps() - 1)));
      }

      @Override
      public String text() {
         return Range.blocks() == 30000000
            ? I18n.get("uranium.quality.range.border")
            : Words.ours("uranium.quality.blocks", String.format(Locale.ROOT, "%,d", Range.blocks()));
      }
   }

   static final class HowHazy implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)Haze.step() / (Haze.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         Haze.choose((int)Math.round(fraction * (Haze.steps() - 1)));
      }

      @Override
      public String text() {
         return switch (Haze.step()) {
            case 0 -> CommonComponents.OPTION_OFF.getString();
            case 1 -> I18n.get("uranium.quality.distant_haze.1");
            default -> I18n.get("uranium.quality.distant_haze.2");
         };
      }
   }

   static final class HowFarClouds implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)CloudRange.step() / (CloudRange.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         CloudRange.choose((int)Math.round(fraction * (CloudRange.steps() - 1)));
      }

      @Override
      public String text() {
         return I18n.get("uranium.quality.cloud_range." + CloudRange.step());
      }
   }

   static final class HowHigh implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)CloudHeight.step() / (CloudHeight.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         CloudHeight.choose((int)Math.round(fraction * (CloudHeight.steps() - 1)));
      }

      @Override
      public String text() {
         return CloudHeight.blocks() == 0
            ? I18n.get("uranium.quality.cloud_height.world")
            : Words.ours("uranium.quality.blocks", String.format(Locale.ROOT, "%,d", CloudHeight.blocks()));
      }
   }

   static final class HowFine implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)Detail.step() / (Detail.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         Detail.choose((int)Math.round(fraction * (Detail.steps() - 1)));
      }

      @Override
      public String text() {
         return I18n.get(switch (Detail.step()) {
            case 0 -> "uranium.quality.detail.0";
            case 1 -> "uranium.quality.detail.1";
            case 2 -> "uranium.quality.detail.2";
            case 3 -> "uranium.quality.detail.3";
            default -> "uranium.quality.detail.4";
         });
      }
   }

   static final class HowMuchStored implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)PieceStore.step() / (PieceStore.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         PieceStore.choose((int)Math.round(fraction * (PieceStore.steps() - 1)));
      }

      @Override
      public String text() {
         int megabytes = PieceStore.megabytes();
         return megabytes == 0 ? CommonComponents.OPTION_OFF.getString() : megabytes < 1024 ? megabytes + " MB" : megabytes / 1024 + " GB";
      }
   }

   static final class HowMuchWork implements Slider.Setting {
      @Override
      public double fraction() {
         return (double)Workload.step() / (Workload.steps() - 1);
      }

      @Override
      public void set(double fraction) {
         Workload.choose((int)Math.round(fraction * (Workload.steps() - 1)));
      }

      @Override
      public String text() {
         return Workload.percent() + "%";
      }
   }
}
