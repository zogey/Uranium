package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import dev.uranium.Uranium;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

final class MetalRenderPipeline implements BackendRenderPipeline {
   private static final long OPTIONS = Objc.type("MTLCompileOptions");
   private static final long DESCRIPTOR = Objc.type("MTLRenderPipelineDescriptor");
   private static final long VERTEX_DESCRIPTOR = Objc.type("MTLVertexDescriptor");
   private static final long SET_LANGUAGE = Objc.selector("setLanguageVersion:");
   private static final long SET_INVARIANT = Objc.selector("setPreserveInvariance:");
   private static final long SET_FAST_MATH = Objc.selector("setFastMathEnabled:");
   private static final long NEW_LIBRARY = Objc.selector("newLibraryWithSource:options:error:");
   private static final long NEW_FUNCTION = Objc.selector("newFunctionWithName:");
   private static final long NEW_PIPELINE = Objc.selector("newRenderPipelineStateWithDescriptor:error:");
   private static final long SET_VERTEX = Objc.selector("setVertexFunction:");
   private static final long SET_FRAGMENT = Objc.selector("setFragmentFunction:");
   private static final long SET_VERTEX_DESCRIPTOR = Objc.selector("setVertexDescriptor:");
   private static final long COLORS = Objc.selector("colorAttachments");
   private static final long ATTRIBUTES = Objc.selector("attributes");
   private static final long LAYOUTS = Objc.selector("layouts");
   private static final long AT = Objc.selector("objectAtIndexedSubscript:");
   private static final long SET_PIXELS = Objc.selector("setPixelFormat:");
   private static final long SET_DEPTH_PIXELS = Objc.selector("setDepthAttachmentPixelFormat:");
   private static final long SET_STENCIL_PIXELS = Objc.selector("setStencilAttachmentPixelFormat:");
   private static final long SET_WRITES = Objc.selector("setWriteMask:");
   private static final long SET_BLENDING = Objc.selector("setBlendingEnabled:");
   private static final long SET_COLOR_OP = Objc.selector("setRgbBlendOperation:");
   private static final long SET_ALPHA_OP = Objc.selector("setAlphaBlendOperation:");
   private static final long SET_COLOR_FROM = Objc.selector("setSourceRGBBlendFactor:");
   private static final long SET_ALPHA_FROM = Objc.selector("setSourceAlphaBlendFactor:");
   private static final long SET_COLOR_TO = Objc.selector("setDestinationRGBBlendFactor:");
   private static final long SET_ALPHA_TO = Objc.selector("setDestinationAlphaBlendFactor:");
   private static final long SET_FORMAT = Objc.selector("setFormat:");
   private static final long SET_OFFSET = Objc.selector("setOffset:");
   private static final long SET_BUFFER = Objc.selector("setBufferIndex:");
   private static final long SET_STRIDE = Objc.selector("setStride:");
   private static final long SET_STEP = Objc.selector("setStepFunction:");
   private static final long SET_RATE = Objc.selector("setStepRate:");
   private static final int UNUSED = -1;
   private static final int BINDINGS = 64;
   private final MetalDevice device;
   private final long handle;
   private final long depthStencil;
   private final MetalShaders.Place[] places;
   private final int bindings;
   private final int constants;
   private final boolean cull;
   private final boolean wireframe;
   private final float depthBias;
   private final float depthSlope;
   private final int frontReference;
   private final int backReference;
   private final PrimitiveTopology topology;
   private boolean closed;

   private MetalRenderPipeline(
      MetalDevice device, long handle, long depthStencil, MetalShaders.Place[] places, CompiledRenderPipeline.CreateInfo info
   ) {
      this.device = device;
      this.handle = handle;
      this.depthStencil = depthStencil;
      this.places = places;
      this.constants = info.pushConstantsSize();
      this.cull = info.cull();
      this.wireframe = info.polygonMode() == PolygonMode.WIREFRAME;
      this.topology = info.primitiveTopology();
      DepthStencilState state = info.depthStencilState();
      this.depthBias = state == null ? 0.0F : state.depthBiasConstant();
      this.depthSlope = state == null ? 0.0F : state.depthBiasScaleFactor();
      this.frontReference = state == null || state.stencilTest() == null ? 0 : state.stencilTest().front().reference() & 0xFF;
      this.backReference = state == null || state.stencilTest() == null ? 0 : state.stencilTest().back().reference() & 0xFF;
      int most = -1;

      for (MetalShaders.Place place : places) {
         most = Math.max(most, place.uniform().binding());
      }

      if (most >= BINDINGS) {
         throw new IllegalArgumentException(info.name() + " has a uniform at " + most);
      }

      this.bindings = most + 1;
   }

