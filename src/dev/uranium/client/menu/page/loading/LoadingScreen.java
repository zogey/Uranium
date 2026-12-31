package dev.uranium.client.menu.page.loading;

import dev.uranium.client.developer.Developer;
import dev.uranium.client.distant.DistantLand;
import dev.uranium.client.menu.data.LastFrame;
import dev.uranium.client.menu.data.ServerStep;
import dev.uranium.client.menu.data.WorldStep;
import dev.uranium.client.menu.page.Page;
import dev.uranium.client.menu.page.Words;
import dev.uranium.client.menu.page.Wrapped;
import dev.uranium.client.menu.page.dialogs.MessagePage;
import java.util.Arrays;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen.Reason;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.LevelLoadTracker.ClientLevelReady;
import net.minecraft.client.multiplayer.LevelLoadTracker.WaitingForPlayerChunk;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import net.minecraft.server.level.progress.LevelLoadListener.Stage;
import net.minecraft.util.Util;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

public final class LoadingScreen extends LevelLoadingScreen implements Wrapped, LoadingPage.Source {
   private static final double SERVER_SHARE = 0.9;
   private static final double WAITING_FOR_CHUNK = 0.95;
   private static final int RADIUS = 3;
   private static final long NARRATION_MS = 2000L;
   private final LevelLoadingScreen original;
   private final boolean joinsServer;
   private final LoadingPage page;
   private final int[] chunks = new int[WorldStep.Chunk.values().length];
   private boolean canceled;
   private boolean leaves;
   private long lastNarration;

   private LoadingScreen(LevelLoadingScreen original, @Nullable Screen before) {
      super(original.loadTracker, original.reason);
      this.original = original;
      ConnectingScreen connecting = before instanceof ConnectingScreen screen ? screen : null;
      this.joinsServer = connecting != null;
      boolean joins = this.joinsServer || this.minecraft.level == null;
      boolean goesOn = this.joinsServer || Page.in(before) instanceof MessagePage message && message.isLoading();
      this.page = new LoadingPage(this, !this.joinsServer, goesOn, joins ? this::cancel : null, () -> {
         this.original.update(this.loadTracker, this.reason);
         return this.original;
      });
      if (connecting != null) {
         this.page.continueFrom(connecting.fraction());
      }
   }

   public static @Nullable Screen instead(LevelLoadingScreen original, @Nullable Screen before) {
      return original.reason == Reason.OTHER ? new LoadingScreen(original, before) : null;
   }

   @Override
   public Page page() {
      return this.page;
   }

   @Override
   public String name() {
      IntegratedServer world = this.minecraft.getSingleplayerServer();
      if (world != null) {
         return world.getWorldData().getLevelName();
      }

      ServerData server = this.minecraft.getCurrentServer();
      return Destination.name().isEmpty() && server != null ? server.name : Destination.name();
   }

   private boolean isReady() {
      return this.loadTracker.clientState instanceof ClientLevelReady;
   }

   private boolean waitsForChunk() {
      return this.loadTracker.clientState instanceof WaitingForPlayerChunk;
   }

   @Override
   public double fraction() {
      if (DistantLand.isAwaited()) {
         return 0.95 + 0.05 * DistantLand.share();
      } else if (this.isReady()) {
         return 1.0;
      } else if (this.joinsServer) {
         return this.serverStep().fraction();
      } else {
         return this.waitsForChunk() ? 0.95 : this.loadTracker.serverProgress() * 0.9;
      }
   }

   private ServerStep serverStep() {
      return this.waitsForChunk() ? ServerStep.ALMOST_THERE : ServerStep.LOADING_TERRAIN;
   }

   @Override
   public String status() {
      if (this.canceled) {
         return Words.of("uranium.loading.canceling", "gui.cancel");
      } else if (DistantLand.isAwaited()) {
         return Words.of("uranium.loading.far_land", "multiplayer.downloadingTerrain") + " " + (int)(100.0 * DistantLand.share()) + " %";
      } else if (this.isReady()) {
         return Words.of("uranium.loading.ready", "narrator.ready_to_play");
      } else {
         return this.joinsServer ? LoadingPage.wordsFor(this.serverStep()) : Words.of(this.worldStep().key(), "multiplayer.downloadingTerrain");
      }
   }

