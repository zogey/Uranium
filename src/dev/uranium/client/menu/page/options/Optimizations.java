package dev.uranium.client.menu.page.options;

import dev.uranium.distant.Shapes;
import dev.uranium.client.distant.Detail;
import dev.uranium.Uranium;
import dev.uranium.client.menu.page.MenuStyle;
import dev.uranium.client.menu.page.Words;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.MenuChoice;
import dev.uranium.module.Module;
import dev.uranium.module.ModuleStates;
import dev.uranium.module.Modules;
import java.io.IOException;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import org.jspecify.annotations.Nullable;

/** The switches of the parts, for Uranium's page and the one in Minecraft's look. */
final class Optimizations {
   private static final ModuleStates STATES = UraniumMixinPlugin.states();

   private Optimizations() {
   }

   /** Without the menus, which have a switch of their own in the video settings. Only next to a mod in their way they are here, to be forced on. */
   static List<Module> all() {
      return STATES.useful().stream().filter(module -> !module.id().equals(MenuChoice.PART) || !STATES.isOnByItself(MenuChoice.PART)).toList();
   }

   static String summary() {
      List<Module> all = all().stream().filter(Module::isOptimization).toList();
      return Words.ours("uranium.optimizations.on", all.stream().filter(module -> STATES.isOn(module.id())).count(), all.size());
   }

   static boolean isWanted(Module module) {
      return isWanted(module.id());
   }

   static boolean isWanted(String id) {
      return STATES.next(id).on();
   }

   static boolean isOnByItself(String id) {
      return STATES.isOnByItself(id);
   }

   /** Why a part is off for somebody who never chose: another mod does the same, or it failed before. Nothing if it is on. */
   static String whyNotByItself(String id) {
      ModuleStates.State usual = STATES.usual(id);
      return usual.on() ? "" : describe(Modules.all().stream().filter(module -> module.id().equals(id)).findFirst().orElseThrow(), usual);
   }

   /** Saves the choice and says what the player should know, or nothing. */
   static String choose(Module module, boolean on) {
      return choose(module.id(), on);
   }

   static String choose(String id, boolean on) {
      if (on && id.equals(Shapes.NAME)) {
         Detail.save();
      }

      try {
         STATES.set(id, on);
         return needsRestart() ? Words.ours("uranium.optimizations.restart") : "";
      } catch (IOException e) {
         Uranium.LOGGER.error("Could not save the choice for {}", id, e);
         return Words.ours("uranium.optimizations.not_saved");
      }
   }

   /** Whether this part only becomes what is wanted with the next start. */
   static boolean waitsForRestart(String id) {
      return isWanted(id) != STATES.isOn(id);
   }

   static boolean needsRestart() {
      return MenuStyle.needsRestart() || all().stream().anyMatch(module -> isWanted(module) != STATES.isOn(module.id()));
   }

   /** Why something on a page of settings is locked: its part is off. */
   static String whyOff(String id) {
      ModuleStates.State now = STATES.get(id);

      return switch (now.reason()) {
         case OTHER_MOD, OVERLAP, FAILED -> Modules.all().stream().filter(module -> module.id().equals(id)).map(Optimizations::describe).findFirst().orElseThrow();
         default -> Words.ours("uranium.disabled_in_optimizations");
      };
   }

   static String describe(Module module) {
      return describe(module, STATES.get(module.id()));
   }

   static String text(String value) {
      return value.startsWith("uranium.") ? Words.ours(value) : value;
   }

   private static String describe(Module module, ModuleStates.State now) {
      return switch (now.reason()) {
         case OTHER_MOD -> Words.ours("uranium.optimizations.other_mod", nameOf(now.otherMod()));
         case OVERLAP -> Words.ours("uranium.optimizations.overlap", nameOf(now.otherMod()));
         case FAILED -> Words.ours("uranium.optimizations.failed");
         default -> text(module.what());
      };
   }

   static String nameOf(@Nullable String mod) {
      return mod == null ? "?" : FabricLoader.getInstance().getModContainer(mod).map(found -> found.getMetadata().getName()).orElse(mod);
   }
}
