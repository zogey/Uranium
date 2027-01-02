package dev.uranium.client.metal;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import java.util.Collection;
import java.util.List;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLMetal;

/** The window. */
final class MetalSurface implements GpuSurfaceBackend {
   private static final long SET_DEVICE = Objc.selector("setDevice:");
   private static final long SET_PIXELS = Objc.selector("setPixelFormat:");
   private static final long SET_COLORS = Objc.selector("setColorspace:");
   private static final long SET_SIZE = Objc.selector("setDrawableSize:");
   private static final long SET_SYNC = Objc.selector("setDisplaySyncEnabled:");
   private static final long NEXT = Objc.selector("nextDrawable");
   private static final long TEXTURE = Objc.selector("texture");
   private static final long PRESENT = Objc.selector("presentDrawable:");
   private final MetalDevice device;
   private final long view;
   private final long layer;
   private int width;
   private int height;
   private long drawable;

   MetalSurface(MetalDevice device, long window) {
      this.device = device;
      this.view = SDLMetal.SDL_Metal_CreateView(window);
      if (this.view == 0L) {
         throw new IllegalStateException("Failed to create window surface: " + SDLError.SDL_GetError());
      }

      this.layer = SDLMetal.SDL_Metal_GetLayer(this.view);
      Objc.send(this.layer, SET_DEVICE, device.handle());
      Objc.send(this.layer, SET_PIXELS, MetalConst.BGRA8);
      // without this, a screen with more colors than usual shows all of them too strong
      long colors = Objc.standardColors();
      Objc.send(this.layer, SET_COLORS, colors);
      Objc.releaseColors(colors);
   }

   @Override
   public boolean isDXGI() {
      return false;
   }

   @Override
   public Collection<GpuSurface.PresentMode> supportedPresentModes() {
      return List.of(GpuSurface.PresentMode.FIFO, GpuSurface.PresentMode.IMMEDIATE);
   }

   @Override
   public void configure(GpuSurface.Configuration config) throws SurfaceException {
      if (config.width() <= 0 || config.height() <= 0) {
         throw new SurfaceException("The window has no size");
      }

      this.width = config.width();
      this.height = config.height();
      Objc.sendDoubles(this.layer, SET_SIZE, this.width, this.height);
      Objc.send(this.layer, SET_SYNC, config.presentMode() == GpuSurface.PresentMode.FIFO ? 1L : 0L);
   }

   @Override
   public boolean isSuboptimal() {
      return false;
   }

   @Override
   public void acquireNextTexture() throws SurfaceException {
      long pool = Objc.openPool();

      try {
         long next = Objc.send(this.layer, NEXT);
         if (next == 0L) {
            throw new SurfaceException("macOS gave no picture to draw into");
         }

         this.drawable = Objc.retain(next);
      } finally {
         Objc.closePool(pool);
      }
   }

   /** Also asks for it to be shown as soon as the card is done. The game always does both. */
   @Override
   public void blitFromTexture(CommandEncoderBackend commandEncoder, GpuTextureView textureView) {
      MetalCommandEncoder encoder = (MetalCommandEncoder)commandEncoder;
      int shownWidth = Math.min(this.width, textureView.getWidth(0));
      int shownHeight = Math.min(this.height, textureView.getHeight(0));
      boolean whole = shownWidth == this.width && shownHeight == this.height;

      try (MetalPassDescriptor descriptor = new MetalPassDescriptor()) {
         descriptor.color(0, Objc.send(this.drawable, TEXTURE), 0, whole ? MetalConst.LOAD_ANYTHING : MetalConst.CLEAR, MetalConst.STORE);
         long render = encoder.render(descriptor.handle());
         this.device.areas().show(render, ((MetalGpuTextureView)textureView).handle(), shownWidth, shownHeight);
         MetalCommandEncoder.end(render);
      }

      Objc.send(encoder.commands(), PRESENT, this.drawable);
   }

   @Override
   public void present() {
      this.device.encoder().releaseLater(this.drawable);
      this.drawable = 0L;
   }

   @Override
   public void close() {
      if (this.drawable != 0L) {
         this.present();
      }

      SDLMetal.SDL_Metal_DestroyView(this.view);
   }
}