   /** Translated at once, because the game frees its shaders right after this. Metal compiles on another thread until somebody needs the result. */
   static BackendRenderPipeline.Pending compile(MetalDevice device, CompiledRenderPipeline.CreateInfo info) {
      MetalShaders.Place[] places = MetalShaders.places(info.name(), info.uniforms());
      List<MetalShaders.Source> sources = new ArrayList<>();
      boolean points = info.primitiveTopology() == PrimitiveTopology.POINTS;

      try {
         for (SpvModule module : info.shaders()) {
            sources.add(MetalShaders.translate(module, places, points, info.subpass().depthStencilAttachment() != UNUSED));
         }
      } catch (IllegalArgumentException e) {
         Uranium.LOGGER.error("Can't use {} with Metal", info.name(), e);
         return BackendRenderPipeline.Pending.NULL;
      }

      CompletableFuture<@Nullable MetalRenderPipeline> result = CompletableFuture.supplyAsync(() -> {
         try {
            return build(device, info, places, sources);
         } catch (RuntimeException e) {
            Uranium.LOGGER.error("Can't use {} with Metal", info.name(), e);
            return null;
         }
      }, Util.backgroundExecutor());
      return result::join;
   }

   /** A function in Metal's language. The caller releases it. */
   static long function(MetalDevice device, String name, String text, String entryPoint) {
      return function(device, name, text, entryPoint, true);
   }

   /** @param loose whether Metal may calculate as if all numbers were exact, as MoltenVK lets it for what is drawn */
   static long function(MetalDevice device, String name, String text, String entryPoint, boolean loose) {
      long pool = Objc.openPool();
      long options = Objc.create(OPTIONS);

      try (MemoryStack stack = MemoryStack.stackPush()) {
         long error = stack.ncalloc(8, 1, 8);
         Objc.send(options, SET_LANGUAGE, MetalShaders.LANGUAGE_FOR_COMPILER);
         Objc.send(options, SET_INVARIANT, 1L);
         Objc.send(options, SET_FAST_MATH, loose ? 1L : 0L);
         long library = Objc.send(device.handle(), NEW_LIBRARY, Objc.string(text), options, error);
         if (library == 0L) {
            throw new IllegalArgumentException(name + ": " + Objc.describe(MemoryUtil.memGetLong(error)));
         }

         long function = Objc.send(library, NEW_FUNCTION, Objc.string(entryPoint));
         Objc.release(library);
         if (function == 0L) {
            throw new IllegalArgumentException(name + " has no " + entryPoint);
         }

         return function;
      } finally {
         Objc.release(options);
         Objc.closePool(pool);
      }
   }

   private static MetalRenderPipeline build(
      MetalDevice device, CompiledRenderPipeline.CreateInfo info, MetalShaders.Place[] places, List<MetalShaders.Source> sources
   ) {
      long pool = Objc.openPool();
      long descriptor = Objc.create(DESCRIPTOR);
      long vertices = Objc.create(VERTEX_DESCRIPTOR);

      try {
         for (MetalShaders.Source source : sources) {
            long function = function(device, info.name() + " (" + source.stage().getName() + ")", source.text(), source.entryPoint());
            Objc.send(descriptor, source.stage() == ShaderType.VERTEX ? SET_VERTEX : SET_FRAGMENT, function);
            Objc.release(function);
         }

         describeVertices(vertices, info);
         Objc.send(descriptor, SET_VERTEX_DESCRIPTOR, vertices);
         RenderPassLayout.Subpass subpass = info.subpass();
         List<GpuFormat> formats = subpass.renderPassLayout().attachmentFormats();

         for (int i = 0; i < subpass.colorAttachments().size(); i++) {
            int attachment = subpass.colorAttachments().getByte(i);
            if (attachment != UNUSED) {
               ColorTargetState state = i < info.colorTargetStates().size() ? info.colorTargetStates().get(i) : null;
               describeColor(Objc.send(Objc.send(descriptor, COLORS), AT, i), formats.get(attachment), state);
            }
         }

         boolean depth = subpass.depthStencilAttachment() != UNUSED;
         if (depth) {
            describeDepth(descriptor, formats.get(subpass.depthStencilAttachment()));
         }

         if (device.isDebuggingEnabled()) {
            Objc.label(descriptor, info.name());
         }

         // Without a depth buffer there is nothing to test against, Metal wants to be told so.
         return new MetalRenderPipeline(
            device, create(device, descriptor, info.name()), device.depthStencil(depth ? info.depthStencilState() : null), places, info
         );
      } finally {
         Objc.release(vertices);
         Objc.release(descriptor);
         Objc.closePool(pool);
      }
   }

