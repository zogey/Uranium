package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import dev.uranium.client.texture.MovingState;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkDrawIndirectCommand;

/**
 * A render pass of the game. Metal has no subpasses, so each of them is an encoder of its own. What one leaves for the next goes through memory and is read
 * as an ordinary texture at the same pixel.
 */
final class MetalRenderPass implements RenderPassBackend {
   private static final long SET_PIPELINE = Objc.selector("setRenderPipelineState:");
   private static final long SET_DEPTH_STENCIL = Objc.selector("setDepthStencilState:");
   private static final long SET_CULL = Objc.selector("setCullMode:");
   private static final long SET_FILL = Objc.selector("setTriangleFillMode:");
   private static final long SET_BIAS = Objc.selector("setDepthBias:slopeScale:clamp:");
   private static final long SET_REFERENCES = Objc.selector("setStencilFrontReferenceValue:backReferenceValue:");
   private static final long SET_VIEWPORT = Objc.selector("setViewport:");
   private static final long SET_SCISSOR = Objc.selector("setScissorRect:");
   private static final long[] SET_BUFFER = {Objc.selector("setVertexBuffer:offset:atIndex:"), Objc.selector("setFragmentBuffer:offset:atIndex:")};
   private static final long[] SET_OFFSET = {Objc.selector("setVertexBufferOffset:atIndex:"), Objc.selector("setFragmentBufferOffset:atIndex:")};
   private static final long[] SET_BYTES = {Objc.selector("setVertexBytes:length:atIndex:"), Objc.selector("setFragmentBytes:length:atIndex:")};
   private static final long[] SET_TEXTURE = {Objc.selector("setVertexTexture:atIndex:"), Objc.selector("setFragmentTexture:atIndex:")};
   private static final long[] SET_SAMPLER = {Objc.selector("setVertexSamplerState:atIndex:"), Objc.selector("setFragmentSamplerState:atIndex:")};
   private static final long DRAW = Objc.selector("drawPrimitives:vertexStart:vertexCount:instanceCount:baseInstance:");
   private static final long DRAW_INDEXED = Objc.selector(
      "drawIndexedPrimitives:indexCount:indexType:indexBuffer:indexBufferOffset:instanceCount:baseVertex:baseInstance:"
   );
   private static final long DRAW_INDIRECT = Objc.selector("drawPrimitives:indirectBuffer:indirectBufferOffset:");
   private static final long DRAW_INDEXED_INDIRECT = Objc.selector(
      "drawIndexedPrimitives:indexType:indexBuffer:indexBufferOffset:indirectBuffer:indirectBufferOffset:"
   );
   private static final long SET_COLOR_STORE = Objc.selector("setColorStoreAction:atIndex:");
   private static final long SET_DEPTH_STORE = Objc.selector("setDepthStoreAction:");
   private static final long SET_STENCIL_STORE = Objc.selector("setStencilStoreAction:");
   private static final long PUSH_GROUP = Objc.selector("pushDebugGroup:");
   private static final long POP_GROUP = Objc.selector("popDebugGroup");
   private static final int VERTEX = 0;
   private static final int FRAGMENT = 1;
   private static final int STAGES = 2;
   private static final int SLOTS = 31;
   private static final int UNUSED = -1;
   /** A struct in Metal's language is as long as a multiple of this, also if the game's data ends before. */
   private static final int STRUCT = 16;
   private final MetalDevice device;
   private final MetalCommandEncoder encoder;
   private RenderPassDescriptor descriptor;
   private final int width;
   private final int height;
   private final int[] firstUse;
   private final int[] lastUse;
   private final List<Stamp> timestamps = new ArrayList<>(0);
   private final @Nullable GpuBufferSlice[] vertexBuffers = new GpuBufferSlice[CompiledRenderPipeline.CreateInfo.MAX_VERTEX_BUFFERS];
   private @Nullable Object[] uniforms = new Object[0];
   private final long[][] boundBuffers = new long[STAGES][SLOTS];
   private final long[][] boundOffsets = new long[STAGES][SLOTS];
   private final long[][] boundTextures = new long[STAGES][SLOTS];
   private final long[][] boundSamplers = new long[STAGES][SLOTS];
   private int subpass;
   /** The pass was interrupted and goes on: nothing is cleared or forgotten again. */
   private boolean resumed;
   private long handle;
   private int groups;
   private @Nullable MetalRenderPipeline pipeline;
   /** One bit for each uniform that Metal doesn't know yet. */
   private long changed;
   private long depthStencil;
   private boolean cull;
   private boolean wireframe;
   private float depthBias;
   private float depthSlope;
   private int references;
   private @Nullable MetalGpuBuffer indexBuffer;
   private IndexType indexType = IndexType.SHORT;
   private int viewX;
   private int viewY;
   private int viewWidth;
   private int viewHeight;
   private float depthEnd = 1.0F;
   private int cutX;
   private int cutY;
   private int cutWidth;
   private int cutHeight;

