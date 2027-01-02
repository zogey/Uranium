package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.common.BaseGpuTexture;

final class MetalGpuTexture extends BaseGpuTexture {
   private static final long DESCRIPTOR = Objc.type("MTLTextureDescriptor");
   private static final long SET_TYPE = Objc.selector("setTextureType:");
   private static final long SET_FORMAT = Objc.selector("setPixelFormat:");
   private static final long SET_WIDTH = Objc.selector("setWidth:");
   private static final long SET_HEIGHT = Objc.selector("setHeight:");
   private static final long SET_LEVELS = Objc.selector("setMipmapLevelCount:");
   private static final long SET_LAYERS = Objc.selector("setArrayLength:");
   private static final long SET_USAGE = Objc.selector("setUsage:");
   private static final long SET_STORAGE = Objc.selector("setStorageMode:");
   private static final long NEW_TEXTURE = Objc.selector("newTextureWithDescriptor:");
   private final MetalDevice device;
   private final long handle;
   private final int type;
   private boolean closed;
   private int users = 1;

   MetalGpuTexture(MetalDevice device, @GpuTexture.Usage int usage, String label, GpuFormat format, int width, int height, int layers, int levels) {
      super(usage, label, format, width, height, layers, levels);
      this.device = device;
      this.type = (usage & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) != 0
         ? MetalConst.TEXTURE_CUBE
         : layers > 1 ? MetalConst.TEXTURE_2D_ARRAY : MetalConst.TEXTURE_2D;
      long descriptor = Objc.create(DESCRIPTOR);

      try {
         Objc.send(descriptor, SET_TYPE, this.type);
         Objc.send(descriptor, SET_FORMAT, MetalConst.pixels(format));
         Objc.send(descriptor, SET_WIDTH, width);
         Objc.send(descriptor, SET_HEIGHT, height);
         Objc.send(descriptor, SET_LEVELS, levels);
         if (this.type == MetalConst.TEXTURE_2D_ARRAY) {
            Objc.send(descriptor, SET_LAYERS, layers);
         }

         // the window reads what is shown, so every texture may be read
         Objc.send(
            descriptor, SET_USAGE, (usage & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0 ? MetalConst.USAGE_READ | MetalConst.USAGE_TARGET : MetalConst.USAGE_READ
         );
         Objc.send(descriptor, SET_STORAGE, MetalConst.STORAGE_PRIVATE);
         this.handle = Objc.send(device.handle(), NEW_TEXTURE, descriptor);
      } finally {
         Objc.release(descriptor);
      }

      if (this.handle == 0L) {
         throw new GpuOutOfMemoryException("Metal has no room for a texture of " + width + "x" + height + " in " + format);
      }

      if (!label.isEmpty()) {
         Objc.label(this.handle, label);
      }
   }

   long handle() {
      return this.handle;
   }

   int type() {
      return this.type;
   }

   void addUser() {
      this.users++;
   }

   void removeUser() {
      if (--this.users == 0) {
         this.device.encoder().releaseLater(this.handle);
      }
   }

   @Override
   public boolean isClosed() {
      return this.closed;
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         this.removeUser();
      }
   }
}
