package dev.uranium.client.metal;

import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.api.device.GpuBackend;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.util.PlatformUtil;
import dev.uranium.Uranium;
import dev.uranium.mixin.UraniumMixinPlugin;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLVideo;

/**
 * Draws the whole game with Metal instead of Vulkan, on Macs with an M chip. Off unless uranium.properties says metal=true or the game starts with
 * -Duranium.metal=true. If it can't start, the game takes Vulkan as if this wasn't here.
 */
public final class MetalBackend implements GpuBackend {
   static final String NAME = "Metal";
   private static final String LINE = "metal";
   private static final String PROPERTY = "uranium.metal";
   private static final boolean DEBUG = Boolean.getBoolean("uranium.metal.debug");
   private static final long WINDOW_FOR_METAL = 0x20000000L;
   /** The M1. */
   private static final long APPLE_7 = 1007L;

   public static boolean isWanted() {
      String asked = System.getProperty(PROPERTY);
      return PlatformUtil.IS_MACOS
         && PlatformUtil.IS_AARCH64
         && (asked != null ? Boolean.parseBoolean(asked) : UraniumMixinPlugin.states().choices().get(LINE, false));
   }

   @Override
   public String getName() {
      return NAME;
   }

   /** It is a part of macOS. */
   @Override
   public void loadLibrary() {
   }

   @Override
   public void unloadLibrary() {
   }

   @Override
   public long createWindow(@Nullable String title, int width, int height, long flags) {
      return SDLVideo.SDL_CreateWindow(title, width, height, WINDOW_FOR_METAL | flags);
   }

   @Override
   public GpuDevice createDevice(String applicationName, int applicationVersion, GpuDebugOptions debugOptions) throws BackendCreationException {
      try {
         boolean debug = DEBUG || debugOptions.useValidationLayers();
         if (debug) {
            // Both have to be there before the first device. Instead of ending the game, a mistake is written into its output.
            Objc.environment("MTL_DEBUG_LAYER", "1");
            Objc.environment("MTL_DEBUG_LAYER_ERROR_MODE", "nslog");
            Uranium.LOGGER.info("Metal checks every call, that is slow");
         }

         return new FrontendGpuDevice(new MetalDevice(findCard(), debug), debugOptions);
      } catch (RuntimeException | LinkageError e) {
         Uranium.LOGGER.error("Metal could not be started", e);
         throw new BackendCreationException("Metal could not be started: " + e, BackendCreationException.Reason.PLATFORM_ERROR);
      }
   }

   private static long findCard() throws BackendCreationException {
      long card = Objc.defaultDevice();
      if (card == 0L) {
         throw new BackendCreationException("This Mac has no graphics card for Metal", BackendCreationException.Reason.PLATFORM_ERROR);
      }

      long event = Objc.send(card, Objc.selector("newSharedEvent"));
      boolean canWait = Objc.knows(event, MetalCommandEncoder.WAIT);
      Objc.release(event);
      if (!canWait || !Objc.isTrue(Objc.send(card, Objc.selector("supportsFamily:"), APPLE_7))) {
         Objc.release(card);
         throw new BackendCreationException("Metal needs an M chip and macOS 12 or newer", BackendCreationException.Reason.PLATFORM_ERROR);
      }

      return card;
   }
}