   record Stamp(GpuQueryPool pool, int index) {
   }

   MetalRenderPass(MetalDevice device, MetalCommandEncoder encoder, RenderPassDescriptor descriptor) {
      this.device = device;
      this.encoder = encoder;
      this.descriptor = descriptor;
      this.width = descriptor.attachments().getFirst().textureView().getWidth(0);
      this.height = descriptor.attachments().getFirst().textureView().getHeight(0);
      int count = descriptor.attachments().size();
      this.firstUse = new int[count];
      this.lastUse = new int[count];
      Arrays.fill(this.firstUse, UNUSED);
      Arrays.fill(this.lastUse, UNUSED);

      for (RenderPassLayout.Subpass part : descriptor.layout().subpasses()) {
         for (int i = 0; i < part.colorAttachments().size(); i++) {
            this.uses(part.colorAttachments().getByte(i), part.index());
         }

         for (int i = 0; i < part.inputAttachments().size(); i++) {
            this.uses(part.inputAttachments().getByte(i), part.index());
         }

         this.uses(part.depthStencilAttachment(), part.index());
      }

      RenderPass.RenderArea area = descriptor.renderArea();
      this.viewWidth = this.width;
      this.viewHeight = this.height;
      this.cutX = area.x();
      this.cutY = area.y();
      this.cutWidth = area.width();
      this.cutHeight = area.height();
      this.begin();
   }

   private void uses(int attachment, int part) {
      if (attachment != UNUSED) {
         if (this.firstUse[attachment] == UNUSED) {
            this.firstUse[attachment] = part;
         }

         this.lastUse[attachment] = part;
      }
   }

   private boolean isWhole() {
      RenderPass.RenderArea area = this.descriptor.renderArea();
      return area.x() == 0 && area.y() == 0 && area.width() == this.width && area.height() == this.height;
   }

   private int loading(int attachment) {
      RenderPassDescriptor.Attachment what = this.descriptor.attachments().get(attachment);
      // Metal always clears or forgets everything, also what lies outside of the area the pass is for.
      if (this.resumed || this.firstUse[attachment] != this.subpass || !this.isWhole()) {
         return MetalConst.LOAD;
      }

      return what.clearValue() != null ? MetalConst.CLEAR : what.load() ? MetalConst.LOAD : MetalConst.LOAD_ANYTHING;
   }

   private int storing(int attachment) {
      return this.lastUse[attachment] != this.subpass || !this.isWhole() || this.descriptor.attachments().get(attachment).store()
         ? MetalConst.STORE
         : MetalConst.STORE_LATER;
   }

   private void begin() {
      RenderPassLayout.Subpass part = this.descriptor.layout().subpass(this.subpass);

      try (MetalPassDescriptor target = new MetalPassDescriptor()) {
         for (int i = 0; i < part.colorAttachments().size(); i++) {
            int attachment = part.colorAttachments().getByte(i);
            if (attachment != UNUSED) {
               RenderPassDescriptor.Attachment what = this.descriptor.attachments().get(attachment);
               int load = this.loading(attachment);
               target.color(i, ((MetalGpuTextureView)what.textureView()).handle(), 0, load, this.storing(attachment));
               if (load == MetalConst.CLEAR) {
                  target.clearColor(i, what.clearValue().color());
               }
            }
         }

         int attachment = part.depthStencilAttachment();
         if (attachment != UNUSED) {
            RenderPassDescriptor.Attachment what = this.descriptor.attachments().get(attachment);
            GpuFormat format = what.textureView().texture().getFormat();
            long texture = ((MetalGpuTextureView)what.textureView()).handle();
            int load = this.loading(attachment);
            if (format.hasDepthAspect()) {
               target.depth(texture, 0, load, this.storing(attachment));
               if (load == MetalConst.CLEAR) {
                  target.clearDepth(what.clearValue().depth());
               }
            }

            if (format.hasStencilAspect()) {
               target.stencil(texture, 0, load, this.storing(attachment));
               if (load == MetalConst.CLEAR) {
                  target.clearStencil(what.clearValue().stencil() & 0xFF);
               }
            }
         }

         this.handle = this.encoder.render(target.handle());
      }

      if (this.device.isDebuggingEnabled()) {
         Objc.label(this.handle, this.descriptor.label().get());
      }

      this.forget();
      if (!this.isWhole() && !this.resumed) {
         this.clearArea(part);
      }

      this.sendViewport();
      this.sendScissor();

      for (int slot = 0; slot < this.vertexBuffers.length; slot++) {
         this.bindVertexBuffer(slot);
      }
   }

