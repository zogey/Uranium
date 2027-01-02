package dev.uranium.client.metal;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.util.Mth;
import org.lwjgl.system.MemoryUtil;

/** Memory for one frame. The card reads the same bytes the game writes, so "staging" and "gpu" are one here and nothing is copied. */
final class MetalTransientMemory implements TransientMemory {
   private static final long BLOCK = 524288L;
   private static final long CPU_ALIGNMENT = 16L;
   private static final long GPU_ALIGNMENT = Long.highestOneBit(Long.MAX_VALUE);
   private final MetalDevice device;
   private final MetalCommandEncoder encoder;
   private final TransientBlockAllocator<TransientBlockAllocator.Allocator.CpuBlock> cpu = new TransientBlockAllocator<>(
      BLOCK, CPU_ALIGNMENT, TransientBlockAllocator.Allocator.CpuBlock.memalloc()
   );
   private final TransientBlockAllocator<Block> blocks;
   private long submit;

   MetalTransientMemory(MetalDevice device, MetalCommandEncoder encoder) {
      this.device = device;
      this.encoder = encoder;
      // Blocks are only given back after the card is done with them, see endSubmit.
      this.blocks = new TransientBlockAllocator<>(
         BLOCK, GPU_ALIGNMENT, TransientBlockAllocator.Allocator.create(size -> block(device, size), block -> Objc.release(block.handle))
      );
   }

   private static Block block(MetalDevice device, long size) {
      long handle = MetalGpuBuffer.allocate(device, size);
      return new Block(handle, MetalGpuBuffer.contents(handle), size);
   }

   void endSubmit() {
      this.cpu.rotate().run();
      this.encoder.later(this.blocks.rotate());
      this.submit++;
   }

   void close() {
      this.cpu.close();
      this.blocks.close();
   }

   private MetalGpuBuffer buffer(Block block, @GpuBuffer.Usage int usage) {
      return new Transient(block, usage);
   }

   @Override
   public ByteBuffer allocateCpu(long size, long alignment, long minimum, long element) {
      TransientBlockAllocator.Allocation<TransientBlockAllocator.Allocator.CpuBlock> part = this.cpu.allocate(size, alignment, minimum, element);
      return MemoryUtil.memByteBuffer(part.block().address() + part.offset(), (int)part.size());
   }

   @Override
   public GpuBufferSlice.MappedView allocateStaging(long size, long alignment, @GpuBuffer.Usage int usage, long minimum, long element) {
      TransientBlockAllocator.Allocation<Block> part = this.blocks.allocate(size, alignment, minimum, element);
      MetalGpuBuffer buffer = this.buffer(part.block(), usage);
      ByteBuffer bytes = MemoryUtil.memByteBuffer(buffer.address() + part.offset(), (int)part.size());
      return new GpuBufferSlice.MappedView(new GpuBufferSlice(buffer, part.offset(), part.size()), bytes, () -> {});
   }

   @Override
   public GpuBufferSlice allocateGpu(long size, long alignment, @GpuBuffer.Usage int usage, long minimum, long element) {
      TransientBlockAllocator.Allocation<Block> part = this.blocks.allocate(size, alignment, minimum, element);
      return new GpuBufferSlice(this.buffer(part.block(), usage), part.offset(), part.size());
   }

   @Override
   public GpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, @GpuBuffer.Usage int usage, long minimum, long element) {
      return this.allocateStaging(size, alignment, usage, minimum, element);
   }

   @Override
   public GpuBufferSlice uploadStaging(List<ByteBuffer> data, long alignment, @GpuBuffer.Usage int usage, long minimum, long element) {
      long total = 0L;

      for (ByteBuffer bytes : data) {
         total = Mth.roundToward(total + bytes.remaining(), alignment);
      }

      GpuBufferSlice.MappedView target = this.allocateStaging(total, alignment, usage, minimum, element);
      long address = MemoryUtil.memAddress(target.data());
      long room = target.slice().length();
      long offset = 0L;

      for (ByteBuffer bytes : data) {
         if (offset >= room) {
            break;
         }

         MemoryUtil.memCopy(MemoryUtil.memAddress(bytes), address + offset, Math.min(room - offset, bytes.remaining()));
         offset = Mth.roundToward(offset + bytes.remaining(), alignment);
      }

      return target.slice();
   }

   @Override
   public GpuBufferSlice uploadGpu(List<ByteBuffer> data, long alignment, @GpuBuffer.Usage int usage, long minimum, long element) {
      return this.uploadStaging(data, alignment, usage, minimum, element);
   }

   @Override
   public List<GpuBufferSlice> multiUploadStaging(List<ByteBuffer> data, long alignment, @GpuBuffer.Usage int usage) {
      List<GpuBufferSlice> result = new ArrayList<>(data.size());

      for (ByteBuffer bytes : data) {
         GpuBufferSlice.MappedView target = this.allocateStaging(bytes.remaining(), alignment, usage, bytes.remaining(), 1L);
         MemoryUtil.memCopy(bytes, target.data());
         result.add(target.slice());
      }

      return result;
   }

   @Override
   public List<GpuBufferSlice> multiUploadGpu(List<ByteBuffer> data, long alignment, @GpuBuffer.Usage int usage) {
      return this.multiUploadStaging(data, alignment, usage);
   }

   private record Block(long handle, long address, long size) implements TransientBlockAllocator.Allocator.Block {
      @Override
      public boolean suboptimal() {
         return false;
      }
   }

   /** A view of a block that ends with the frame. The block itself belongs to the allocator. */
   private final class Transient extends MetalGpuBuffer {
      private final long madeIn = MetalTransientMemory.this.submit;
      private boolean closed;

      private Transient(Block block, @GpuBuffer.Usage int usage) {
         super(MetalTransientMemory.this.device, block.handle, block.address, usage, block.size);
      }

      @Override
      public boolean isClosed() {
         return this.closed || this.madeIn < MetalTransientMemory.this.submit;
      }

      @Override
      public void close() {
         this.closed = true;
      }

      @Override
      public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
         throw new IllegalStateException("Cannot map transient buffer");
      }
   }
}
