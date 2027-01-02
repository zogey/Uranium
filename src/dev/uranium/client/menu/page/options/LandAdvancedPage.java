package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.BlendedLand;
import dev.uranium.client.distant.CalmLand;
import dev.uranium.client.distant.Detail;
import dev.uranium.client.distant.LandShading;
import dev.uranium.client.distant.NightLights;
import dev.uranium.client.distant.PieceStore;
import dev.uranium.client.distant.SoftChanges;
import dev.uranium.client.distant.Workload;
import dev.uranium.client.menu.page.Make;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.widget.Widget;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.LandBuildings;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Shapes;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;

/** Every single setting of distant land that LandPage joins, and those that few need. */
public final class LandAdvancedPage extends SettingsPage {
   public LandAdvancedPage(Screen parent) {
      super("uranium.quality.advanced", "uranium.quality.advanced", parent);
   }

   @Override
   protected boolean hasPreviews() {
      return true;
   }

   @Override
   protected Screen vanilla() {
      return new PlainAdvancedScreen(this.parent, this.options);
   }

   @Override
   protected void addRows(List<Widget> rows) {
      rows.add(LandRows.slider("uranium.quality.detail", Detail.steps(), new DistantSettings.HowFine()).lockedBecause(DistantSettings::whyLocked));
      rows.add(LandRows.slider("uranium.quality.processor", Workload.steps(), new DistantSettings.HowMuchWork()).lockedBecause(DistantSettings::whyLocked));
      rows.add(LandRows.slider("uranium.quality.stored", PieceStore.steps(), new DistantSettings.HowMuchStored()).lockedBecause(DistantSettings::whyLocked));
      rows.add(toggle("uranium.quality.exact_buildings", () -> Optimizations.isWanted(LandBuildings.NAME), on -> this.choose(LandBuildings.NAME, on)));
      rows.add(
         toggle("uranium.quality.real_shapes", () -> Optimizations.isWanted(Shapes.NAME), on -> this.choose(Shapes.NAME, on))
            .lockedBecause(() -> DistantSettings.whyLocked().isEmpty() ? DistantSettings.whyNoShapes() : DistantSettings.whyLocked())
      );
      rows.add(toggle("uranium.quality.shading", Shading::isOn, LandShading::turn));
      rows.add(toggle("uranium.quality.night_lights", Lamps::isOn, NightLights::turn));
      rows.add(toggle("uranium.quality.calm", CalmColors::isOn, CalmLand::turn));
      rows.add(toggle("uranium.quality.blended", BlendedColors::isOn, BlendedLand::turn));
      rows.add(toggle("uranium.quality.soft", SoftChanges::isOn, SoftChanges::turn));
      rows.add(
         this.settings
            .slider("uranium.quality.chunk_fade", this.options.chunkSectionFadeInTime(), Settings.Scale.number(0.0, 2.0, 0.25), LandAdvancedPage::fade)
      );
   }

   /** These two work after a restart. */
   private void choose(String id, boolean on) {
      this.menu.notice(Optimizations.choose(id, on));
   }

   private static Widget toggle(String key, BooleanSupplier now, Consumer<Boolean> turn) {
      return Make.toggle(key, key, now, turn::accept).lockedBecause(DistantSettings::whyLocked);
   }

   private static String fade(double seconds) {
      return seconds == 0.0 ? Words.afterColon(I18n.get("options.chunkFade.none")) : Settings.seconds(seconds);
   }
}