   /** A new encoder knows nothing of what was set before. */
   private void forget() {
      for (int stage = 0; stage < STAGES; stage++) {
         Arrays.fill(this.boundBuffers[stage], 0L);
         Arrays.fill(this.boundTextures[stage], 0L);
         Arrays.fill(this.boundSamplers[stage], 0L);
      }

      this.pipeline = null;
      this.depthStencil = 0L;
      this.cull = false;
      this.wireframe = false;
      this.depthBias = 0.0F;
      this.depthSlope = 0.0F;
      this.references = 0;
   }

   private void clearArea(RenderPassLayout.Subpass part) {
      RenderPassDescriptor.@Nullable Attachment[] colors = new RenderPassDescriptor.Attachment[part.colorAttachments().size()];
      boolean any = false;

      for (int i = 0; i < colors.length; i++) {
         int attachment = part.colorAttachments().getByte(i);
         colors[i] = attachment == UNUSED ? null : this.descriptor.attachments().get(attachment);
         any |= colors[i] != null && this.isClearedNow(attachment);
      }

      int depth = part.depthStencilAttachment();
      if (any || depth != UNUSED && this.isClearedNow(depth)) {
         this.sendScissor();
         this.device.areas().clear(this.handle, colors, i -> this.isClearedNow(part.colorAttachments().getByte(i)),
            depth == UNUSED ? null : this.descriptor.attachments().get(depth), depth != UNUSED && this.isClearedNow(depth));
      }
   }

   private boolean isClearedNow(int attachment) {
      return this.firstUse[attachment] == this.subpass && this.descriptor.attachments().get(attachment).clearValue() != null;
   }

   /** What isn't needed after the pass isn't written to memory, unless the pass goes on after a break. */
   private void finish(boolean goesOn) {
      RenderPassLayout.Subpass part = this.descriptor.layout().subpass(this.subpass);
      long action = goesOn ? MetalConst.STORE : MetalConst.STORE_NOTHING;

      for (int i = 0; i < part.colorAttachments().size(); i++) {
         int attachment = part.colorAttachments().getByte(i);
         if (attachment != UNUSED && this.storing(attachment) == MetalConst.STORE_LATER) {
            Objc.send(this.handle, SET_COLOR_STORE, action, i);
         }
      }

      int depth = part.depthStencilAttachment();
      if (depth != UNUSED && this.storing(depth) == MetalConst.STORE_LATER) {
         GpuFormat format = this.descriptor.attachments().get(depth).textureView().texture().getFormat();
         if (format.hasDepthAspect()) {
            Objc.send(this.handle, SET_DEPTH_STORE, action);
         }

         if (format.hasStencilAspect()) {
            Objc.send(this.handle, SET_STENCIL_STORE, action);
         }
      }

      for (; this.groups > 0; this.groups--) {
         Objc.send(this.handle, POP_GROUP);
      }

      MetalCommandEncoder.end(this.handle);
      this.handle = 0L;
   }

   /** Another pass of the game with the same pictures. For the card it is still this one. */
   void goOn(RenderPassDescriptor next) {
      this.descriptor = next;
      this.depthEnd = 1.0F;
      Arrays.fill(this.uniforms, null);
      Arrays.fill(this.vertexBuffers, null);
      this.indexBuffer = null;
      this.setViewport(0, 0, this.width, this.height);
      this.disableScissor();
      RenderPassLayout.Subpass part = next.layout().subpass(0);
      int depth = part.depthStencilAttachment();
      if (depth != UNUSED && next.attachments().get(depth).clearValue() != null) {
         // The depth the pass would have begun with has its place among the draws here.
         this.clearArea(part);
         this.forget();
         this.sendViewport();
      }

      if (this.device.isDebuggingEnabled()) {
         Objc.label(this.handle, next.label().get());
      }
   }

