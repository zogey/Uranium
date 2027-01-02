package dev.uranium.client.developer;

import dev.uranium.Uranium;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.LevelSettings.DifficultySettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

public final class TestWorld {
   private static final String NAME = "Uranium Test World";
   private static final String MARK = "uranium-test-world.txt";
   private static final String NEW_LAND_NAME = "Uranium New Land World";
   private static final String NEW_LAND_MARK = "uranium-new-land-world.txt";
   private static final long SEED = 92235L;
   private static final double LONGEST_LOADING = 180.0;
   private static final double SECONDS_TO_BUILD = 1.0;

   private TestWorld() {
   }

   public static boolean isOpen() {
      IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
      return server != null && isOwn(server);
   }

   /** The mark alone proves nothing: an older version could leave it in a world of the player. */
   static boolean isOwn(IntegratedServer server) {
      Path folder = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
      String name = folder.getFileName().toString();
      boolean test = name.matches("Uranium Test World( \\d+)?") && Files.exists(folder.resolve(MARK));
      boolean newLand = name.equals(NEW_LAND_NAME) && Files.exists(folder.resolve(NEW_LAND_MARK));
      return (test || newLand) && server.getWorldGenSettings().options().seed() == SEED;
   }

   static boolean isReady() {
      Minecraft minecraft = Minecraft.getInstance();
      return minecraft.level != null
         && minecraft.player != null
         && minecraft.gui.screen() == null
         && minecraft.gui.overlay() == null
         && minecraft.getSingleplayerServer() != null;
   }

   static List<Step> open(boolean fresh) {
      if (isOpen() && !fresh) {
         return List.of(Step.run(() -> Minecraft.getInstance().gui.setScreen(null)), Director.enter(), rules());
      }

      Minecraft minecraft = Minecraft.getInstance();
      List<Step> steps = new ArrayList<>();
      if (minecraft.level != null) {
         steps.add(Step.run(() -> minecraft.schedule(() -> minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE))));
         steps.add(Step.require("close_world", 180.0, () -> minecraft.level == null && minecraft.getSingleplayerServer() == null && minecraft.gui.screen() != null));
      }

