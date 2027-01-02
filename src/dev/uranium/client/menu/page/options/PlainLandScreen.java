package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.distant.Range;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** What most players change about distant land, in Minecraft's look; the rest is on PlainAdvancedScreen. LandPage is the same in Uranium's. */
public final class PlainLandScreen extends PlainSettingsScreen {
   public PlainLandScreen(@Nullable Screen parent, Options options) {
      super(parent, options, Component.translatable("uranium.quality.land"));
   }

   @Override
   protected void addOptions() {
      this.big(this.toggle("uranium.quality.distant", DistantLand.isOn(), DistantLand::turn, PlainSettingsScreen::whyLandIsMissing));
      if (DistantLand.isOn() && !DistantSettings.remark().isEmpty()) {
         // Not a heading: those have one line, and in a small window this one doesn't fit.
         int width = this.list.getRowWidth();
         this.list.addBig(new MultiLineTextWidget(Component.literal(DistantSettings.remark()), this.font) {
            /** The list puts it at the left of the row, and it is only as wide as its longest line. */
            @Override
            public void setX(int x) {
               super.setX(x + (width - this.getWidth()) / 2);
            }
         }.setMaxWidth(width).setCentered(true));
         if (DistantSettings.isAboutZgc()) {
            this.list.addBig(Button.builder(Component.translatable("uranium.land.zgc.how"), pressed -> DistantSettings.explainZgc(this))
               .tooltip(Tooltip.create(Component.translatable("uranium.land.zgc.how.tip")))
               .build());
         }
      }

      this.list.addBig(this.slider(Joined.quality(), PlainSettingsScreen::whyNoLand));
      // "Distant Range: 100,000 blocks" is a little too long for half a row.
      this.big(this.slider("uranium.quality.range", Range.steps(), new DistantSettings.HowFar(), PlainSettingsScreen::whyNoLand));
      this.list.addSmall(this.cycle(Joined.buildings(), PlainSettingsScreen::whyNoLand), this.cycle(Joined.colors(), PlainSettingsScreen::whyNoLand));
      // New chunks appear softly without distant land too.
      this.small(
         this.cycle(Joined.fadeIn(this.options), () -> ""),
         this.part("uranium.quality.fixed_trees", "generation.fixed_trees", DistantSettings.areTreesFixed(), DistantSettings::whyNoFixedTrees)
      );
      this.list.addSmall(
         this.link("uranium.quality.sky", () -> new PlainSkyScreen(this, this.options)),
         this.link("uranium.quality.advanced", () -> new PlainAdvancedScreen(this, this.options))
      );
   }
}
