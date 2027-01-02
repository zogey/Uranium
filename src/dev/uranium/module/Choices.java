package dev.uranium.module;

import dev.uranium.Uranium;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

public final class Choices {
   private static final String HEADER = "# Uranium. One line per optimization you want to force on or off, for example:\n#   terrain.draw_lists=false\n# Anything not listed is chosen automatically. Changes apply the next time the game starts.\n#\n# For the menus:\n#   menus.style=uranium                    Uranium's own menus, until the player chooses others in the video settings. Without this line: Minecraft's\n#   menus.replace_vanilla_screens=false    Uranium's own menus are not even loaded\n#   menus.animation=false                  nothing moves in ours\n#\n# fog=false    no haze in the distance\n# boss_fog=false    no thick fog during the fight with the dragon\n# fullbright=true    full light everywhere\n# clouds.height=512    clouds at this height, only in the picture. Without this line: where the world has them\n# gui.size=250    size of the GUI in percent, for sizes between the whole ones in options.txt\n# distant=true    land far beyond the loaded chunks\n# distant.range=16384    how far distant land reaches, in blocks\n# distant.haze=1    haze between you and far hills: 0 none, 1 light, 2 strong\n# distant.waves=false    no waves on the water of distant land\n# distant.calm_colors=false    distant ground shows the colors of its blocks, not their mean\n# distant.shading=false    valleys and corners of distant land are not darker\n# distant.night_lights=false    no lights in distant buildings at night\n# distant.soft_changes=false    distant land and new chunks change at once\n# distant.blended_colors=false    colors of water, grass and leaves end sharply where two biomes of distant land meet\n# distant.processor=50    how much of the processor may work on it, in percent\n# distant.stored=512    how many megabytes of finished distant land are kept on disk for each world, 0 for none\n# metal=true    on a Mac with an M chip, draws with Metal instead of Vulkan. A test, parts of Uranium that need Vulkan rest meanwhile\n# uranium.timers=true    measures every pass of a frame and writes files into the folder uranium-timers\n";
   private static final String HEAD_STARTS = "# Uranium. One line per";
   private static final String HEAD_ENDS = "into the folder uranium-timers";
   private final Path file;
   private static final Set<String> NUMBERS = Set.of("clouds.height", "clouds.range", "distant.haze", "distant.pixels", "distant.processor", "distant.range", "distant.stored", "gui.size", "view.smooth_edges");
   private final Map<String, Boolean> lines = new TreeMap<>();
   private final Map<String, Integer> numbers = new TreeMap<>();
   /** What has to get into the file, null for a line that goes. More than one only after a write that failed. */
   private final Map<String, @Nullable String> open = new TreeMap<>();
   private @Nullable Boolean menuStyle;
   private boolean unreadable;

   private Choices(Path file) {
      this.file = file;
   }

   static Choices read(Path file) {
      Choices result = new Choices(file);
      if (!Files.exists(file)) {
         return result;
      }

      Properties properties = new Properties();

      try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
         properties.load(reader);
      } catch (IOException | IllegalArgumentException e) {
         Uranium.LOGGER.warn("Could not read {}, using the automatic choice for everything", file, e);
         result.unreadable = true;
         return result;
      }

      for (String name : properties.stringPropertyNames()) {
         String value = properties.getProperty(name).trim();
         if (value.equals("true") || value.equals("false")) {
            result.lines.put(name, Boolean.valueOf(value));
         } else if (NUMBERS.contains(name) && value.matches("\\d{1,9}")) {
            result.numbers.put(name, Integer.valueOf(value));
         } else if (name.equals(MenuChoice.LINE) && MenuChoice.uranium(value) != null) {
            result.menuStyle = MenuChoice.uranium(value);
         } else {
            Uranium.LOGGER
               .warn("{}: {} must be {}, not \"{}\"", new Object[]{file.getFileName(), name, NUMBERS.contains(name) ? "a number" : name.equals(MenuChoice.LINE) ? "uranium or minecraft" : "true or false", value});
         }
      }