      steps.add(Step.run(() -> minecraft.schedule(fresh ? TestWorld::loadNewLand : TestWorld::load)));
      steps.add(Step.require("open_world", 180.0, () -> {
         if ((minecraft.level != null || minecraft.getSingleplayerServer() != null) && !isOpen()) {
            Director.stop();
            return false;
         }

         return isReady();
      }));
      steps.add(Director.enter());
      steps.add(rules());
      return steps;
   }

   private static Step rules() {
      return Step.commands(
         "gamerule spawn_mobs false",
         "gamerule advance_time false",
         "gamerule advance_weather false",
         "gamerule random_tick_speed 0",
         "gamerule fire_spread_radius_around_player 0",
         "gamerule max_entity_cramming 0",
         "time set 6000",
         "weather clear"
      );
   }

   private static void load() {
      Minecraft minecraft = Minecraft.getInstance();
      Path saves = minecraft.getLevelSource().getBaseDir();
      String name = NAME;

      for (int i = 2; Files.exists(saves.resolve(name)); i++) {
         if (Files.exists(saves.resolve(name).resolve(MARK)) && Files.exists(saves.resolve(name).resolve("level.dat"))) {
            minecraft.createWorldOpenFlows().openWorld(name, TestWorld::giveUp);
            return;
         }

         name = "Uranium Test World " + i;
      }

      create(name, MARK, "Uranium's developer menu has made this world and uses it for its scenes. It can be deleted at any time.\n");
   }

   private static void loadNewLand() {
      Minecraft minecraft = Minecraft.getInstance();
      Path world = minecraft.getLevelSource().getBaseDir().resolve(NEW_LAND_NAME);
      if (Files.exists(world)) {
         // Without our mark it may be a world of the player: leave it alone.
         if (!Files.exists(world.resolve(NEW_LAND_MARK))) {
            Uranium.LOGGER.error("{} has no mark of the test, so it is not deleted", NEW_LAND_NAME);
            giveUp();
            return;
         }

         try (LevelStorageSource.LevelStorageAccess access = minecraft.getLevelSource().createAccess(NEW_LAND_NAME)) {
            access.deleteLevel();
         } catch (IOException e) {
            Uranium.LOGGER.error("Could not delete the world for new land", e);
            giveUp();
            return;
         }
      }

      create(NEW_LAND_NAME, NEW_LAND_MARK, "Uranium's test into new land deletes this world every time it runs. Don't play in it.\n");
   }

   private static void create(String name, String mark, String text) {
      Minecraft minecraft = Minecraft.getInstance();
      Path world = minecraft.getLevelSource().getBaseDir().resolve(name);
      try {
         Files.createDirectories(world);
         Files.writeString(world.resolve(mark), text);
      } catch (IOException e) {
         Uranium.LOGGER.error("Could not mark the test world", e);
         giveUp();
         return;
      }

      minecraft.createWorldOpenFlows()
         .createFreshLevel(
            name,
            new LevelSettings(
               name, GameType.CREATIVE, new DifficultySettings(Difficulty.PEACEFUL, false, false), true, WorldDataConfiguration.DEFAULT
            ),
            new WorldOptions(SEED, true, false),
            WorldPresets::createNormalWorldDimensions,
            new TitleScreen()
         );
   }

   private static void giveUp() {
      Director.stop();
      Minecraft.getInstance().gui.setScreen(new TitleScreen());
   }

   private static boolean isLoaded(ClientLevel level, BlockPos place) {
      return level.getChunkSource()
            .getChunk(SectionPos.blockToSectionCoord(place.getX()), SectionPos.blockToSectionCoord(place.getZ()), ChunkStatus.FULL, false)
         != null;
   }

   static boolean isSettled() {
      Minecraft minecraft = Minecraft.getInstance();
      return isReady() && isLoaded(minecraft.level, minecraft.player.blockPosition()) && minecraft.levelRenderer.hasRenderedAllSections();
   }

   static Step build(final Buildings building) {
      return new Step() {
         private @Nullable Step work;
         private double again;
         private boolean told;

         @Override
         public boolean frame(double seconds) {
            ClientLevel level = Minecraft.getInstance().level;
            if (seconds > 180.0) {
               if (!this.told) {
                  this.told = true;
                  Director.waitExpired("building_ready", 180.0);
               }

               return true;
            }

            if (this.work != null) {
               if (this.work.frame(seconds)) {
                  this.work = null;
                  this.again = seconds + 1.0;
               }

               return false;
            } else if (level != null && TestWorld.isLoadedAround(level, building.proof())) {
               boolean stands = !level.getBlockState(building.proof()).isAir()
                  && (building != Buildings.LAWN || level.getBlockState(building.proof()).is(Blocks.SHROOMLIGHT));
               if (!stands && seconds >= this.again) {
                  this.work = Step.commands(building.commands());
               }

               return stands;
            } else {
               return false;
            }
         }
      };
   }

   private static boolean isLoadedAround(ClientLevel level, BlockPos place) {
      int around = Math.min(4, Minecraft.getInstance().options.getEffectiveRenderDistance() - 2) * 16;

      for (int x = -around; x <= around; x += 16) {
         for (int z = -around; z <= around; z += 16) {
            if (!isLoaded(level, place.offset(x, 0, z))) {
               return false;
            }
         }
      }

      return true;
   }

   static List<Step> visit(TestScene scene) {
      Minecraft minecraft = Minecraft.getInstance();
      List<Step> steps = new ArrayList<>();
      String place = scene.x() + " " + scene.y() + " " + scene.z() + " " + scene.yaw() + " " + scene.pitch();
      steps.add(
         Step.commands("gamemode spectator @a", "time set " + scene.time(), "weather " + scene.weather(), "execute in " + scene.world() + " run tp @a " + place)
      );
      steps.add(
         Step.until(
            "scene_arrival",
            180.0,
            () -> isReady()
               && minecraft.level.dimension().identifier().toString().equals(scene.world())
               && minecraft.player.position().distanceTo(new Vec3(scene.x(), scene.y(), scene.z())) < 2.0
         )
      );
      Buildings building = Buildings.of(scene);
      if (building != null) {
         steps.add(build(building));
      }

      return steps;
   }
}
