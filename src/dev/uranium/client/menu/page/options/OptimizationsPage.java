package dev.uranium.client.menu.page.options;

import dev.uranium.client.menu.layout.Arrangement;
import dev.uranium.client.menu.page.Make;
import dev.uranium.client.menu.page.Page;
import dev.uranium.client.menu.widget.Heading;
import dev.uranium.client.menu.widget.Toggle;
import dev.uranium.client.menu.widget.Widget;
import dev.uranium.module.Module;
import dev.uranium.module.Modules;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;

final class OptimizationsPage extends Page {
   OptimizationsPage(Screen parent) {
      super("uranium.optimizations", "uranium.optimizations", parent);
   }

   @Override
   protected Screen vanilla() {
      return new VideoSettingsScreen(this.parent, this.minecraft, this.minecraft.options);
   }

   @Override
   protected Arrangement content() {
      List<List<Widget>> groups = new ArrayList<>();
      String group = "";

      for (Module module : Optimizations.all()) {
         if (!module.group().equals(group)) {
            group = module.group();
            groups.add(new ArrayList<>(List.of(new Heading(Modules.groupName(group)))));
         }

         groups.getLast().add(this.row(module));
      }

      return Groups.arrange(groups, 15);
   }

   private Widget row(Module module) {
      return new Toggle(module.id(), Optimizations.text(module.name()), Make.onOrOff(), () -> Optimizations.isWanted(module), on -> this.choose(module, on))
         .withTip(Optimizations.describe(module));
   }

   private void choose(Module module, boolean on) {
      this.menu.notice(Optimizations.choose(module, on));
   }
}
