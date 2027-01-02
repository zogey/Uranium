package dev.uranium.client.menu.page.developer;

import dev.uranium.client.developer.Director;
import dev.uranium.client.developer.Report;
import dev.uranium.client.menu.layout.Arrangement;
import dev.uranium.client.menu.layout.SingleColumn;
import dev.uranium.client.menu.page.Page;
import dev.uranium.client.menu.page.PlainPage;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.widget.Fact;
import dev.uranium.client.menu.widget.MenuItem;
import dev.uranium.client.menu.widget.Widget;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import org.jspecify.annotations.Nullable;

final class ResultsPage extends Page {
   ResultsPage(@Nullable Screen parent) {
      super("uranium.results", "uranium.results", parent);
   }

   @Override
   protected Screen vanilla() {
      return new PlainPage(this);
   }

   @Override
   protected Arrangement content() {
      List<Widget> rows = new ArrayList<>();

      for (Director.Result result : Director.results()) {
         rows.add(new Fact(result.name(), Words.ours("uranium.results.speed", Math.round(result.speed().fps()), Math.round(result.speed().low()))));
         if (result.extra() != null) {
            rows.add(new Fact(result.extra().label(), result.extra().value()));
         }
      }

      return new SingleColumn(rows);
   }

   @Override
   protected List<MenuItem> footer() {
      return List.of(new MenuItem("copy", Words.ours("uranium.results.copy"), () -> {
         this.minecraft.keyboardHandler.setClipboard(Report.text());
         this.menu.notice(Words.ours("uranium.developer.report.copied"));
      }), new MenuItem("done", CommonComponents.GUI_DONE.getString(), () -> this.goBack()));
   }

   @Override
   public void added() {
      super.added();
      this.menu.focusQuietly("done");
      int limit = this.minecraft.options.framerateLimit().get();
      if (this.minecraft.options.enableVsync().get()) {
         this.menu.notice(Words.ours("uranium.results.vsync"));
      } else if (limit < 260) {
         this.menu.notice(Words.ours("uranium.results.limit", limit));
      }
   }
}
