package dev.uranium.client.menu.page.developer;

import dev.uranium.client.developer.Act;
import dev.uranium.client.developer.BenchmarkResults;
import dev.uranium.client.developer.NewLand;
import dev.uranium.client.menu.layout.Arrangement;
import dev.uranium.client.menu.layout.Rows;
import dev.uranium.client.menu.page.Make;
import dev.uranium.client.menu.page.Page;
import dev.uranium.client.menu.page.PlainPage;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.widget.Link;
import dev.uranium.client.menu.widget.Slider;
import dev.uranium.client.menu.widget.Widget;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;

final class ActsPage extends Page {
   private final boolean shows;

   ActsPage(Screen parent, boolean shows) {
      super(shows ? "uranium.shows" : "uranium.tests", shows ? "uranium.shows" : "uranium.tests", parent);
      this.shows = shows;
   }

   @Override
   protected Screen vanilla() {
      return new PlainPage(this);
   }

   @Override
   protected Arrangement content() {
      List<Act> acts = Arrays.stream(Act.values()).filter(actx -> actx.isShow() == this.shows).toList();
      List<Act> all = acts.stream().filter(act -> act != Act.NEW_LAND).toList();
      List<Widget> rows = new ArrayList<>();
      rows.add(
         this.shows
            ? Make.link("uranium.shows.all", "uranium.shows.all", () -> DeveloperPage.play(this, all))
            : Make.link("uranium.tests.all", "uranium.tests.all", () -> DeveloperPage.play(this, all))
      );

      if (!this.shows) {
         rows.add(Make.toggle("uranium.tests.save", "uranium.tests.save", BenchmarkResults::saves, BenchmarkResults::save));
      }

      for (Act act : acts) {
         rows.add(Make.withTip(new Link(act.key(), Words.ours(act.key()), () -> DeveloperPage.play(this, List.of(act))), act.key()));
      }

      if (!this.shows) {
         rows.add(Make.withTip(new Slider("uranium.tests.newland.seconds", Words.ours("uranium.tests.newland.seconds"), 9, new Slider.Setting() {
            @Override
            public double fraction() {
               return (NewLand.seconds() - 15) / 45.0;   // seconds to position
            }

            @Override
            public void set(double fraction) {
               NewLand.setSeconds(15 + 5 * (int)Math.round(fraction * 9));   // position to seconds
            }

            @Override
            public String text() {
               return NewLand.seconds() + " s";
            }
         }), "uranium.tests.newland.seconds"));

         rows.add(Make.withTip(new Slider("uranium.tests.newland.speed", Words.ours("uranium.tests.newland.speed"), 8, new Slider.Setting() {
            @Override
            public double fraction() {
               return NewLand.speedFraction();
            }

            @Override
            public void set(double fraction) {
               NewLand.setSpeed((int)Math.round(fraction * 8));
            }

            @Override
            public String text() {
               return NewLand.speed() + " blocks/s";
            }
         }), "uranium.tests.newland.speed"));
      }

      return new Rows(rows);
   }
}