   private WorldStep worldStep() {
      Stage stage = this.loadTracker.serverStage;
      ChunkLoadStatusView view = this.loadTracker.statusView();
      if (this.waitsForChunk()) {
         return WorldStep.ALMOST_THERE;
      }

      if (view == null) {
         return WorldStep.LOADING_TERRAIN;
      }

      if (stage != null && stage != Stage.START_SERVER && stage != Stage.PREPARE_GLOBAL_SPAWN) {
         Arrays.fill(this.chunks, 0);

         for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
               this.chunks[stateOf(view.get(view.radius() + x, view.radius() + z)).ordinal()]++;
            }
         }

         return WorldStep.of(this.chunks, this.loadTracker.closeDelayMs > 0L);
      } else {
         return WorldStep.FINDING_SPAWN;
      }
   }

   private static WorldStep.Chunk stateOf(@Nullable ChunkStatus status) {
      if (status == null || status.isBefore(ChunkStatus.TERRAIN)) {
         return WorldStep.Chunk.NOTHING;
      } else if (status.isBefore(ChunkStatus.FEATURES)) {
         return WorldStep.Chunk.TERRAIN;
      } else if (status.isBefore(ChunkStatus.LIGHT)) {
         return WorldStep.Chunk.TREES;
      } else {
         return status.isBefore(ChunkStatus.FULL) ? WorldStep.Chunk.LIGHT : WorldStep.Chunk.FINISHED;
      }
   }

   private void cancel() {
      this.canceled = true;
      Developer.worldCanceled();
   }

   @Override
   public void tick() {
      if (!this.canceled) {
         super.tick();
      } else if (this.minecraft.level != null && !this.leaves) {
         this.leaves = true;
         this.minecraft.schedule(this::leave);
      }
   }

   private void leave() {
      boolean local = this.minecraft.isLocalServer();
      LastFrame.keepOld();
      this.minecraft.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
      if (local) {
         this.minecraft.gui.setScreen(new SelectWorldScreen(new TitleScreen()));
      }
   }

   @Override
   public void onClose() {
      Destination.set("");
      super.onClose();
   }

   @Override
   public void added() {
      this.page.added();
   }

   @Override
   public void removed() {
      this.page.removed();
   }

   @Override
   protected void init() {
      this.page.init(this.width, this.height);
   }

   @Override
   protected void repositionElements() {
      this.page.resize(this.width, this.height);
   }

   @Override
   public void extractBackground(GuiGraphicsExtractor graphics) {
      this.page.extractBackground(graphics);
   }

   @Override
   public void extractRenderState(GuiGraphicsExtractor graphics) {
      this.page.extractRenderState(graphics);
      if (Util.getMillis() - this.lastNarration > 2000L) {
         this.lastNarration = Util.getMillis();
         this.triggerImmediateNarration(true);
      }
   }

   @Override
   protected void updateNarratedWidget(NarrationElementOutput output) {
      super.updateNarratedWidget(output);
      this.page.updateNarratedWidget(output);
   }

   @Override
   public Component getNarrationMessage() {
      return this.page.getNarrationMessage();
   }

   @Override
   public boolean keyPressed(KeyEvent event) {
      return this.page.keyPressed(event);
   }

   @Override
   public boolean keyReleased(KeyEvent event) {
      return this.page.keyReleased(event);
   }

   @Override
   public boolean charTyped(CharacterEvent event) {
      return this.page.charTyped(event);
   }

   @Override
   public void mouseMoved(double x, double y) {
      this.page.mouseMoved(x, y);
   }

   @Override
   public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
      return this.page.mouseClicked(event, doubleClick);
   }

   @Override
   public boolean mouseReleased(MouseButtonEvent event) {
      return this.page.mouseReleased(event);
   }
}
