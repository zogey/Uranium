package dev.uranium.client.menu.state;

import dev.uranium.client.menu.layout.Arrangement;
import dev.uranium.client.menu.layout.Centred;
import dev.uranium.client.menu.layout.Frame;
import dev.uranium.client.menu.text.Lines;
import dev.uranium.client.menu.text.TextWidth;
import dev.uranium.client.menu.widget.FigureView;
import dev.uranium.client.menu.widget.Host;
import dev.uranium.client.menu.widget.KeyBind;
import dev.uranium.client.menu.widget.MenuItem;
import dev.uranium.client.menu.widget.PackEntry;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.menu.widget.Sound;
import dev.uranium.client.menu.widget.TextField;
import dev.uranium.client.menu.widget.Widget;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class Menu implements Host {
   private static final int WHEEL_STEP = 18;
   private static final int FOCUS_MARGIN = 6;
   private static final double CLICK_TOLERANCE = 5.0;
   private static final int ICON_MIDDLE = 12;
   private static final int PULL = 3;
   public static final int TIP_LINE = 10;
   private static final int TIP_MARGIN = 12;
   private static final int FREE_TIP_LINES = 2;
   private final Session session;
   private final TextWidth font;
   private Frame frame = new Frame(320, 240);
   private @Nullable Arrangement content;
   private List<MenuItem> footer = List.of();
   private List<Widget> widgets = List.of();
   private @Nullable Widget focused;
   private int contentHeight;
   private double scroll;
   private int maxScroll;
   private double age = 9.0;
   private double sinceFocus = 9.0;
   private String notice = "";
   private String brokenTip = "";
   private int tipWidth;
   /** The preview shows the description beside its picture: the rows keep the whole view. */
   private boolean isTipElsewhere;
   private List<String> tipLines = List.of();
   private List<String> shownTip = List.of();
   private List<String> shownTipOf = List.of();
   private int shownTipMost;
   private @Nullable KeyBind listening;
   private @Nullable TextField editing;
   private Menu.@Nullable Grip dragged;
   private @Nullable FigureView turned;
   private Menu.@Nullable Press press;

   public Menu(Session session, TextWidth font) {
      this.session = session;
      this.font = font;
   }

   public void show(Arrangement content, List<MenuItem> footer) {
      List<Widget> before = this.widgets;
      this.content = content;
      this.footer = footer;
      List<Widget> all = new ArrayList<>(content.widgets());
      all.addAll(footer);
      this.widgets = List.copyOf(all);

      for (Widget widget : this.widgets) {
         Widget earlier = find(before, widget.id());
         if (earlier != null && earlier != widget) {
            widget.takeOver(earlier);
         }
      }

      Widget same = this.focused == null ? null : find(this.widgets, this.focused.id());
      this.focused = same != null && same.canFocus() ? same : FocusSearch.after(this.widgets, null, 1);
      if (this.listening != null) {
         this.listening = null;
      }

      if (this.press != null && this.press.widget != null) {
         this.press.widget = find(this.widgets, this.press.widget.id());
      }

      if (this.editing != null) {
         TextField earlier = this.editing;
         earlier.setEditing(false);
         this.editing = find(this.widgets, earlier.id()) instanceof TextField field ? field : null;
         if (this.editing != null) {
            this.editing.setEditing(true);
         }
      }

      this.arrange();
   }

   private static @Nullable Widget find(List<Widget> widgets, String id) {
      for (Widget widget : widgets) {
         if (widget.id().equals(id)) {
            return widget;
         }
      }

      return null;
   }

   public void resize(Frame frame) {
      if (!frame.equals(this.frame)) {
         this.frame = frame;
         this.arrange();
         this.keepInView();
      }
   }

   private void arrange() {
      if (this.content != null) {
         this.contentHeight = this.content.arrange(this.frame, this.font);
         if (!this.footer.isEmpty()) {
            Centred.footer(this.frame, this.footer, this.font);
         }

         this.maxScroll = Math.max(0, this.contentHeight - this.frame.viewHeight());
         this.refresh();
         this.scrollTo(this.scroll);
      }
   }

   private void scrollTo(double scroll) {
      int lower = (int)Math.round(Math.max(0, this.frame.viewHeight() - this.contentHeight) * 0.3);
      int behindTip = this.frame.viewBottom() - this.viewBottom();
      int furthest = behindTip == 0 ? this.maxScroll : Math.max(this.maxScroll, lower + this.contentHeight - this.frame.viewHeight() + behindTip);
      this.scroll = Math.clamp(scroll, 0.0, furthest);
      int offset = this.frame.viewTop() + lower - (int)Math.round(this.scroll);

      for (Widget widget : this.widgets) {
         widget.scrollTo(widget.isStaying() ? this.frame.viewTop() + lower : offset);
      }
   }

   public void refresh() {
      for (Widget widget : this.widgets) {
         widget.refresh(this.font);
      }
   }

   public void open() {
      this.open(0.0);
   }

   public void open(double delay) {
      this.age = -delay;
      this.sinceFocus = -delay;
      this.notice = "";
      this.dragged = null;
      this.press = null;
      this.stopListening();
      this.stopEditing();
   }

   public void settle() {
      this.age = 9.0;
      this.sinceFocus = 9.0;

      for (Widget widget : this.widgets) {
         widget.advance(9.0, widget == this.focused, false);
      }
   }

   public void advance(double seconds) {
      this.session.advance(seconds);
      this.age += seconds;
      this.sinceFocus += seconds;
      boolean motion = this.session.hasMotion();

      for (int i = 0; i < this.widgets.size(); i++) {
         Widget widget = this.widgets.get(i);
         widget.advance(seconds, widget == this.focused, motion);
      }
   }

   public Session session() {
      return this.session;
   }

   public Frame frame() {
      return this.frame;
   }

   public List<Widget> widgets() {
      return this.widgets;
   }

   public @Nullable Widget focused() {
      return this.focused;
   }

   public @Nullable Widget find(String id) {
      return find(this.widgets, id);
   }

   public @Nullable FigureView figure() {
      for (int i = 0; i < this.widgets.size(); i++) {
         if (this.widgets.get(i) instanceof FigureView figure) {
            return figure;
         }
      }

      return null;
   }

   public double age() {
      return this.session.hasMotion() ? this.age : 9.0;
   }

   public double sinceFocus() {
      return this.session.hasMotion() ? this.sinceFocus : 9.0;
   }

   public double scroll() {
      return this.scroll;
   }

   public int maxScroll() {
      return this.maxScroll;
   }

   public String notice() {
      return this.notice;
   }

   public String tip() {
      return this.notice.isEmpty() && this.focused != null ? this.focused.tip() : this.notice;
   }

   public List<String> tipLines() {
      List<String> all = this.allTipLines();
      int most = 2 + Math.max(2, (this.frame.viewHeight() - 60) / 10);
      if (all != this.shownTipOf || most != this.shownTipMost) {
         this.shownTipOf = all;
         this.shownTipMost = most;
         this.shownTip = all;
         if (all.size() > most) {
            this.shownTip = new ArrayList<>(all.subList(0, most - 1));
            this.shownTip.add(Lines.clip(all.get(most - 1) + "...", this.tipWidth, this.font));
         }
      }

      return this.shownTip;
   }

   private List<String> allTipLines() {
      String now = this.tip();
      int width = this.frame.width() - 24;
      if (width != this.tipWidth || !now.equals(this.brokenTip)) {
         this.brokenTip = now;
         this.tipWidth = width;
         this.tipLines = Lines.paragraphs(now, width, this.font);
      }

      return this.tipLines;
   }

   public void showTipElsewhere(boolean elsewhere) {
      this.isTipElsewhere = elsewhere;
   }

   public boolean isTipElsewhere() {
      return this.isTipElsewhere;
   }

   public int viewBottom() {
      return this.isTipElsewhere ? this.frame.viewBottom() : this.frame.viewBottom() - Math.max(0, this.tipLines().size() - 2) * 10;
   }

   public @Nullable KeyBind listening() {
      return this.listening;
   }

   public @Nullable TextField editing() {
      return this.editing;
   }

   @Override
   public void play(Sound sound) {
      this.session.play(sound);
   }

   @Override
   public void changed(Widget widget, Sound sound) {
      Widget now = this.find(widget.id());
      (now == null ? widget : now).flash();
      this.play(sound);
      this.refresh();
   }

   public void moved(String id, Sound sound, int sparks) {
      Widget widget = this.find(id);
      if (widget != null) {
         this.focused = widget;
         this.sinceFocus = 0.0;
         this.keepInView();
         widget.flash();
         this.play(sound);
         this.burst(widget.x() + 12, widget.y() + 12, sparks);
      }
   }

   @Override
   public void burst(double x, double y, int sparks) {
      this.session.burst(x, y, sparks);
   }

   @Override
   public void notice(String text) {
      this.notice = text;
   }

   @Override
   public void clearNotice() {
      this.notice = "";
   }

   @Override
   public void refuse(String why) {
      this.notice(why);
      this.play(Sound.ERROR);
   }

   @Override
   public void listen(KeyBind key) {
      this.stopListening();
      this.notice = "";
      this.listening = key;
      key.setListening(true);
      this.sinceFocus = 0.0;
      this.play(Sound.LISTEN);
      this.refresh();
   }

   public void stopListening() {
      if (this.listening != null) {
         this.listening.setListening(false);
         this.listening = null;
         this.refresh();
      }
   }

   @Override
   public void edit(TextField field) {
      if (field != this.editing) {
         this.stopEditing();
         this.editing = field;
         field.setEditing(true);
         this.play(Sound.LISTEN);
         this.refresh();
      }
   }

   public void stopEditing() {
      if (this.editing != null) {
         this.editing.setEditing(false);
         this.editing = null;
         this.refresh();
      }
   }

   public void finishEditing() {
      if (this.editing != null) {
         this.stopEditing();
         this.play(Sound.CYCLE);
      }
   }

   public void confirmEditing() {
      TextField field = this.editing;
      if (field != null) {
         this.finishEditing();
         field.confirm();
      }
   }

   public void type(String text) {
      if (this.editing != null) {
         this.notice = "";
         this.editing.type(this, text);
         this.refresh();
      }
   }

   public void erase(boolean word) {
      if (this.editing != null) {
         this.notice = "";
         this.editing.erase(this, word);
         this.refresh();
      }
   }

   private void moveFocus(@Nullable Widget widget) {
      if (widget != null && widget != this.focused) {
         this.focused = widget;
         this.sinceFocus = 0.0;
         this.notice = "";
         this.play(Sound.HOVER);
      }
   }

   public void focusQuietly(String id) {
      Widget widget = this.find(id);
      if (widget != null && widget.canFocus()) {
         this.focused = widget;
         this.keepInView();
      }
   }

   private void keepInView() {
      Widget widget = this.focused;
      if (widget != null && !widget.isFixed()) {
         this.scrollTo(this.scroll);
         int above = this.frame.viewTop() - widget.y();
         int below = widget.bottom() - this.viewBottom();
         if (above > 0) {
            this.scrollTo(this.isFirstRow(widget) ? 0.0 : this.scroll - above - 6.0);
         } else if (below > 0) {
            this.scrollTo(this.scroll + below + 6.0);
         }
      }
   }

   private boolean isFirstRow(Widget row) {
      for (Widget widget : this.widgets) {
         if (widget.canFocus() && !widget.isFixed() && widget.y() < row.y()) {
            return false;
         }
      }

      return true;
   }

   public void arrow(int dx, int dy) {
      if (this.focused != null && (dx == 0 || this.editing == null)) {
         this.stopEditing();
         if (dx != 0 && this.focused.step(this, dx)) {
            this.refresh();
         } else {
            Widget next = FocusSearch.towards(this.widgets, this.focused, dx, dy);
            if (next == null && this.focused.isFixed()) {
               this.scrollTo(this.scroll + dy * 18);
            } else {
               this.moveFocus(next);
               this.keepInView();
            }
         }
      }
   }

   public void tab(boolean backwards) {
      this.stopEditing();
      this.moveFocus(FocusSearch.after(this.widgets, this.focused, backwards ? -1 : 1));
      this.keepInView();
   }

   public void useFocused() {
      if (this.focused != null) {
         this.use(this.focused);
      }
   }

   private void use(Widget widget) {
      widget.use(this);
      this.refresh();
   }

   public void pointAt(double x, double y) {
      boolean pulling = this.dragged != null || this.turned != null || this.press != null && this.press.moved;
      if (this.listening == null && this.editing == null && !pulling) {
         this.moveFocus(FocusSearch.at(this.widgets, this.frame, x, y));
      }
   }

   public boolean isOverWidget(double x, double y) {
      return FocusSearch.at(this.widgets, this.frame, x, y) != null;
   }

   public void press(double x, double y) {
      FigureView figure = this.figure();
      if (figure != null && figure.contains(x, y)) {
         this.turned = figure;
         figure.figure().startDrag(x);
      } else {
         Widget widget = FocusSearch.at(this.widgets, this.frame, x, y);
         if (widget != this.editing) {
            this.stopEditing();
         }

         this.moveFocus(widget);
         if (widget instanceof Slider slider) {
            double window = this.frame.width();
            this.dragged = new Menu.Grip(slider, slider.x() / window, slider.width() / window);
            this.slide(x);
            if (slider.isLocked()) {
               this.dragged = null; // it has said why once, not again for every step of the mouse
            }
         } else {
            this.press = new Menu.Press(widget, y, this.scroll);
         }
      }
   }

   public void drag(double x, double y) {
      if (this.turned != null) {
         this.turned.figure().drag(x);
      } else if (this.dragged != null) {
         this.slide(x);
      } else if (this.press != null && (this.press.moved || Math.abs(y - this.press.y) > 5.0)) {
         this.press.moved = true;
         if (this.press.widget instanceof PackEntry pack && pack.isMovable()) {
            this.carry(pack.id(), y);
         } else {
            this.scrollTo(this.press.scroll + this.press.y - y);
         }
      }
   }

   private void slide(double x) {
      this.dragged.slider.drag(this, (x / this.frame.width() - this.dragged.left) / this.dragged.width);
      this.refresh();
   }

   private void carry(String id, double y) {
      if (this.find(id) instanceof PackEntry pack) {
         int direction = y < pack.y() - 3 ? -1 : (y >= pack.bottom() + 3 ? 1 : 0);
         if (direction != 0) {
            pack.move(direction);
         }
      }
   }

   public boolean isSliding() {
      return this.dragged != null;
   }

   public void release() {
      if (this.turned != null) {
         this.turned.figure().endDrag();
         this.turned = null;
      } else {
         Menu.Press press = this.press;
         this.press = null;
         this.dragged = null;
         if (press != null && press.widget != null && !press.moved && press.widget == this.focused) {
            this.use(press.widget);
         }
      }
   }

   public void clickBackwards(double x, double y) {
      Widget widget = FocusSearch.at(this.widgets, this.frame, x, y);
      if (widget != null) {
         this.moveFocus(widget);
         widget.useBackwards(this);
         this.refresh();
      }
   }

   public void wheel(double notches) {
      if (this.maxScroll > 0) {
         this.scrollTo(this.scroll - notches * 18.0);
      }
   }

   private record Grip(Slider slider, double left, double width) {
   }

   private static final class Press {
      private @Nullable Widget widget;
      private final double y;
      private final double scroll;
      private boolean moved;

      private Press(@Nullable Widget widget, double y, double scroll) {
         this.widget = widget;
         this.y = y;
         this.scroll = scroll;
      }
   }
}
