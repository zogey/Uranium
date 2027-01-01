package dev.uranium.client.javacheck;

import dev.uranium.Uranium;
import dev.uranium.client.menu.page.MainPage;
import dev.uranium.client.menu.page.Page;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.io.IOException;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** view.java_check: one message on the title screen, once in a start, if Java's settings are really wrong. Nothing is sent and nothing changed. */
public final class JavaNotice {
   public static final String PART = "view.java_check";
   /** A mod that says this itself. */
   private static final String OTHER = "evenflowoptimizations";
   private static boolean looked;

   private JavaNotice() {
   }

   /** After every tick. Looks once, at the first title screen that is fully there. */
   public static void tick(Minecraft game) {
      if (looked || game.level != null || game.gui.overlay() != null || !isTitle(game.gui.screen())) {
         return;
      }

      looked = true;
      if (FabricLoader.getInstance().isModLoaded(OTHER)) {
         return;
      }

      try {
         List<JavaCheck.Problem> problems = JavaFacts.ask().problems();
         if (!problems.isEmpty()) {
            game.gui.setScreen(screen(game, game.gui.screen(), problems));
         }
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("Could not look at Java's settings", e);
      }
   }

   private static boolean isTitle(Screen screen) {
      return screen instanceof TitleScreen || Page.in(screen) instanceof MainPage;
   }

   /**
    * Minecraft's own question with two buttons, so it also gets the look of Uranium's menus where those are chosen. Escape is the same as OK.
    * Public, so that a test can show it with made-up facts.
    */
   public static Screen screen(Minecraft game, Screen title, List<JavaCheck.Problem> problems) {
      MutableComponent text = Component.empty();

      for (int i = 0; i < problems.size(); i++) {
         if (i > 0) {
            text.append("\n\n");
         }

         text.append(sentence(problems.get(i)));
      }

      return new ConfirmScreen(never -> {
         if (never) {
            neverAgain();
         }

         game.gui.setScreen(title);
      }, Component.translatable("uranium.java.title"), text, Component.translatable("uranium.java.never"), CommonComponents.GUI_OK);
   }

   private static Component sentence(JavaCheck.Problem problem) {
      List<Long> sizes = problem.sizes();
      return switch (problem.kind()) {
         case TWICE -> Component.translatable(
            "uranium.java.twice",
            sizes.stream().map(JavaCheck::gigabytes).collect(java.util.stream.Collectors.joining(", ")),
            JavaCheck.gigabytes(sizes.getLast())
         );
         case TOO_MUCH -> Component.translatable(
            "uranium.java.too_much", JavaCheck.gigabytes(sizes.get(0)), JavaCheck.gigabytes(sizes.get(1)), JavaCheck.gigabytes(sizes.get(2))
         );
         case TOO_LITTLE -> Component.translatable("uranium.java.too_little", JavaCheck.gigabytes(sizes.get(0)));
         case SLOW_COLLECTOR -> {
            String name = problem.collector() == JavaCheck.Collector.SERIAL ? "Serial" : "Parallel";
            String better = JavaCheck.better(sizes.getFirst());
            yield problem.flag().isEmpty()
               ? Component.translatable("uranium.java.collector", name, better)
               : Component.translatable("uranium.java.collector_given", name, problem.flag(), better);
         }
      };
   }

   /** Writes the switch into uranium.properties, also where off is what happens without the line. */
   private static void neverAgain() {
      try {
         UraniumMixinPlugin.states().choices().set(PART, false, true);
      } catch (IOException e) {
         Uranium.LOGGER.warn("Could not save that the message about Java shall not come again", e);
      }
   }
}
