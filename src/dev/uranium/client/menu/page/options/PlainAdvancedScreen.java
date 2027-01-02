package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.BlendedLand;
import dev.uranium.client.distant.CalmLand;
import dev.uranium.client.distant.Detail;
import dev.uranium.client.distant.LandShading;
import dev.uranium.client.distant.NightLights;
import dev.uranium.client.distant.PieceStore;
import dev.uranium.client.distant.SoftChanges;
import dev.uranium.client.distant.Workload;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.LandBuildings;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Shapes;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** Every setting of distant land on its own, in Minecraft's look. */
public final class PlainAdvancedScreen extends PlainSettingsScreen {
   public PlainAdvancedScreen(@Nullable Screen parent, Options options) {
      super(parent, options, Component.translatable("uranium.quality.advanced"));
   }

   @Override
   protected void addOptions() {
      this.small(
         this.slider("uranium.quality.detail", Detail.steps(), new DistantSettings.HowFine(), PlainSettingsScreen::whyNoLand),
         this.slider("uranium.quality.processor", Workload.steps(), new DistantSettings.HowMuchWork(), PlainSettingsScreen::whyNoLand)
      );
      this.small(
         this.part("uranium.quality.exact_buildings", LandBuildings.NAME, Optimizations.isWanted(LandBuildings.NAME), PlainSettingsScreen::whyNoLand),
         this.part("uranium.quality.real_shapes", Shapes.NAME, Optimizations.isWanted(Shapes.NAME), () -> whyNoLand().isEmpty() ? DistantSettings.whyNoShapes() : whyNoLand())
      );
      this.small(
         this.toggle("uranium.quality.shading", Shading.isOn(), LandShading::turn, PlainSettingsScreen::whyNoLand),
         this.toggle("uranium.quality.night_lights", Lamps.isOn(), NightLights::turn, PlainSettingsScreen::whyNoLand)
      );
      this.small(
         this.toggle("uranium.quality.calm", CalmColors.isOn(), CalmLand::turn, PlainSettingsScreen::whyNoLand),
         this.toggle("uranium.quality.blended", BlendedColors.isOn(), BlendedLand::turn, PlainSettingsScreen::whyNoLand)
      );
      this.small(
         this.toggle("uranium.quality.soft", SoftChanges.isOn(), SoftChanges::turn, PlainSettingsScreen::whyNoLand),
         Setting.ofMinecraft(this.options.chunkSectionFadeInTime())
      );
      this.big(this.slider("uranium.quality.stored", PieceStore.steps(), new DistantSettings.HowMuchStored(), PlainSettingsScreen::whyNoLand));
   }
}
