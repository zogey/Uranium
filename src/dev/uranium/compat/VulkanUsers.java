package dev.uranium.compat;

import dev.uranium.Uranium;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;

/** Finds mods that speak to Vulkan themselves. Without Vulkan they do nothing at best, so the player should know. */
public final class VulkanUsers {
   private static final Set<String> NOT_ASKED = Set.of("minecraft", "java", "fabricloader", "mixinextras", "uranium");
   /** As the names of other classes stand in a class file. */
   private static final List<byte[]> SIGNS = List.of(
      "com/mojang/renderpearl/backend/vulkan/".getBytes(StandardCharsets.US_ASCII), "org/lwjgl/vulkan/VK".getBytes(StandardCharsets.US_ASCII)
   );

   private VulkanUsers() {
   }

   /** The names of the mods, as a player knows them. Reads all their classes, so only ask when it matters. */
   public static List<String> find() {
      List<String> found = new ArrayList<>();

      for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
         if (!NOT_ASKED.contains(mod.getMetadata().getId())) {
            try {
               if (speaksVulkan(mod.getRootPaths())) {
                  found.add(mod.getMetadata().getName());
               }
            } catch (IOException | RuntimeException e) {
               Uranium.LOGGER.warn("Could not look whether {} needs Vulkan", mod.getMetadata().getId(), e);
            }
         }
      }

      return found;
   }

   private static boolean speaksVulkan(List<Path> roots) throws IOException {
      boolean[] found = new boolean[1];

      for (Path root : roots) {
         Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
               if (file.toString().endsWith(".class") && names(Files.readAllBytes(file))) {
                  found[0] = true;
                  return FileVisitResult.TERMINATE;
               }

               return FileVisitResult.CONTINUE;
            }
         });
      }

      return found[0];
   }

   static boolean names(byte[] code) {
      for (byte[] sign : SIGNS) {
         for (int i = 0; i + sign.length <= code.length; i++) {
            if (code[i] == sign[0] && Arrays.equals(code, i, i + sign.length, sign, 0, sign.length)) {
               return true;
            }
         }
      }

      return false;
   }
}