   void end() {
      this.finish(false);
   }

   void suspend(Runnable work) {
      this.finish(true);

      try {
         this.encoder.without(this, work);
      } finally {
         this.resumed = true;
         this.begin();
      }
   }

   List<Stamp> timestamps() {
      return this.timestamps;
   }

   @Override
   public void nextSubpass() {
      this.finish(false);
      this.subpass++;
      this.resumed = false;
      this.begin();
   }

   @Override
   public void pushDebugGroup(Supplier<String> label) {
      if (this.device.isDebuggingEnabled()) {
         long pool = Objc.openPool();

         try {
            Objc.send(this.handle, PUSH_GROUP, Objc.string(label.get()));
            this.groups++;
         } finally {
            Objc.closePool(pool);
         }
      }
   }

   @Override
   public void popDebugGroup() {
      // None left if the group began in an earlier subpass.
      if (this.groups > 0) {
         this.groups--;
         Objc.send(this.handle, POP_GROUP);
      }
   }

   @Override
   public void setPipeline(BackendRenderPipeline pipeline) {
      MetalRenderPipeline next = (MetalRenderPipeline)pipeline;
      if (this.pipeline != next) {
         Objc.quick(this.handle, SET_PIPELINE, next.handle());
      }

      this.pipeline = next;
      if (this.depthStencil != next.depthStencil()) {
         this.depthStencil = next.depthStencil();
         Objc.quick(this.handle, SET_DEPTH_STENCIL, this.depthStencil);
      }

      if (this.cull != next.cull()) {
         this.cull = next.cull();
         Objc.quick(this.handle, SET_CULL, this.cull ? 2L : 0L);
      }

      if (this.wireframe != next.wireframe()) {
         this.wireframe = next.wireframe();
         Objc.quick(this.handle, SET_FILL, this.wireframe ? 1L : 0L);
      }

      if (this.depthBias != next.depthBias() || this.depthSlope != next.depthSlope()) {
         this.depthBias = next.depthBias();
         this.depthSlope = next.depthSlope();
         Objc.sendFloats(this.handle, SET_BIAS, this.depthBias, this.depthSlope, 0.0F);
      }

      int wanted = next.frontReference() << 8 | next.backReference();
      if (this.references != wanted) {
         this.references = wanted;
         Objc.quick(this.handle, SET_REFERENCES, next.frontReference(), next.backReference());
      }

      // The game sets everything it has again after this.
      if (this.uniforms.length < next.bindings()) {
         this.uniforms = new Object[next.bindings()];
      } else {
         Arrays.fill(this.uniforms, null);
      }

      this.changed = -1L;
   }

   /** The pipeline has these uniforms and no others, MovingTextures has looked. */
   void drawMoving(MovingState state, int frame, GpuBufferSlice place, GpuSampler sampler, int corners, int firstCorner) {
      for (MetalShaders.Place uniform : this.pipeline.places()) {
         boolean isBuffer = uniform.uniform().type() == UniformType.UNIFORM_BUFFER;
         long what = isBuffer
            ? ((MetalGpuBuffer)place.buffer()).handle()
            : ((MetalGpuTextureView)state.uranium$picture(frame, uniform.uniform().name().equals("NextSprite"))).handle();

         for (int stage = 0; stage < STAGES; stage++) {
            if (!(stage == VERTEX ? uniform.inVertex() : uniform.inFragment())) {
               continue;
            }

            if (isBuffer) {
               this.bindBuffer(stage, uniform.buffer(), what, place.offset());
            } else {
               this.bindTexture(stage, uniform.texture(), what);
               this.bindSampler(stage, uniform.sampler(), ((MetalGpuSampler)sampler).handle());
            }
         }
      }

      // Bound past the list of uniforms, so whoever draws next in the usual way has to bind all of them.
      this.changed = -1L;
      this.send(corners, 1, firstCorner, 0);
   }

