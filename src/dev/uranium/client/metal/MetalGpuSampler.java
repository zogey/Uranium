package dev.uranium.client.metal;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.util.OptionalDouble;

final class MetalGpuSampler implements GpuSampler {
   private static final long DESCRIPTOR = Objc.type("MTLSamplerDescriptor");
   private static final long SET_MIN = Objc.selector("setMinFilter:");
   private static final long SET_MAG = Objc.selector("setMagFilter:");
   private static final long SET_MIP = Objc.selector("setMipFilter:");
   private static final long SET_U = Objc.selector("setSAddressMode:");
   private static final long SET_V = Objc.selector("setTAddressMode:");
   private static final long SET_ANISOTROPY = Objc.selector("setMaxAnisotropy:");
   private static final long SET_MAX_LOD = Objc.selector("setLodMaxClamp:");
   private static final long NEW_SAMPLER = Objc.selector("newSamplerStateWithDescriptor:");
   /** A sampler without mipmaps still needs a little room, or Metal uses the filter for near things everywhere. The same number as on Vulkan. */
   private static final double LEAST_LOD = 0.25;
   private static final double ALL_LEVELS = 1000.0;
   private final MetalDevice device;
   private final long handle;
   private final AddressMode u;
   private final AddressMode v;
   private final FilterMode min;
   private final FilterMode mag;
   private final int anisotropy;
   private final OptionalDouble maxLod;
   private boolean closed;

   MetalGpuSampler(MetalDevice device, AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int anisotropy, OptionalDouble maxLod) {
      this.device = device;
      this.u = u;
      this.v = v;
      this.min = min;
      this.mag = mag;
      this.anisotropy = anisotropy;
      this.maxLod = maxLod;
      double lod = maxLod.orElse(ALL_LEVELS);
      long descriptor = Objc.create(DESCRIPTOR);

      try {
         Objc.send(descriptor, SET_MIN, filter(min));
         Objc.send(descriptor, SET_MAG, filter(mag));
         Objc.send(descriptor, SET_MIP, lod > LEAST_LOD ? 2L : 1L);
         Objc.send(descriptor, SET_U, address(u));
         Objc.send(descriptor, SET_V, address(v));
         Objc.send(descriptor, SET_ANISOTROPY, Math.max(1, anisotropy));
         Objc.sendFloat(descriptor, SET_MAX_LOD, (float)Math.max(LEAST_LOD, lod));
         this.handle = Objc.send(device.handle(), NEW_SAMPLER, descriptor);
      } finally {
         Objc.release(descriptor);
      }

      if (this.handle == 0L) {
         throw new IllegalStateException("Metal can't make this sampler");
      }
   }

   private static long filter(FilterMode mode) {
      return switch (mode) {
         case NEAREST -> 0L;
         case LINEAR -> 1L;
      };
   }

   private static long address(AddressMode mode) {
      return switch (mode) {
         case CLAMP_TO_EDGE -> 0L;
         case REPEAT -> 2L;
      };
   }

   long handle() {
      return this.handle;
   }

   @Override
   public AddressMode getAddressModeU() {
      return this.u;
   }

   @Override
   public AddressMode getAddressModeV() {
      return this.v;
   }

   @Override
   public FilterMode getMinFilter() {
      return this.min;
   }

   @Override
   public FilterMode getMagFilter() {
      return this.mag;
   }

   @Override
   public int getMaxAnisotropy() {
      return this.anisotropy;
   }

   @Override
   public OptionalDouble getMaxLod() {
      return this.maxLod;
   }

   @Override
   public boolean isClosed() {
      return this.closed;
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         this.device.encoder().releaseLater(this.handle);
      }
   }
}