   static void describeDepth(long descriptor, GpuFormat format) {
      int pixels = MetalConst.pixels(format);
      if (format.hasDepthAspect()) {
         Objc.send(descriptor, SET_DEPTH_PIXELS, pixels);
      }

      if (format.hasStencilAspect()) {
         Objc.send(descriptor, SET_STENCIL_PIXELS, pixels);
      }
   }

   static long create(MetalDevice device, long descriptor, String name) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         long error = stack.ncalloc(8, 1, 8);
         long result = Objc.send(device.handle(), NEW_PIPELINE, descriptor, error);
         if (result == 0L) {
            throw new IllegalArgumentException(name + ": " + Objc.describe(MemoryUtil.memGetLong(error)));
         }

         return result;
      }
   }

   private static void describeVertices(long vertices, CompiledRenderPipeline.CreateInfo info) {
      for (CompiledRenderPipeline.CreateInfo.AttribBinding binding : info.attribBindings()) {
         long attribute = Objc.send(Objc.send(vertices, ATTRIBUTES), AT, binding.location());
         Objc.send(attribute, SET_FORMAT, MetalConst.vertex(binding.format()));
         Objc.send(attribute, SET_OFFSET, binding.offset());
         Objc.send(attribute, SET_BUFFER, MetalShaders.FIRST_VERTEX_BUFFER + binding.bufferSlot());
      }

      for (CompiledRenderPipeline.CreateInfo.VertexBuffer buffer : info.vertexBuffers()) {
         long layout = Objc.send(Objc.send(vertices, LAYOUTS), AT, MetalShaders.FIRST_VERTEX_BUFFER + buffer.bufferSlot());
         Objc.send(layout, SET_STRIDE, buffer.stride());
         Objc.send(layout, SET_STEP, buffer.stepRate() > 0 ? 2L : 1L);
         Objc.send(layout, SET_RATE, Math.max(1, buffer.stepRate()));
      }
   }

   private static void describeColor(long attachment, GpuFormat format, @Nullable ColorTargetState state) {
      Objc.send(attachment, SET_PIXELS, MetalConst.pixels(format));
      Objc.send(attachment, SET_WRITES, state == null ? 0L : MetalConst.writes(state));
      if (state != null && state.blendFunction().isPresent()) {
         BlendFunction blend = state.blendFunction().get();
         Objc.send(attachment, SET_BLENDING, 1L);
         Objc.send(attachment, SET_COLOR_OP, MetalConst.blend(blend.color().op()));
         Objc.send(attachment, SET_ALPHA_OP, MetalConst.blend(blend.alpha().op()));
         Objc.send(attachment, SET_COLOR_FROM, MetalConst.blend(blend.color().sourceFactor()));
         Objc.send(attachment, SET_ALPHA_FROM, MetalConst.blend(blend.alpha().sourceFactor()));
         Objc.send(attachment, SET_COLOR_TO, MetalConst.blend(blend.color().destFactor()));
         Objc.send(attachment, SET_ALPHA_TO, MetalConst.blend(blend.alpha().destFactor()));
      }
   }

   long handle() {
      return this.handle;
   }

   long depthStencil() {
      return this.depthStencil;
   }

   MetalShaders.Place[] places() {
      return this.places;
   }

   /** One more than the highest number a uniform has. */
   int bindings() {
      return this.bindings;
   }

   int constants() {
      return this.constants;
   }

   boolean cull() {
      return this.cull;
   }

   boolean wireframe() {
      return this.wireframe;
   }

   float depthBias() {
      return this.depthBias;
   }

   float depthSlope() {
      return this.depthSlope;
   }

   int frontReference() {
      return this.frontReference;
   }

   int backReference() {
      return this.backReference;
   }

   PrimitiveTopology topology() {
      return this.topology;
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
