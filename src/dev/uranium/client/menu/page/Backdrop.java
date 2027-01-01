package dev.uranium.client.menu.page;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.uranium.Uranium;
import dev.uranium.client.menu.data.LastFrame;
import dev.uranium.client.menu.draw.WavePainter;
import dev.uranium.client.menu.motion.PauseWave;
import dev.uranium.client.view.GuiSize;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.WindowRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.util.ARGB;
import org.jspecify.annotations.Nullable;

public final class Backdrop {
   private static final float DARK = 0.025F;
   private static final double FADE = 0.2;
   static final long LOOK_NS = 500000000L;
   static final long SLOW_WORLD_NS = 100000000L;
   static final long MAX_LOOK_NS = 5000000000L;
   private static final long QUIET_NS = 1000000000L;
   private static final PauseWave WAVE = new PauseWave();
   private static boolean waiting;
   private static @Nullable WavePainter painter;
   private static boolean finished;
   private static boolean broken;
   private static double faded;
   private static long nextLook;
   private static long checkStarted;
   private static long lastWorldCost;
   private static boolean checkingWorld;
   private static long lastChange;
   private static int sections;

   private Backdrop() {
   }

   public static void prepare() {
      if (!broken && !WavePainter.works()) {
         fail(new IllegalStateException("The shader of the pause wave does not work here"));
      }
   }

   static boolean isStarting() {
      return WAVE.isDark() && WAVE.isSweeping() && WAVE.time() == 0.0;
   }

   static void screenChanges(@Nullable Screen now) {
      Minecraft game = Minecraft.getInstance();
      if (game.level != null && game.player != null && MenuStyle.isUranium()) {
         Page page = Page.in(now);
         if (page != null && page.isBeforeWorld()) {
            if (!WAVE.isDark()) {
               finished = finished && !WAVE.isSweeping();
               WAVE.darken(game.gui.screen() == null && MenuSettings.hasAnimation());
               waiting = false;
               faded = MenuSettings.hasAnimation() ? 0.0 : 0.2;
            }
         } else if (now == null) {
            WAVE.light(MenuSettings.hasAnimation() && painter != null);
            finished = false;
            waiting = WAVE.isSweeping();
            if (!waiting) {
               release();
            }
         } else {
            WAVE.light(false);
            waiting = false;
         }
      } else {
         WAVE.light(false);
         release();
      }
   }

   private static void release() {
      waiting = false;
      finished = false;
      checkingWorld = false;
      lastWorldCost = 0L;
      nextLook = 0L;
      if (painter != null) {
         painter.close();
         painter = null;
      }
   }

   private static void fail(Throwable problem) {
      Uranium.LOGGER.error("The wave behind the pause menu failed. The world just gets dark instead", problem);
      broken = true;
      release();
   }

   static void paint(GuiGraphicsExtractor graphics, double seconds) {
      if (!WAVE.isDark()) {
         WAVE.darken(false);
      }

      GameRenderer renderer = Minecraft.getInstance().gameRenderer;
      GuiRenderState gui = renderer.gameRenderState().guiRenderState;
      gui.reset();
      gui.isHudHidden = true;
      if (!broken) {
         try {
            paint(gui, renderer.gameRenderState().windowRenderState, seconds);
            return;
         } catch (RuntimeException | LinkageError e) {
            fail(e);
         }
      }

      faded = Math.min(0.2, faded + seconds);
      graphics.fill(0, 0, graphics.guiWidth(), graphics.guiHeight(), ARGB.color((float)(0.975F * faded / 0.2), 0));
   }

   private static void paint(GuiRenderState gui, WindowRenderState window, double seconds) {
      if (painter == null) {
         painter = new WavePainter();
      }

      if (!painter.fits(window.width, window.height)) {
         painter.resize(window.width, window.height);
         finished = false;
      }

      WAVE.advance(seconds);
      if (goesOn()) {
         finished = false;
         waiting = true;
      } else if (!finished) {
         if (painter.hasScene()) {
            paintPicture();
         } else {
            waiting = true;
         }
      }

      gui.addGuiElement(painter.element(GuiSize.drawn()));
   }

   private static boolean goesOn() {
      return !Minecraft.getInstance().isPaused();
   }

   private static void paintPicture() {
      painter.paintPicture(WAVE, GuiSize.drawn());
      if (!WAVE.isSweeping() && !goesOn()) {
         finished = true;
         painter.forgetScene();
      }
   }

   static long nextLookDelay(long worldFrameNanos) {
      long scaled = worldFrameNanos > 416666666L ? 5000000000L : Math.max(0L, worldFrameNanos) * 12L;
      return Math.clamp(scaled, 500000000L, 5000000000L);
   }

   /** What the last frame was told. Asking hidesWorld() again would change its clocks. */
   public static boolean worldHidden;

   public static boolean hidesWorld() {
      if (!finished) {
         checkingWorld = false;
         return false;
      }

      Minecraft game = Minecraft.getInstance();
      long now = System.nanoTime();
      if (checkingWorld) {
         checkingWorld = false;
         lastWorldCost = Math.max(0L, now - checkStarted);
         nextLook = now + nextLookDelay(lastWorldCost);
      }

      int inView = game.levelRenderer.visibleSections().size();
      if (inView != sections || !game.levelRenderer.hasRenderedAllSections()) {
         sections = inView;
         lastChange = now;
      }

      boolean canHide = WAVE.isDark()
         && game.isPaused()
         && !LastFrame.isWanted()
         && painter != null
         && painter.fits(game.getWindow().getWidth(), game.getWindow().getHeight());
      boolean quiet = now - lastChange > 1000000000L || lastWorldCost >= 100000000L;
      if (canHide && now < nextLook && quiet) {
         return true;
      }

      if (canHide) {
         checkingWorld = true;
         checkStarted = now;
      } else {
         checkingWorld = false;
      }

      nextLook = now + 500000000L;
      return false;
   }

   public static void worldIsDrawn() {
      if (waiting) {
         waiting = false;

         try {
            Minecraft game = Minecraft.getInstance();
            RenderTarget world = game.gameRenderer.mainRenderTarget();
            if (!WAVE.isDark()) {
               WAVE.advance(Menus.get().step());
               if (!WAVE.isSweeping()) {
                  release();
                  return;
               }

               waiting = true;
            }

            painter.capture(world, game.gameRenderer.gameRenderState().levelRenderState.cameraRenderState, game.options.getEffectiveRenderDistance());
            if (WAVE.isDark()) {
               paintPicture();
            } else {
               painter.paint(world.getColorTextureView(), WAVE, GuiSize.drawn());
            }
         } catch (RuntimeException | LinkageError e) {
            fail(e);
         }
      }
   }
}
