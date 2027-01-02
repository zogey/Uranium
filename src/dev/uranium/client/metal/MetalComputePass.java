package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Work for the card that draws nothing. Each step sees what the one before it wrote, Metal takes care of that. */
public final class MetalComputePass {
   private static final long SET_PIPELINE = Objc.selector("setComputePipelineState:");
   private static final long SET_BUFFER = Objc.selector("setBuffer:offset:atIndex:");
   private static final long SET_TEXTURE = Objc.selector("setTexture:atIndex:");
   private static final long SET_SAMPLER = Objc.selector("setSamplerState:atIndex:");
   private static final long SET_BYTES = Objc.selector("setBytes:length:atIndex:");
   private static final long DISPATCH = Objc.selector("dispatchThreadgroups:threadsPerThreadgroup:");
   private static final long DISPATCH_INDIRECT = Objc.selector("dispatchThreadgroupsWithIndirectBuffer:indirectBufferOffset:threadsPerThreadgroup:");
   private static final int STRUCT = 16;
   private final long handle;
   private MetalComputePipeline pipeline;

   MetalComputePass(long handle) {
      this.handle = handle;
   }

   /** What is bound stays bound. */
   public MetalComputePass use(MetalComputePipeline pipeline) {
      this.pipeline = pipeline;
      Objc.quick(this.handle, SET_PIPELINE, pipeline.handle());
      return this;
   }

   public MetalComputePass buffer(int binding, GpuBuffer buffer, long offset) {
      Objc.quick(this.handle, SET_BUFFER, ((MetalGpuBuffer)buffer).handle(), offset, binding);
      return this;
   }

   public MetalComputePass texels(int binding, GpuBuffer buffer, GpuFormat format) {
      Objc.quick(this.handle, SET_TEXTURE, ((MetalGpuBuffer)buffer).texels(0L, buffer.size(), format), binding);
      return this;
   }

   public MetalComputePass texture(int binding, GpuTextureView view, GpuSampler sampler) {
      Objc.quick(this.handle, SET_TEXTURE, ((MetalGpuTextureView)view).handle(), binding);
      Objc.quick(this.handle, SET_SAMPLER, ((MetalGpuSampler)sampler).handle(), binding);
      return this;
   }

   public MetalComputePass constants(ByteBuffer data) {
      int length = (data.remaining() + STRUCT - 1) / STRUCT * STRUCT;

      try (MemoryStack stack = MemoryStack.stackPush()) {
         long copy = stack.ncalloc(STRUCT, 1, length);
         MemoryUtil.memCopy(MemoryUtil.memAddress(data), copy, data.remaining());
         Objc.quick(this.handle, SET_BYTES, copy, length, MetalComputePipeline.PUSH_CONSTANTS);
      }

      return this;
   }

   public void run(int groupsX, int groupsY) {
      if (groupsX > 0 && groupsY > 0) {
         try (MemoryStack stack = MemoryStack.stackPush()) {
            Objc.quick(this.handle, DISPATCH, MemoryUtil.memAddress(stack.longs(groupsX, groupsY, 1L)), this.lanes(stack));
         }
      }
   }

   /** As many groups as the three numbers at this place say when the card gets there. */
   public void runAsTold(GpuBuffer numbers, long offset) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         Objc.quick(this.handle, DISPATCH_INDIRECT, ((MetalGpuBuffer)numbers).handle(), offset, this.lanes(stack));
      }
   }

   private long lanes(MemoryStack stack) {
      int[] size = this.pipeline.size();
      return MemoryUtil.memAddress(stack.longs(size[0], size[1], size[2]));
   }
}
