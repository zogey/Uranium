package dev.uranium.client.distant;

import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import dev.uranium.Uranium;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.CalmColors;
import dev.uranium.distant.Hangings;
import dev.uranium.distant.KnownLand;
import dev.uranium.distant.LandSource;
import dev.uranium.distant.LandView;
import dev.uranium.distant.Lamps;
import dev.uranium.distant.Shading;
import dev.uranium.distant.Shapes;
import dev.uranium.distant.StoredLand;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Choices;
import dev.uranium.module.Module;
import dev.uranium.module.ModuleStates;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/** The finished pieces of a dimension from earlier games. In doubt there is none, and the piece is made. */
public final class PieceStore implements AutoCloseable {
   /** Another number whenever StoredPiece, or what is in a piece, changes. */
   private static final int FORMAT = 1;
   private static final String NAME = "distant.stored";
   private static final int[] STEPS = new int[]{0, 256, 512, 1024, 2048, 4096};
   private static final Choices CHOICES = UraniumMixinPlugin.states().choices();
   private static volatile int megabytes = Math.clamp(CHOICES.number(NAME, Integer.getInteger("uranium.distant.stored", 512)), 0, 4096);
   /** For tests: nothing is shown from the files, but each piece is made and compared with what they have of it. */
   private static final boolean CHECKS = Boolean.getBoolean("uranium.distant.stored_check");
   private static final boolean TELLS = CHECKS || Boolean.getBoolean("uranium.distant.stored_tell");
   private final LongAdder read = new LongAdder(), missing = new LongAdder(), seen = new LongAdder(), unfit = new LongAdder(), written = new LongAdder(), same = new LongAdder(), different = new LongAdder();
   private final StoredLand land;
   private final KnownLand known;
   private final LandPaints paints;
   private final String settings = settings();

   private PieceStore(StoredLand land, KnownLand known, LandPaints paints) {
      this.land = land;
      this.known = known;
      this.paints = paints;
   }

   /** folder: of the dimension. On the render thread, so everything that looks at files is left to the thread of the store. */
   static @Nullable PieceStore open(Path folder, ServerLevel level, KnownLand known, LandPaints paints) {
      if (megabytes == 0) {
         return null;
      }

      try {
         Minecraft minecraft = Minecraft.getInstance();
         List<String> words = new ArrayList<>();
         words.add(FORMAT + " " + SharedConstants.getCurrentVersion().id() + " " + level.getSeed() + " " + level.dimension().identifier() + " " + level.getMinY() + " " + level.getHeight());
         words.add("structures " + level.getServer().getWorldGenSettings().options().generateStructures());
         ChunkGenerator generator = level.getChunkSource().getGenerator();
         words.add(ChunkGenerator.CODEC.encodeStart(level.registryAccess().createSerializationContext(NbtOps.INSTANCE), generator).getOrThrow().toString());
         words.add(settings());
         List<Path> files = new ArrayList<>();
         packs(minecraft.getResourcePackRepository(), minecraft.getResourcePackDirectory(), words, files);
         packs(level.getServer().getPackRepository(), level.getServer().getWorldPath(LevelResource.DATAPACK_DIR), words, files);

         // Fabric has them in another order each time the game starts.
         List<ModContainer> mods = new ArrayList<>(FabricLoader.getInstance().getAllMods());
         mods.sort(Comparator.comparing(mod -> mod.getMetadata().getId()));

         for (ModContainer mod : mods) {
            words.add(mod.getMetadata().getId() + " " + mod.getMetadata().getVersion().getFriendlyString());
            // Java and the game count as mods, too, Java with its whole folder. Their versions are enough.
            if (mod.getContainingMod().isEmpty() && !mod.getMetadata().getType().equals("builtin")) {
               files.addAll(mod.getOrigin().getKind() == net.fabricmc.loader.api.metadata.ModOrigin.Kind.PATH ? mod.getOrigin().getPaths() : List.of());
            }
         }

         return new PieceStore(new StoredLand(folder.resolve(StoredLand.FOLDER), () -> sum(words, files), (long)megabytes << 20), known, paints);
      } catch (RuntimeException e) {
         Uranium.LOGGER.warn("Nobody can say what this world is made with, so its distant land isn't stored: {}", e.toString());
         return null;
      }
   }

   private static void packs(PackRepository packs, Path folder, List<String> words, List<Path> files) {
      Collection<String> names = packs.getSelectedIds();
      words.add("packs " + names);

      for (String name : names) {
         if (name.startsWith("file/")) {
            files.add(folder.resolve(name.substring(5)));
         }
      }
   }

   /** Sizes and times of the files and not what is in them: a pack can have many megabytes. */
   private static byte @Nullable [] sum(List<String> words, List<Path> files) {
      Hasher sum = Hashing.sha256().newHasher();

      for (String word : words) {
         sum.putInt(word.length()).putString(word, StandardCharsets.UTF_8);
         if (TELLS) {
            Uranium.LOGGER.info("STORED with {} {}", Integer.toHexString(word.hashCode()), word.length() > 300 ? word.substring(0, 300) : word);
         }
      }

      try {
         for (Path file : files) {
            try (Stream<Path> all = Files.walk(file)) {
               for (Path one : all.sorted().toList()) {
                  if (TELLS) {
                     Uranium.LOGGER.info("STORED with {} {} {}", one, Files.size(one), Files.getLastModifiedTime(one));
                  }

                  sum.putString(one.getFileName() + "\0", StandardCharsets.UTF_8).putLong(Files.size(one)).putLong(Files.getLastModifiedTime(one).toMillis());
               }
            }
         }
      } catch (IOException | RuntimeException e) {
         Uranium.LOGGER.warn("Distant land isn't stored in this game, a pack or mod can't be looked at: {}", e.toString());
         return null;
      }

      return sum.hash().asBytes();
   }

