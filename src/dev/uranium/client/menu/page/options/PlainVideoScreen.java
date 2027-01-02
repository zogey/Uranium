package dev.uranium.client.menu.page.options;

import dev.uranium.client.developer.Developer;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.menu.page.MenuStyle;
import dev.uranium.client.menu.page.Swap;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.page.developer.DeveloperPage;
import dev.uranium.client.menu.preview.PreviewedScreen;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.view.Fullbright;
import dev.uranium.client.view.GuiSize;
import dev.uranium.client.view.SmoothEdges;
import dev.uranium.module.MenuChoice;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** Uranium's settings in Minecraft's own look, for players who don't use Uranium's menus. */
public final class PlainVideoScreen extends PreviewedScreen {
   private @Nullable Button optimizations;

   public PlainVideoScreen(@Nullable Screen parent, Options options) {
      super(parent, options, Component.translatable("uranium.settings"));
   }

   @Override
   protected void addOptions() {
      OptionInstance<Boolean> fullbright = toggle("uranium.video.fullbright", Fullbright.isOn(), Fullbright::turn);
      Button land = Button.builder(Component.translatable("uranium.quality.land"), button -> this.open(new PlainLandScreen(this, this.options))).build();
      if (!DistantLand.isAvailable()) {
         land.setTooltip(Tooltip.create(Component.literal(DistantSettings.whyMissing())));
      }

      Button sky = Button.builder(Component.translatable("uranium.quality.sky.button"), button -> this.open(new PlainSkyScreen(this, this.options))).build();
      sky.setTooltip(Tooltip.create(Component.translatable("uranium.quality.sky.tip")));
      this.list.addSmall(land, sky);
      OptionInstance<Boolean> smooth = toggle("uranium.quality.smooth_edges", SmoothEdges.isOn(), SmoothEdges::turn);
      this.list.addSmall(smooth, fullbright);
      this.preview("uranium.quality.smooth_edges", this.list.findOption(smooth));
      this.lockUnless(Fullbright.isAvailable(), "view.fullbright", fullbright);
      OptionInstance<Integer> size = GuiSize.isAvailable() ? guiSize() : this.options.guiScale();
      this.list.addSmall(size.createButton(this.options), size, styleButton(this));
      Button keys = Button.builder(Component.translatable("controls.keybinds"), button -> this.open(new KeyBindsScreen(this, this.options))).build();
      keys.setTooltip(Tooltip.create(Component.translatable("uranium.settings.keys.tip")));
      Button developer = Button.builder(Component.translatable("uranium.settings.developer"), button -> this.open(Swap.fitting(new DeveloperPage(this)))).build();
      developer.active = Developer.isAvailable();
      developer.setTooltip(Tooltip.create(developer.active ? Component.translatable("uranium.settings.developer.tip") : Component.literal(Optimizations.whyOff("view.developer"))));
      this.list.addSmall(keys, developer);
      this.optimizations = Button.builder(Component.empty(), button -> this.open(new PlainOptimizationsScreen(this, this.options))).build();
      this.optimizations.setTooltip(Tooltip.create(Component.translatable("uranium.settings.optimizations.tip")));
      this.list.addBig(this.optimizations);
      this.showSummary();
   }

   /** The switch between Uranium's menus and Minecraft's, for Minecraft's screens. */
   public static Button styleButton(OptionsSubScreen screen) {
      Button button = Button.builder(Component.empty(), pressed -> {
         Swap.changeStyle(!MenuStyle.isUraniumChosen(), screen.lastScreen);
      }).build();
      button.setMessage(
         Options.genericValueLabel(
            Component.translatable("uranium.video.style"),
            Component.translatable(MenuStyle.isUraniumChosen() ? "uranium.video.style.uranium" : "uranium.video.style.minecraft")
         )
      );
      button.active = MenuStyle.canBeUranium();
      button.setTooltip(
         Tooltip.create(
            !button.active
               ? Component.literal(Optimizations.whyOff(MenuChoice.PART))
               : (MenuStyle.needsRestart() ? Component.translatable("uranium.optimizations.restart") : Component.translatable("uranium.video.style.tip"))
         )
      );
      return button;
   }

   /** Written again whenever the player comes back from the list of optimizations. */
   private void showSummary() {
      if (this.optimizations != null) {
         this.optimizations
            .setMessage(
               CommonComponents.optionNameValue(Component.translatable("uranium.performance.optimizations"), Component.literal(Optimizations.summary()))
            );
      }
   }

   private void open(Screen screen) {
      this.minecraft.gui.setScreen(screen);
   }

   private void lockUnless(boolean available, String module, OptionInstance<?>... options) {
      if (!available) {
         for (OptionInstance<?> option : options) {
            AbstractWidget widget = this.list.findOption(option);
            widget.active = false;
            widget.setTooltip(Tooltip.create(Component.literal(Optimizations.whyOff(module))));
         }
      }
   }

   private static <T> OptionInstance.TooltipSupplier<T> tip(String key) {
      return Language.getInstance().has(key + ".tip") ? OptionInstance.cachedConstantTooltip(Component.translatable(key + ".tip")) : OptionInstance.noTooltip();
   }

   static OptionInstance<Boolean> toggle(String key, boolean now, Consumer<Boolean> turn) {
      return OptionInstance.createBoolean(key, tip(key), now, turn::accept);
   }

   /** The same steps as on Uranium's page. */
   static OptionInstance<Integer> slider(String key, int last, Slider.Setting setting) {
      return slider(key, last, (int)Math.round(setting.fraction() * last), true, place -> setting.set((double)place / last), place -> setting.text());
   }

   private static OptionInstance<Integer> guiSize() {
      GuiSizeSlider size = new GuiSizeSlider();
      int last = size.steps();
      String auto = Component.translatable("options.guiScale.auto").getString();
      // Not at once: the slider would run away from the mouse when everything on the screen gets another size.
      return slider(
         Words.areOurs() ? "uranium.video.gui_scale" : "options.guiScale",
         last,
         (int)Math.round(size.fraction() * last),
         false,
         place -> size.set((double)place / last),
         place -> size.textOf(size.at((double)place / last), auto)
      );
   }

   private static OptionInstance<Integer> slider(String key, int last, int now, boolean atOnce, Consumer<Integer> choose, IntFunction<String> text) {
      return new OptionInstance<>(
         key,
         tip(key),
         (caption, place) -> Options.genericValueLabel(caption, Component.literal(text.apply(place))),
         new OptionInstance.IntRange(0, last, atOnce),
         now,
         choose::accept
      );
   }

   @Override
   public void added() {
      super.added();
      this.showSummary();
   }

   @Override
   public void removed() {
      super.removed();
      GuiSize.save();
   }
}
