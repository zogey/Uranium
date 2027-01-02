package dev.uranium.client.menu.page.options;

import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.preview.PreviewedScreen;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.sky.Fog;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * One of Uranium's pages of settings in Minecraft's look. Each row knows why it is locked, and says it before its description. What needs a restart is said
 * once, in Minecraft's red line under the title.
 */
abstract class PlainSettingsScreen extends PreviewedScreen {
   private static final int RED = -2142128;
   private final LinearLayout header = LinearLayout.vertical().spacing(2);
   private final List<Row> rows = new ArrayList<>();
   private final List<Runnable> joined = new ArrayList<>();
   private @Nullable StringWidget notice;

   PlainSettingsScreen(@Nullable Screen parent, Options options, Component title) {
      super(parent, options, title);
   }

   /** whyLocked: nothing while it can be changed. */
   private record Row(AbstractWidget widget, Supplier<@Nullable Tooltip> usual, Supplier<String> whyLocked) {
      void refresh() {
         String why = this.whyLocked.get();
         this.widget.active = why.isEmpty();
         this.widget.setTooltip(remark(why, this.usual.get()));
      }
   }

   /** A setting on its way to the list: its name, for the pictures too, Minecraft's kind of setting, why it is locked, and what to say before its description. */
   protected record Setting(String key, OptionInstance<?> option, Supplier<String> whyLocked, Supplier<String> remark) {
      Setting(String key, OptionInstance<?> option, Supplier<String> whyLocked) {
         this(key, option, whyLocked, () -> "");
      }

      /** One of Minecraft's own: always open, with Minecraft's words. */
      static Setting ofMinecraft(OptionInstance<?> option) {
         return new Setting("", option, () -> "");
      }

      Setting with(Supplier<String> remark) {
         return new Setting(this.key, this.option, this.whyLocked, remark);
      }
   }

   @Override
   protected void addTitle() {
      this.header.defaultCellSetting().alignHorizontallyCenter().alignVerticallyMiddle();
      this.header.addChild(new StringWidget(this.title, this.font));
      this.notice = this.header.addChild(new StringWidget(Component.empty(), this.font).setMaxWidth(310));
      this.write("");
      this.layout.addToHeader(this.header);
   }

   /** What the player should know now, such as that something wasn't saved. Else whether a restart is waited for. */
   protected final void say(String text) {
      this.write(text);
      this.repositionElements();
   }

   private void write(String text) {
      String shown = text.isEmpty() && Optimizations.needsRestart() ? Words.ours("uranium.optimizations.restart") : text;
      this.notice.setMessage(Component.literal(shown).withColor(RED));
      this.notice.setVisible(!shown.isEmpty());
   }

   protected final void heading(String key) {
      this.list.addHeader(Component.translatable(key).withStyle(ChatFormatting.UNDERLINE, ChatFormatting.BOLD));
   }

   protected final void small(Setting left, Setting right) {
      this.list.addSmall(left.option, right.option);
      this.watch(left);
      this.watch(right);
   }

   /** One of ours and one of Minecraft's kind in one row. Minecraft's list asks only for the setting at the left, so this one is watched by its widget. */
   protected final void small(AbstractWidget left, Setting right) {
      AbstractWidget widget = right.option.createButton(this.options);
      this.list.addSmall(left, widget);
      this.watch(right, widget);
   }

   protected final void big(Setting setting) {
      this.list.addBig(setting.option);
      this.watch(setting);
   }

   private void watch(Setting setting) {
      this.watch(setting, this.list.findOption(setting.option));
   }

   private void watch(Setting setting, AbstractWidget widget) {
      Tooltip usual = widget.tooltip.get();
      if (!setting.key.isEmpty()) {
         this.rows.add(new Row(widget, () -> remark(setting.remark.get(), usual), setting.whyLocked));
         this.preview(setting.key, widget);
      }
   }