   /** Everything that is in a piece and can be chosen, as it is now. Rather too much: then a piece is only made anew. */
   private static String settings() {
      ModuleStates states = UraniumMixinPlugin.states();
      return states.useful().stream().map(Module::id).filter(id -> (id.startsWith("distant.") || id.startsWith("generation.")) && states.isOn(id)).sorted().collect(Collectors.joining(" "))
         + " calm " + CalmColors.isOn() + " shading " + Shading.isOn() + " lamps " + Lamps.isOn() + " ultra " + UltraTrees.isOn() + " hangings " + Hangings.isShown() + " shapes " + Shapes.DRAWN
         + " blend " + BlendedColors.now(0) + " " + BlendedColors.now(1) + " " + BlendedColors.now(2) + " " + BlendedColors.now(3);
   }

   /** Otherwise it would be asked for once more as soon as it arrives, and be read again. */
   private static boolean isOfNow(LandWorkers.Finished f) {
      int level = LandView.level(f.key());
      return !BlendedColors.isOld(f.blend(), level) && f.shaded() == Shading.isOn() && (!f.quads().isLit() || f.lit() == Lamps.isOn()) && (level < LandSource.FIRST_PAINTED || f.calm() == CalmColors.isOn());
   }

   LandWorkers.@Nullable Finished read(long key, boolean isAlone, int mask, long version) {
      long place = StoredPiece.key(key, isAlone, mask);
      if (CHECKS || place == 0L || !this.land.has(place)) {
         this.missing.increment();
         return null;
      }

      if (this.isSeen(key)) {
         this.seen.increment();
         return null;
      }

      byte[] bytes = this.settings.equals(settings()) ? this.land.read(place) : null;
      LandWorkers.Finished finished = bytes == null ? null : StoredPiece.piece(key, bytes, this.paints, version);
      if (finished == null || !isOfNow(finished)) {
         this.unfit.increment();
         return null;
      }

      this.read.increment();
      return finished;
   }

   void write(LandWorkers.Finished finished, boolean isAlone, int mask) {
      long place = StoredPiece.key(finished.key(), isAlone, mask);
      if (place == 0L || !StoredPiece.isLasting(finished) || !isOfNow(finished) || !this.settings.equals(settings())) {
         return;
      }

      if (!this.land.has(place)) {
         this.written.increment();
         this.land.write(place, () -> this.isSeen(finished.key()) ? null : StoredPiece.bytes(finished, this.paints));
      } else if (CHECKS && !this.isSeen(finished.key())) {
         byte[] made = StoredPiece.bytes(finished, this.paints), stored = this.land.read(place);
         if (made != null && stored != null) {
            boolean isSame = Arrays.equals(made, stored);
            (isSame ? this.same : this.different).increment();
            if (!isSame && this.different.sum() <= 20L) {
               Uranium.LOGGER.warn("STORED different: {} alone {} mask {}, {} and {} bytes, first at {}", LandView.level(finished.key()) + "/" + LandView.tileX(finished.key()) + "/" + LandView.tileZ(finished.key()), isAlone, mask, made.length, stored.length, Arrays.mismatch(made, stored));
               try {
                  Path folder = Files.createDirectories(Path.of("stored-different"));
                  String name = LandView.level(finished.key()) + "_" + LandView.tileX(finished.key()) + "_" + LandView.tileZ(finished.key()) + "_" + mask;
                  Files.write(folder.resolve(name + ".made"), made);
                  Files.write(folder.resolve(name + ".stored"), stored);
               } catch (IOException e) {
                  Uranium.LOGGER.warn("STORED", e);
               }
            }
         }
      }
   }

   /** What a player built is never hidden: where anything was seen, or beside it, the piece is always made. */
   private boolean isSeen(long key) {
      return this.known.isNearSeen(LandView.level(key), LandView.tileX(key), LandView.tileZ(key));
   }

   public static int megabytes() {
      return megabytes;
   }

   public static int steps() {
      return STEPS.length;
   }

   public static int step() {
      int best = 0;

      for (int i = 1; i < STEPS.length; i++) {
         if (Math.abs(STEPS[i] - megabytes) < Math.abs(STEPS[best] - megabytes)) {
            best = i;
         }
      }

      return best;
   }

   /** Less gives the space back: of this world at once, of another when it is opened. Off does it for all of them, since nobody would look at them any more. */
   public static void choose(int step) {
      if (megabytes != STEPS[step]) {
         megabytes = STEPS[step];
         int chosen = megabytes;
         PieceStore open = DistantLand.store();
         Thread.ofPlatform().daemon().name("Uranium stored land, limit").start(() -> apply(chosen, open));

         try {
            CHOICES.setNumber(NAME, megabytes);
         } catch (IOException e) {
            Uranium.LOGGER.error("Could not save how much distant land may be stored", e);
         }
      }
   }

   /** Not at once: whoever draws the slider past Off shouldn't lose everything. */
   private static void apply(int chosen, @Nullable PieceStore open) {
      try {
         Thread.sleep(2000L);
      } catch (InterruptedException e) {
         return;
      }

      if (megabytes != chosen) {
         return;
      }

      if (open != null) {
         open.land.setLimit((long)chosen << 20);
      }

      if (chosen == 0) {
         LandFolders.deleteMade(Minecraft.getInstance().gameDirectory.toPath());
      }
   }

   @Override
   public void close() {
      if (TELLS) {
         Uranium.LOGGER.info("STORED {} shown from the files, {} not there, {} beside seen land, {} didn't fit, {} offered for writing; compared: {} same, {} different", this.read, this.missing, this.seen, this.unfit, this.written, this.same, this.different);
      }

      this.land.close();
   }
}
