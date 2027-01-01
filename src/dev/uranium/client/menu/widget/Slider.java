package dev.uranium.client.menu.widget;

import java.util.function.IntSupplier;

public final class Slider extends Widget {
   private static final int CELL = 6;
   private static final int FEW_STEPS = 8;
   private final Slider.Setting setting;
   private final IntSupplier steps;

   public Slider(String id, String label, int steps, Slider.Setting setting) {
      this(id, label, () -> steps, setting);
   }

   /** @param steps how many there are now, for a setting that can get one more */
   public Slider(String id, String label, IntSupplier steps, Slider.Setting setting) {
      super(id, label);
      this.steps = steps;
      this.setting = setting;
   }

   @Override
   public int rowHeight() {
      return 17;
   }

   @Override
   public boolean isTall() {
      return true;
   }

   @Override
   protected String readValue() {
      return this.setting.text();
   }

   public double fraction() {
      return this.setting.fraction();
   }

   public int cells() {
      int steps = this.steps.getAsInt();
      return steps <= 8 ? steps : Math.min(steps, (this.width() + 2) / 6);
   }

   public int litCells() {
      double fraction = this.setting.fraction();
      int cells = this.cells();
      int lit = (int)Math.round(fraction * cells);
      return cells == this.steps.getAsInt() ? lit : (fraction > 0.0 ? Math.max(1, lit) : 0);
   }

   @Override
   public boolean step(Host host, int direction) {
      if (this.refuses(host)) {
         return true;
      }

      int steps = this.steps.getAsInt();
      double exact = this.setting.fraction() * steps;
      double next = direction > 0 ? Math.floor(exact + 1.0E-6) + 1.0 : Math.ceil(exact - 1.0E-6) - 1.0;
      this.set(host, next / steps);
      return true;
   }

   public void drag(Host host, double place) {
      if (this.refuses(host)) {
         return;
      }

      this.set(host, (double)Math.round(Math.clamp(place, 0.0, 1.0) * this.steps.getAsInt()) / this.steps.getAsInt());
   }

   private void set(Host host, double fraction) {
      double target = Math.clamp(fraction, 0.0, 1.0);
      if (target != this.setting.fraction()) {
         this.setting.set(target);
         host.changed(this, Sound.slide(target));
      }
   }

   public interface Setting {
      double fraction();

      void set(double var1);

      String text();
   }
}