   protected final Setting toggle(String key, boolean now, Consumer<Boolean> turn, Supplier<String> whyLocked) {
      return new Setting(key, PlainVideoScreen.toggle(key, now, on -> {
         turn.accept(on);
         this.refresh();
      }), whyLocked);
   }

   /** For a switch on the same page as a joined setting that changes it too: it shows what is saved now. */
   protected final void follow(OptionInstance<Boolean> option, BooleanSupplier now) {
      this.joined.add(() -> {
         option.set(now.getAsBoolean());
         this.list.resetOption(option);
      });
   }

   /** A part of Uranium that works after a restart. */
   protected final Setting part(String key, String id, boolean now, Supplier<String> whyLocked) {
      return this.toggle(key, now, on -> this.say(Optimizations.choose(id, on)), whyLocked);
   }

   protected final Setting slider(String key, int steps, Slider.Setting setting, Supplier<String> whyLocked) {
      return new Setting(key, PlainVideoScreen.slider(key, steps - 1, setting), whyLocked);
   }

   /** One setting in front of several, as a button that goes around its steps. */
   protected final AbstractWidget cycle(Joined setting, Supplier<String> whyLocked) {
      JoinedControl.Cycle button = new JoinedControl.Cycle(setting, this::chosen);
      this.watch(setting, button.widget(), button::show, whyLocked);
      return button.widget();
   }

   protected final AbstractWidget slider(Joined setting, Supplier<String> whyLocked) {
      JoinedControl.Handle slider = new JoinedControl.Handle(setting, this::chosen);
      this.watch(setting, slider, slider::show, whyLocked);
      return slider;
   }

   private void watch(Joined setting, AbstractWidget widget, Runnable show, Supplier<String> whyLocked) {
      this.joined.add(show);
      this.rows.add(new Row(widget, () -> Tooltip.create(Component.literal(setting.tip())), () -> {
         String why = whyLocked.get();
         return why.isEmpty() ? setting.whyLocked() : why;
      }));
      this.preview(setting.key(), widget);
   }

   private void chosen(String text) {
      this.say(text);
      this.refresh();
   }

   /** A button to a page further on, with the words key.button and key.tip. */
   protected final Button link(String key, Supplier<Screen> page) {
      return Button.builder(Component.translatable(key + ".button"), pressed -> this.minecraft.gui.setScreen(page.get()))
         .tooltip(Tooltip.create(Component.translatable(key + ".tip")))
         .build();
   }

   /** Two settings can stand for the same one, and one can lock others: after each choice every row looks at what is saved. */
   protected final void refresh() {
      this.joined.forEach(Runnable::run);
      this.rows.forEach(Row::refresh);
   }

   /** Comes after added when the page opens. */
   @Override
   protected void init() {
      super.init();
      this.refresh();
   }

   /** When the player comes back from a page further on, everything is there already and may have changed. */
   @Override
   public void added() {
      super.added();
      if (this.notice != null) {
         this.say("");
         this.refresh();
      }
   }

   /** A remark, if there is one, before the description. */
   static @Nullable Tooltip remark(String remark, @Nullable Tooltip usual) {
      if (remark.isEmpty()) {
         return usual;
      }

      Component first = Component.literal(remark).withStyle(ChatFormatting.GRAY);
      return Tooltip.create(usual == null ? first : Component.empty().append(first).append("\n").append(usual.messages.getFirst()));
   }

   static String whyLandIsMissing() {
      return DistantSettings.whyMissing();
   }

   /** Why nothing about distant land can be changed now, or nothing. */
   static String whyNoLand() {
      String missing = whyLandIsMissing();
      return missing.isEmpty() ? DistantSettings.whyLocked() : missing;
   }

   /** The switch as it is in the menu, "Horizon Fog: OFF", or nothing. */
   static String whyNoFog() {
      return Fog.isOn() ? "" : Options.genericValueLabel(Component.translatable("uranium.quality.haze"), CommonComponents.OPTION_OFF).getString();
   }
}
