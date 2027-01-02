package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException;
import com.mojang.renderpearl.backend.common.BaseGpuBuffer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** The processor and the graphics card of an M chip share their memory, so every buffer can be written directly and nothing has to be unmapped. */
class MetalGpuBuffer extends BaseGpuBuffer {
   private static final long NEW_BUFFER = Objc.selector("newBufferWithLength:options:");
   private static final long CONTENTS = Objc.selector("contents");
   private static final long TEXEL_DESCRIPTOR = Objc.selector("textureBufferDescriptorWithPixelFormat:width:resourceOptions:usage:");
   private static final long NEW_TEXTURE = Objc.selector("newTextureWithDescriptor:offset:bytesPerRow:");
   private static final long DESCRIPTOR = Objc.type("MTLTextureDescriptor");
   /** Room behind the end: a shader may read a whole struct where the game only wrote the used part, and rows of texels are longer than the last one. */
   private static final long ROUNDED = 256L;
   private final MetalDevice device;
   private final long handle;
   private final long address;
   private final boolean borrowed;
   private boolean closed;
   private int mapped;
   private long texels;
   private long texelsOffset;
   private long texelsLength;
   private @Nullable GpuFormat texelsFormat;

   MetalGpuBuffer(MetalDevice device, @GpuBuffer.Usage int usage, long size) {
      super(usage, size);
      this.device = device;
      this.handle = allocate(device, size);
      this.address = contents(this.handle);
      this.borrowed = false;
   }

   /** Memory that belongs to somebody else and is only used in this frame. */
   MetalGpuBuffer(MetalDevice device, long handle, long address, @GpuBuffer.Usage int usage, long size) {
      super(usage, size);
      this.device = device;
      this.handle = handle;
      this.address = address;
      this.borrowed = true;
   }

   static long contents(long handle) {
      return Objc.send(handle, CONTENTS);
   }

   static long allocate(MetalDevice device, long size) {
      long handle = Objc.send(device.handle(), NEW_BUFFER, rounded(Math.max(size, 1L)), 0L);
      if (handle == 0L) {
         throw new GpuOutOfMemoryException("Metal has no room for a buffer of " + size + " bytes");
      }

      return handle;
   }

   private static long rounded(long size) {
      return (size + ROUNDED - 1L) / ROUNDED * ROUNDED;
   }

   final long handle() {
      return this.handle;
   }

   final long address() {
      return this.address;
   }

   /** The same bytes as a row of texels. Kept as long as the same part is asked for. */
   final long texels(long offset, long length, GpuFormat format) {
      if (this.texels != 0L && this.texelsOffset == offset && this.texelsLength == length && this.texelsFormat == format) {
         return this.texels;
      }

      this.forgetTexels();
      long pool = Objc.openPool();

      try {
         long width = Math.max(1L, length / format.blockSize());
         long descriptor = Objc.send(DESCRIPTOR, TEXEL_DESCRIPTOR, MetalConst.pixels(format), width, 0L, MetalConst.USAGE_READ);
         this.texels = Objc.send(this.handle, NEW_TEXTURE, descriptor, offset, rounded(width * format.blockSize()));
      } finally {
         Objc.closePool(pool);
      }

      if (this.texels == 0L) {
         throw new IllegalStateException("Metal can't read " + length + " bytes at " + offset + " as " + format);
      }

      if (this.borrowed) {
         // nobody closes these, and the frame they are for ends before this is done
         this.device.encoder().releaseLater(this.texels);
      }

      this.texelsOffset = offset;
      this.texelsLength = length;
      this.texelsFormat = format;
      return this.texels;
   }

   private void forgetTexels() {
      if (this.texels != 0L && !this.borrowed) {
         this.device.encoder().releaseLater(this.texels);
      }

      this.texels = 0L;
   }

   @Override
   public boolean isClosed() {
      return this.closed;
   }

   @Override
   public void close() {
      if (!this.closed) {
         this.closed = true;
         if (this.mapped != 0) {
            throw new IllegalStateException("Attempt to close a mapped buffer");
         }

         this.forgetTexels();
         this.device.encoder().releaseLater(this.handle);
      }
   }

   @Override
   public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
      if (this.isClosed()) {
         throw new IllegalStateException("Buffer already closed");
      } else if (!read && !write) {
         throw new IllegalArgumentException("At least read or write must be true");
      } else if (read && (this.usage() & GpuBuffer.USAGE_MAP_READ) == 0) {
         throw new IllegalStateException("Buffer is not readable");
      } else if (write && (this.usage() & GpuBuffer.USAGE_MAP_WRITE) == 0) {
         throw new IllegalStateException("Buffer is not writable");
      } else if (length > Integer.MAX_VALUE) {
         throw new IllegalArgumentException("Mapping buffer slice larger than 2GB is not supported");
      }

      GpuBufferSlice slice = this.slice(offset, length);
      this.mapped++;
      return new GpuBufferSlice.MappedView(slice, MemoryUtil.memByteBuffer(this.address + offset, (int)length), new Runnable() {
         private boolean done;

         @Override
         public void run() {
            if (!this.done) {
               this.done = true;
               MetalGpuBuffer.this.mapped--;
            }
         }
      });
   }
}