   /** Draws without color and depth, see MetalBoxPipeline. Whoever draws next sets its pipeline again. */
   void drawBoxes(MetalBoxPipeline boxes, GpuBuffer[] buffers, ByteBuffer pushed, int corners, int count) {
      Objc.quick(this.handle, SET_PIPELINE, boxes.handle());
      Objc.quick(this.handle, SET_DEPTH_STENCIL, boxes.depthStencil());
      Objc.quick(this.handle, SET_CULL, 0L);
      this.pipeline = null;
      this.depthStencil = boxes.depthStencil();
      this.cull = false;

      for (int i = 0; i < buffers.length; i++) {
         long buffer = ((MetalGpuBuffer)buffers[i]).handle();
         this.bindBuffer(VERTEX, i, buffer, 0L);
         this.bindBuffer(FRAGMENT, i, buffer, 0L);
      }

      long address = MemoryUtil.memAddress(pushed);
      Objc.quick(this.handle, SET_BYTES[VERTEX], address, pushed.remaining(), MetalShaders.PUSH_CONSTANTS);
      Objc.quick(this.handle, SET_BYTES[FRAGMENT], address, pushed.remaining(), MetalShaders.PUSH_CONSTANTS);
      Objc.quick(this.handle, DRAW, MetalConst.TRIANGLES, 0L, corners, count, 0L);
   }

   @Override
   public void setUniform(int index, @Nullable Object value) {
      this.uniforms[index] = value;
      this.changed |= 1L << index;
   }

   @Override
   public void pushConstants(ByteBuffer value) {
      int size = this.pipeline.constants();
      if (size > 0) {
         int length = (size + STRUCT - 1) / STRUCT * STRUCT;

         try (MemoryStack stack = MemoryStack.stackPush()) {
            long copy = stack.ncalloc(STRUCT, 1, length);
            MemoryUtil.memCopy(MemoryUtil.memAddress(value), copy, size);
            Objc.quick(this.handle, SET_BYTES[VERTEX], copy, length, MetalShaders.PUSH_CONSTANTS);
            Objc.quick(this.handle, SET_BYTES[FRAGMENT], copy, length, MetalShaders.PUSH_CONSTANTS);
         }
      }
   }

   @Override
   public void setViewport(int x, int y, int width, int height) {
      this.viewX = x;
      this.viewY = y;
      this.viewWidth = width;
      this.viewHeight = height;
      this.sendViewport();
   }

   void setDepthRange(float end) {
      this.depthEnd = end;
      this.sendViewport();
   }

