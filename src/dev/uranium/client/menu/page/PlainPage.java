package dev.uranium.client.menu.page;

import dev.uranium.client.menu.preview.PreviewedScreen;
import dev.uranium.client.menu.widget.Fact;
import dev.uranium.client.menu.widget.Heading;
import dev.uranium.client.menu.widget.MenuItem;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.menu.widget.Widget;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/** One of the simple pages, such as the developer menu, with Minecraft's own buttons. The rows and what they do stay those of the page. */
public final class PlainPage extends PreviewedScreen {
   private final Page page;
   private final Map<Widget, AbstractWidget> rows = new LinkedHashMap<>();
   private final LinearLayout header = LinearLayout.vertical().spacing(2);
   private StringWidget notice;

   public PlainPage(Page page) {
      super(page.parent, Minecraft.getInstance().options, page.getTitle());
      this.page = page;
   }

   public static boolean shows(@Nullable Screen screen, Class<? extends Page> type) {
      return screen instanceof PlainPage plain && type.isInstance(plain.page);
   }

   @Override
   protected void addTitle() {
      this.header.defaultCellSetting().alignHorizontallyCenter().alignVerticallyMiddle();
      this.header.addChild(new StringWidget(this.title, this.font));
      this.notice = this.header.addChild(new StringWidget(Component.empty(), this.font).setMaxWidth(310));
      this.layout.addToHeader(this.header);
   }

   @Override
   protected void addOptions() {
      this.page.init(this.width, this.height);
      this.page.added();
      List<AbstractWidget> waiting = new ArrayList<>();

      for (Widget widget : this.page.menu().widgets()) {
         if (widget instanceof Heading || widget instanceof Fact) {
            this.list.addSmall(waiting);
            waiting.clear();
            Component text = message(widget);
            this.list.addBig(new StringWidget(text, this.font));
         } else if (!(widget instanceof MenuItem)) {
            AbstractWidget row = widget instanceof Slider slider ? new Row(slider) : this.button(widget, 150);
            this.rows.put(widget, row);
            waiting.add(row);
         }
      }

      this.list.addSmall(waiting);
   }

   @Override
   protected void addFooter() {
      List<Widget> items = this.page.menu().widgets().stream().filter(MenuItem.class::isInstance).toList();
      LinearLayout footer = this.layout.addToFooter(LinearLayout.horizontal().spacing(8));
      items.forEach(item -> footer.addChild(this.button(item, items.size() == 1 ? 200 : 150)));
   }

   private AbstractWidget button(Widget widget, int width) {
      Button button = Button.builder(message(widget), pressed -> {
         widget.use(this.page.menu());
         this.refresh();
      }).width(width).build();
      if (!widget.tip().isEmpty()) {
         button.setTooltip(Tooltip.create(Component.literal(widget.tip())));
      }

      return button;
   }

   private static Component message(Widget widget) {
      Component label = Component.literal(widget.label());
      return widget.value().isEmpty() ? label : CommonComponents.optionNameValue(label, Component.literal(widget.value()));
   }

   private void refresh() {
      this.page.menu().refresh();
      this.rows.forEach((widget, row) -> row.setMessage(message(widget)));
      String text = this.page.menu().notice();
      if (!this.notice.getMessage().getString().equals(text)) {
         this.notice.setMessage(Component.literal(text));
         this.notice.setVisible(!text.isEmpty());
         this.repositionElements();
      }
   }

   @Override
   public void tick() {
      super.tick();
      this.refresh();
   }

   @Override
   public void removed() {
      super.removed();
      this.page.removed();
   }

   @Override
   public void onClose() {
      this.page.onClose();
   }

   private final class Row extends AbstractSliderButton {
      private final Slider slider;

      private Row(Slider slider) {
         super(0, 0, 150, 20, message(slider), slider.fraction());
         this.slider = slider;
         if (!slider.tip().isEmpty()) {
            this.setTooltip(Tooltip.create(Component.literal(slider.tip())));
         }
      }

      @Override
      protected void updateMessage() {
         PlainPage.this.refresh();
      }

      @Override
      protected void applyValue() {
         this.slider.drag(PlainPage.this.page.menu(), this.value);
      }
   }
}
