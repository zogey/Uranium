package dev.uranium.client.metal;

import com.mojang.renderpearl.backend.common.BaseGpuTextureView;

final class MetalGpuTextureView extends BaseGpuTextureView {
   private static final long NEW_VIEW = Objc.selector("newTextureViewWithPixelFormat:textureType:levels:slices:");
   private final MetalDevice device;
   private final MetalGpuTexture texture;
   private final long handle;
   private final boolean own;
   private boolean closed;

   MetalGpuTextureView(MetalDevice device, MetalGpuTexture texture, int baseLevel, int levels) {
      super(texture, baseLevel, levels);
      this.device = device;
      this.texture = texture;
      this.own = baseLevel != 0 || levels != texture.getMipLevels() || texture.type() == MetalConst.TEXTURE_2D_ARRAY;
      this.handle = this.own ? view(texture, baseLevel, levels) : texture.handle();
      texture.addUser();
   }

   private static long view(MetalGpuTexture texture, int baseLevel, int levels) {
      // Like the game's own renderers: a cube has all its sides, of a stack of layers only the first one is seen.
      boolean cube = texture.type() == MetalConst.TEXTURE_CUBE;
      long result = Objc.sendRanges(
         texture.handle(),
         NEW_VIEW,
         MetalConst.pixels(texture.getFormat()),
         cube ? MetalConst.TEXTURE_CUBE : MetalConst.TEXTURE_2D,
         baseLevel,
         levels,
         0L,
         cube ? 6L : 1L
      );
      if (result == 0L) {
         throw new IllegalStateException("Metal can't make a view of levels " + baseLevel + " to " + (baseLevel + levels - 1));
      }

      return result;
   }

   long handle() {
      return this.handle;
   }

   @Override
   public boolean isClosed() {
      return this.closed;
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         if (this.own) {
            this.device.encoder().releaseLater(this.handle);
         }

         this.texture.removeUser();
      }
   }
}