   private void sendViewport() {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         long viewport = MemoryUtil.memAddress(stack.doubles(this.viewX, this.viewY, this.viewWidth, this.viewHeight, 0.0, this.depthEnd));
         Objc.quick(this.handle, SET_VIEWPORT, viewport);
      }
   }

   @Override
   public void enableScissor(int x, int y, int width, int height) {
      this.cutX = x;
      this.cutY = y;
      this.cutWidth = width;
      this.cutHeight = height;
      this.sendScissor();
   }

   @Override
   public void disableScissor() {
      RenderPass.RenderArea area = this.descriptor.renderArea();
      this.enableScissor(area.x(), area.y(), area.width(), area.height());
   }

   private void sendScissor() {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         Objc.quick(this.handle, SET_SCISSOR, MemoryUtil.memAddress(stack.longs(this.cutX, this.cutY, this.cutWidth, this.cutHeight)));
      }
   }

   @Override
   public void setVertexBuffer(int slot, @Nullable GpuBufferSlice vertexBuffer) {
      if (vertexBuffer != null) {
         this.vertexBuffers[slot] = vertexBuffer;
         this.bindVertexBuffer(slot);
      }
   }

   private void bindVertexBuffer(int slot) {
      GpuBufferSlice slice = this.vertexBuffers[slot];
      if (slice != null) {
         this.bindBuffer(VERTEX, MetalShaders.FIRST_VERTEX_BUFFER + slot, ((MetalGpuBuffer)slice.buffer()).handle(), slice.offset());
      }
   }

   private void bindBuffer(int stage, int slot, long buffer, long offset) {
      if (this.boundBuffers[stage][slot] != buffer) {
         this.boundBuffers[stage][slot] = buffer;
         this.boundOffsets[stage][slot] = offset;
         Objc.quick(this.handle, SET_BUFFER[stage], buffer, offset, slot);
      } else if (this.boundOffsets[stage][slot] != offset) {
         this.boundOffsets[stage][slot] = offset;
         Objc.quick(this.handle, SET_OFFSET[stage], offset, slot);
      }
   }

   private void bindTexture(int stage, int slot, long texture) {
      if (this.boundTextures[stage][slot] != texture) {
         this.boundTextures[stage][slot] = texture;
         Objc.quick(this.handle, SET_TEXTURE[stage], texture, slot);
      }
   }

   private void bindSampler(int stage, int slot, long sampler) {
      if (this.boundSamplers[stage][slot] != sampler) {
         this.boundSamplers[stage][slot] = sampler;
         Objc.quick(this.handle, SET_SAMPLER[stage], sampler, slot);
      }
   }

   private void bindUniforms() {
      if (this.changed == 0L) {
         return;
      }

      for (MetalShaders.Place place : this.pipeline.places()) {
         int binding = place.uniform().binding();
         if ((this.changed & 1L << binding) == 0L) {
            continue;
         }

         Object value = this.uniforms[binding];
         if (value == null) {
            throw new IllegalStateException("Missing uniform " + place.uniform().name() + " (should be " + place.uniform().type() + ")");
         }

         if (place.inVertex()) {
            this.bind(VERTEX, place, value);
         }

         if (place.inFragment()) {
            this.bind(FRAGMENT, place, value);
         }
      }

      this.changed = 0L;
   }

   private void bind(int stage, MetalShaders.Place place, Object value) {
      switch (place.uniform().type()) {
         case UNIFORM_BUFFER -> {
            GpuBufferSlice slice = (GpuBufferSlice)value;
            this.bindBuffer(stage, place.buffer(), ((MetalGpuBuffer)slice.buffer()).handle(), slice.offset());
         }
         case COMBINED_IMAGE_SAMPLER -> {
            TextureViewAndSampler pair = (TextureViewAndSampler)value;
            this.bindTexture(stage, place.texture(), ((MetalGpuTextureView)pair.view()).handle());
            this.bindSampler(stage, place.sampler(), ((MetalGpuSampler)pair.sampler()).handle());
         }
         case TEXEL_BUFFER -> {
            GpuBufferSlice slice = (GpuBufferSlice)value;
            long texels = ((MetalGpuBuffer)slice.buffer()).texels(slice.offset(), slice.length(), place.uniform().gpuFormat());
            this.bindTexture(stage, place.texture(), texels);
         }
         case INPUT_ATTACHMENT -> this.bindTexture(stage, place.texture(), ((MetalGpuTextureView)value).handle());
      }
   }

   @Override
   public void setIndexBuffer(GpuBuffer indexBuffer, IndexType indexType) {
      this.indexBuffer = (MetalGpuBuffer)indexBuffer;
      this.indexType = indexType;
   }

   private boolean isFan() {
      return this.pipeline.topology() == PrimitiveTopology.TRIANGLE_FAN;
   }

   private long metalIndexType() {
      return this.indexType == IndexType.SHORT ? MetalConst.INDEX_16 : MetalConst.INDEX_32;
   }

   private void sendIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
      if (indexCount <= 0 || instanceCount <= 0) {
         return;
      }

      if (this.isFan()) {
         this.sendFan(indexCount, instanceCount, firstIndex, vertexOffset, firstInstance, true);
         return;
      }

      Objc.quick(
         this.handle,
         DRAW_INDEXED,
         MetalConst.shape(this.pipeline.topology()),
         indexCount,
         this.metalIndexType(),
         this.indexBuffer.handle(),
         (long)firstIndex * this.indexType.bytes,
         instanceCount,
         vertexOffset,
         firstInstance
      );
   }

   private void send(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
      if (vertexCount <= 0 || instanceCount <= 0) {
         return;
      }

      if (this.isFan()) {
         this.sendFan(vertexCount, instanceCount, 0, firstVertex, firstInstance, false);
      } else {
         Objc.quick(this.handle, DRAW, MetalConst.shape(this.pipeline.topology()), firstVertex, vertexCount, instanceCount, firstInstance);
      }
   }

   /** A fan as triangles that all begin in its first corner. Indices are read from memory here, the game never lets the card write those of a fan. */
   private void sendFan(int corners, int instanceCount, int first, int vertexOffset, int firstInstance, boolean indexed) {
      int triangles = corners - 2;
      if (triangles <= 0) {
         return;
      }

      GpuBufferSlice.MappedView target = this.encoder
         .transientMemory()
         .allocateStaging((long)triangles * 3L * Integer.BYTES, Integer.BYTES, GpuBuffer.USAGE_INDEX);
      IntBuffer out = target.data().asIntBuffer();

      for (int i = 0; i < triangles; i++) {
         out.put(this.corner(first, indexed)).put(this.corner(first + i + 1, indexed)).put(this.corner(first + i + 2, indexed));
      }

      Objc.quick(
         this.handle,
         DRAW_INDEXED,
         MetalConst.TRIANGLES,
         triangles * 3L,
         MetalConst.INDEX_32,
         ((MetalGpuBuffer)target.slice().buffer()).handle(),
         target.slice().offset(),
         instanceCount,
         vertexOffset,
         firstInstance
      );
   }

   private int corner(int index, boolean indexed) {
      if (!indexed) {
         return index;
      }

      long address = this.indexBuffer.address() + (long)index * this.indexType.bytes;
      return this.indexType == IndexType.SHORT ? MemoryUtil.memGetShort(address) & 0xFFFF : MemoryUtil.memGetInt(address);
   }

   @Override
   public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
      this.bindUniforms();
      this.sendIndexed(indexCount, instanceCount, firstIndex, vertexOffset, firstInstance);
   }

   /** First index, number of indices and vertex offset of each draw, one after the other. */
   @Override
   public void multiDrawIndexed(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
      this.bindUniforms();
      int at = drawParameters.position();

      for (int i = 0; i < drawCount; i++, at += 3) {
         this.sendIndexed(drawParameters.get(at + 1), instanceCount, drawParameters.get(at), drawParameters.get(at + 2), firstInstance);
      }
   }

   @Override
   public void multiDrawIndexed(PointerBuffer firstIndexOffsets, IntBuffer indexCounts, IntBuffer vertexOffsets, int drawCount) {
      throw new UnsupportedOperationException("Metal does not support the multiDrawDirectSeparate device feature");
   }

   @Override
   public void drawIndexedIndirect(GpuBufferSlice commands, int drawCount) {
      this.bindUniforms();
      this.refuseFan();
      long buffer = ((MetalGpuBuffer)commands.buffer()).handle();
      long shape = MetalConst.shape(this.pipeline.topology());

      for (int i = 0; i < drawCount; i++) {
         long offset = commands.offset() + (long)i * VkDrawIndexedIndirectCommand.SIZEOF;
         Objc.quick(this.handle, DRAW_INDEXED_INDIRECT, shape, this.metalIndexType(), this.indexBuffer.handle(), 0L, buffer, offset);
      }
   }

   @Override
   public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
      this.bindUniforms();
      this.send(vertexCount, instanceCount, firstVertex, firstInstance);
   }

   /** First vertex and number of vertices of each draw, one after the other. */
   @Override
   public void multiDraw(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
      this.bindUniforms();
      int at = drawParameters.position();

      for (int i = 0; i < drawCount; i++, at += 2) {
         this.send(drawParameters.get(at + 1), instanceCount, drawParameters.get(at), firstInstance);
      }
   }

   @Override
   public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
      throw new UnsupportedOperationException("Metal does not support the multiDrawDirectSeparate device feature");
   }

   @Override
   public void drawIndirect(GpuBufferSlice commands, int drawCount) {
      this.bindUniforms();
      this.refuseFan();
      long buffer = ((MetalGpuBuffer)commands.buffer()).handle();
      long shape = MetalConst.shape(this.pipeline.topology());

      for (int i = 0; i < drawCount; i++) {
         Objc.quick(this.handle, DRAW_INDIRECT, shape, buffer, commands.offset() + (long)i * VkDrawIndirectCommand.SIZEOF);
      }
   }

   private void refuseFan() {
      if (this.isFan()) {
         throw new UnsupportedOperationException("Metal has no triangle fans, and nobody knows here how long an indirect one is");
      }
   }

   /** The time inside of a pass can't be had, see {@link MetalQueryPool}. It gets the time at which the pass ends. */
   @Override
   public void writeTimestamp(GpuQueryPool pool, int index) {
      this.timestamps.add(new Stamp(pool, index));
   }
}
