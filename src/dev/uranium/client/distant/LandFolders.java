package dev.uranium.client.distant;

import dev.uranium.Uranium;
import dev.uranium.distant.StoredLand;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

final class LandFolders {
   private static final String LAND_DIR = "uranium/land";

   private LandFolders() {
   }

   static Path serverDimension(Path gameDirectory, String address, String dimensionId) {
      return gameDirectory.resolve("uranium/land").resolve("server/" + plain(address)).resolve(plain(dimensionId));
   }

   static Path worldDimension(Path gameDirectory, String worldName, long obfuscatedSeed, String dimensionId) {
      return gameDirectory.resolve("uranium/land").resolve("world/" + plain(worldName) + "-" + Long.toHexString(obfuscatedSeed)).resolve(plain(dimensionId));
   }

   static String plain(String name) {
      return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "_") + "-" + Integer.toHexString(name.hashCode());
   }

   static int deleteWorld(Path gameDirectory, @Nullable Path worldPath) {
      if (worldPath == null) {
         return 0;
      }

      Path fileName = worldPath.toAbsolutePath().normalize().getFileName();
      return fileName == null ? 0 : deleteWorld(gameDirectory, fileName.toString());
   }

   static int deleteWorld(Path gameDirectory, String worldName) {
      if (worldName.isEmpty()) {
         return 0;
      }

      Path worldsDir = gameDirectory.resolve("uranium/land").resolve("world");
      if (!Files.isDirectory(worldsDir)) {
         return 0;
      }

      String prefix = plain(worldName) + "-";
      int deleted = 0;

      try (Stream<Path> entries = Files.list(worldsDir)) {
         for (Path entry : entries.toList()) {
            Path name = entry.getFileName();
            if (name != null && Files.isDirectory(entry) && matchesWorldFolder(name.toString(), prefix) && deleteTree(entry)) {
               deleted++;
            }
         }
      } catch (IOException e) {
         Uranium.LOGGER.warn("Could not list stored distant land under {}: {}", worldsDir, e.toString());
      }

      return deleted;
   }

   /** Made land of all worlds. What was seen lies beside it and stays. */
   static void deleteMade(Path gameDirectory) {
      Path worlds = gameDirectory.resolve(LAND_DIR).resolve("world");
      if (!Files.isDirectory(worlds)) {
         return;
      }

      // <world>/<dimension>/made
      try (Stream<Path> all = Files.find(worlds, 3, (path, is) -> is.isDirectory() && path.getNameCount() == worlds.getNameCount() + 3 && path.endsWith(StoredLand.FOLDER))) {
         all.toList().forEach(LandFolders::deleteTree);
      } catch (IOException | UncheckedIOException e) {
         Uranium.LOGGER.warn("Could not delete stored distant land under {}: {}", worlds, e.toString());
      }
   }

   static boolean matchesWorldFolder(String folderName, String prefix) {
      if (!folderName.startsWith(prefix)) {
         return false;
      }

      int suffixLen = folderName.length() - prefix.length();
      if (suffixLen >= 1 && suffixLen <= 16) {
         for (int i = prefix.length(); i < folderName.length(); i++) {
            char c = folderName.charAt(i);
            boolean hex = c >= '0' && c <= '9' || c >= 'a' && c <= 'f';
            if (!hex) {
               return false;
            }
         }

         return true;
      } else {
         return false;
      }
   }

   private static boolean deleteTree(Path root) {
      try {
         Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
               Files.deleteIfExists(file);
               return FileVisitResult.CONTINUE;
            }

            public FileVisitResult postVisitDirectory(Path dir, @Nullable IOException exc) throws IOException {
               if (exc != null) {
                  throw exc;
               }

               Files.deleteIfExists(dir);
               return FileVisitResult.CONTINUE;
            }
         });
         return true;
      } catch (IOException e) {
         Uranium.LOGGER.warn("Could not delete stored distant land {}: {}", root, e.toString());
         return false;
      }
   }
}