      return result;
   }

   /** What a pack wants the menus to look like: true for Uranium's, false for Minecraft's, null if it doesn't say. */
   @Nullable Boolean menuStyle() {
      return this.menuStyle;
   }

   @Nullable Boolean get(String name) {
      return this.lines.get(name);
   }

   public boolean get(String name, boolean otherwise) {
      return this.lines.getOrDefault(name, otherwise);
   }

   public int number(String name, int otherwise) {
      return this.numbers.getOrDefault(name, otherwise);
   }

   public void setNumber(String name, int value) throws IOException {
      this.numbers.put(name, value);
      this.write(name, Integer.toString(value));
   }

   public void set(String name, boolean value, boolean otherwise) throws IOException {
      if (value == otherwise) {
         this.lines.remove(name);
      } else {
         this.lines.put(name, value);
      }

      this.write(name, value == otherwise ? null : Boolean.toString(value));
   }

   /** Changes the line of this name, null takes it out. All others stay as they are in the file now, also comments and what Uranium can't read. */
   private void write(String name, @Nullable String value) throws IOException {
      this.open.put(name, value);
      String text = null;
      if (!this.unreadable && Files.exists(this.file)) {
         try {
            text = Files.readString(this.file, StandardCharsets.UTF_8);

            for (Map.Entry<String, @Nullable String> line : this.open.entrySet()) {
               text = change(text.lines().toList(), line.getKey(), line.getValue());
            }
         } catch (CharacterCodingException e) {
            text = null;
            this.unreadable = true;
         }
      }

      this.save(text == null ? this.text() : text);
      this.open.clear();
   }

   private static String change(List<String> lines, String name, @Nullable String value) {
      List<String> kept = new ArrayList<>();
      int start = -1;
      int end = -1;

      for (int i = 0; i < lines.size(); i++) {
         start = start < 0 && lines.get(i).replace("\uFEFF", "").startsWith(HEAD_STARTS) ? i : start;
         end = end < 0 && start >= 0 && lines.get(i).startsWith("#") && lines.get(i).endsWith(HEAD_ENDS) ? i : end;
      }

      boolean written = value == null;

      for (int i = 0; i < lines.size(); i++) {
         String line = lines.get(i);
         if (i == 0 && line.startsWith("\uFEFF")) {
            // Older editors on Windows begin a file with this.
            line = line.substring(1);
         }

         if (i >= start && i <= end && line.startsWith("#")) {
            // Uranium's own head, which may be one of an older version. Settings between its lines stay, comments there don't.
            continue;
         }

         if (!name.equals(name(line))) {
            kept.add(line);
         } else if (!written) {
            kept.add(name + "=" + value);
            written = true;
         }
      }

      if (!written) {
         kept.add(name + "=" + value);
      }

      String text = kept.isEmpty() ? "" : String.join("\n", kept) + "\n";
      return start >= 0 && end < 0 ? text : HEADER + text;
   }

   /** The name that Properties reads in this line, null for a comment or an empty one. */
   private static @Nullable String name(String line) {
      String text = line.strip();
      return text.isEmpty() || text.startsWith("#") || text.startsWith("!") ? null : text.split("[=:\\s]", 2)[0];
   }

   private String text() {
      StringBuilder text = new StringBuilder(HEADER);
      this.lines.forEach((line, on) -> text.append(line).append('=').append(on).append('\n'));
      if (this.menuStyle != null) {
         text.append(MenuChoice.LINE).append('=').append(this.menuStyle ? "uranium" : "minecraft").append('\n');
      }

      this.numbers.forEach((line, number) -> text.append(line).append('=').append(number).append('\n'));
      return text.toString();
   }

   private void save(String text) throws IOException {
      Files.createDirectories(this.file.getParent());
      Path temporary = this.file.resolveSibling(this.file.getFileName() + ".tmp");
      Files.writeString(temporary, text, StandardCharsets.UTF_8);
      if (this.unreadable && Files.exists(this.file)) {
         Path broken = this.file.resolveSibling(this.file.getFileName() + ".broken");

         for (int i = 2; Files.exists(broken); i++) {
            broken = this.file.resolveSibling(this.file.getFileName() + ".broken" + i);
         }

         Files.move(this.file, broken);
      }

      this.unreadable = false;
      Files.move(temporary, this.file, StandardCopyOption.REPLACE_EXISTING);
   }
}
