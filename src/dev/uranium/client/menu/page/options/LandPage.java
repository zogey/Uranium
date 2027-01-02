package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.distant.Range;
import dev.uranium.client.menu.layout.Arrangement;
import dev.uranium.client.menu.layout.Rows;
import dev.uranium.client.menu.page.Make;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.widget.Widget;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

/** Distant land in a few settings, everything else about it is on LandAdvancedPage. PlainLandScreen is the same in Minecraft's look. */
public final class LandPage extends SettingsPage {
   public LandPage(@Nullable Screen parent) {
      super("uranium.quality.land", "uranium.quality.land", parent);
   }

   @Override
   protected boolean hasPreviews() {
      return true;
   }

   @Override
   protected Screen vanilla() {
      return new PlainLandScreen(this.parent, this.options);
   }

   @Override
   protected Arrangement arrange(List<Widget> rows) {
      // An odd number of settings: then the switch for all of them stands above the others, and no row is half empty.
      return new Rows(rows, rows.size() % 2 != 0);
   }

   @Override
   protected void addRows(List<Widget> rows) {
      Widget distant = Make.toggle("uranium.quality.distant", "uranium.quality.distant", DistantLand::isOn, DistantLand::turn)
         .lockedBecause(DistantSettings::whyMissing);
      String usual = distant.tip();
      // Too long for a row, and this one is chosen when the page opens.
      rows.add(distant.withTip(() -> {
         String remark = DistantLand.needsVulkan() ? DistantSettings.whyMissing() : DistantSettings.remark();
         return remark.isEmpty() ? usual : remark;
      }));
      if (DistantSettings.isAboutZgc()) {
         rows.add(Make.link("uranium.land.zgc.how", "uranium.land.zgc.how", () -> DistantSettings.explainZgc(this)));
      }

      rows.add(LandRows.slider(Joined.quality(), this.menu).lockedBecause(DistantSettings::whyLocked));
      rows.add(LandRows.slider("uranium.quality.range", Range.steps(), new DistantSettings.HowFar()).lockedBecause(DistantSettings::whyLocked));
      Joined buildings = Joined.buildings();
      rows.add(LandRows.cycle(buildings, this.menu).lockedBecause(() -> DistantSettings.whyLocked().isEmpty() ? buildings.whyLocked() : DistantSettings.whyLocked()));
      rows.add(LandRows.cycle(Joined.colors(), this.menu).lockedBecause(DistantSettings::whyLocked));
      rows.add(LandRows.cycle(Joined.fadeIn(this.options), this.menu));
      rows.add(
         Make.toggle(
            "uranium.quality.fixed_trees",
            "uranium.quality.fixed_trees",
            DistantSettings::areTreesFixed,
            on -> this.menu.notice(Optimizations.choose("generation.fixed_trees", on))
         ).lockedBecause(DistantSettings::whyNoFixedTrees)
      );
      rows.add(this.link("uranium.quality.sky", "uranium.quality.sky", () -> new SkyPage(this)));
      rows.add(this.link("uranium.quality.advanced", "uranium.quality.advanced", () -> new LandAdvancedPage(this)));
   }
}
