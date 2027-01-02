package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.StencilTest;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Two things Vulkan has a command for and Metal hasn't: clearing a part of a picture, and bringing a picture to the window upside down. */
final class MetalAreas {
   private static final long DESCRIPTOR = Objc.type("MTLRenderPipelineDescriptor");
   private static final long SET_VERTEX = Objc.selector("setVertexFunction:");
   private static final long SET_FRAGMENT = Objc.selector("setFragmentFunction:");
   private static final long COLORS = Objc.selector("colorAttachments");
   private static final long AT = Objc.selector("objectAtIndexedSubscript:");
   private static final long SET_PIXELS = Objc.selector("setPixelFormat:");
   private static final long SET_WRITES = Objc.selector("setWriteMask:");
   private static final long SET_PIPELINE = Objc.selector("setRenderPipelineState:");
   private static final long SET_DEPTH_STENCIL = Objc.selector("setDepthStencilState:");
   private static final long SET_REFERENCE = Objc.selector("setStencilReferenceValue:");
   private static final long SET_CULL = Objc.selector("setCullMode:");
   private static final long SET_VIEWPORT = Objc.selector("setViewport:");
   private static final long SET_VERTEX_BYTES = Objc.selector("setVertexBytes:length:atIndex:");
   private static final long SET_FRAGMENT_BYTES = Objc.selector("setFragmentBytes:length:atIndex:");
   private static final long SET_FRAGMENT_TEXTURE = Objc.selector("setFragmentTexture:atIndex:");
   private static final long DRAW = Objc.selector("drawPrimitives:vertexStart:vertexCount:instanceCount:baseInstance:");
   private static final int MOST_COLORS = 4;
   private static final int FLOATS = MOST_COLORS * 4 + 4;
   private static final long ALL_CHANNELS = 15L;
   private static final String SOURCE = """
      #include <metal_stdlib>
      using namespace metal;

      struct Values { float4 colors[4]; float4 depth; };
      struct Corner { float4 position [[position]]; };

      vertex Corner whole(uint id [[vertex_id]], constant Values& values [[buffer(0)]]) {
         float2 place = float2(float((id << 1) & 2), float(id & 2)) * 2.0 - 1.0;
         Corner corner;
         corner.position = float4(place, values.depth.x, 1.0);
         return corner;
      }

      struct Colors1 { float4 a [[color(0)]]; };
      struct Colors2 { float4 a [[color(0)]]; float4 b [[color(1)]]; };
      struct Colors3 { float4 a [[color(0)]]; float4 b [[color(1)]]; float4 c [[color(2)]]; };
      struct Colors4 { float4 a [[color(0)]]; float4 b [[color(1)]]; float4 c [[color(2)]]; float4 d [[color(3)]]; };

      fragment void clear0() {}
      fragment Colors1 clear1(constant Values& v [[buffer(0)]]) { return {v.colors[0]}; }
      fragment Colors2 clear2(constant Values& v [[buffer(0)]]) { return {v.colors[0], v.colors[1]}; }
      fragment Colors3 clear3(constant Values& v [[buffer(0)]]) { return {v.colors[0], v.colors[1], v.colors[2]}; }
      fragment Colors4 clear4(constant Values& v [[buffer(0)]]) { return {v.colors[0], v.colors[1], v.colors[2], v.colors[3]}; }

      fragment float4 show(Corner corner [[stage_in]], texture2d<float> picture [[texture(0)]], constant uint& height [[buffer(0)]]) {
         uint2 place = uint2(corner.position.xy);
         return float4(picture.read(uint2(place.x, height - 1 - place.y)).rgb, 1.0);
      }
      """;
   private final MetalDevice device;
   private final Map<Key, Long> pipelines = new HashMap<>();
   private long whole;

   private record Key(String fragment, List<Integer> pixels, int writes, @Nullable GpuFormat depth) {
   }

   MetalAreas(MetalDevice device) {
      this.device = device;
   }

   private long pipeline(Key key) {
      return this.pipelines.computeIfAbsent(key, this::build);
   }

   private long build(Key key) {
      if (this.whole == 0L) {
         this.whole = MetalRenderPipeline.function(this.device, "Uranium", SOURCE, "whole");
      }

      long fragment = MetalRenderPipeline.function(this.device, "Uranium", SOURCE, key.fragment);
      long pool = Objc.openPool();
      long descriptor = Objc.create(DESCRIPTOR);

      try {
         Objc.send(descriptor, SET_VERTEX, this.whole);
         Objc.send(descriptor, SET_FRAGMENT, fragment);

         for (int i = 0; i < key.pixels.size(); i++) {
            if (key.pixels.get(i) != 0) {
               long attachment = Objc.send(Objc.send(descriptor, COLORS), AT, i);
               Objc.send(attachment, SET_PIXELS, key.pixels.get(i));
               Objc.send(attachment, SET_WRITES, (key.writes & 1 << i) != 0 ? ALL_CHANNELS : 0L);
            }
         }

         if (key.depth != null) {
            MetalRenderPipeline.describeDepth(descriptor, key.depth);
         }

         return MetalRenderPipeline.create(this.device, descriptor, "Uranium " + key.fragment);
      } finally {
         Objc.release(fragment);
         Objc.release(descriptor);
         Objc.closePool(pool);
      }
   }

   /** Clears what lies inside of the scissor. Afterwards the encoder has another pipeline, viewport and buffer 0. */
   void clear(
      long encoder,
      RenderPassDescriptor.@Nullable Attachment[] colors,
      IntPredicate isCleared,
      RenderPassDescriptor.@Nullable Attachment depth,
      boolean clearDepth
   ) {
      if (colors.length > MOST_COLORS) {
         throw new IllegalArgumentException("Can't clear " + colors.length + " colors at once");
      }

      List<Integer> pixels = new ArrayList<>();
      int writes = 0;

      try (MemoryStack stack = MemoryStack.stackPush()) {
         FloatBuffer values = stack.callocFloat(FLOATS);

         for (int i = 0; i < colors.length; i++) {
            pixels.add(colors[i] == null ? 0 : MetalConst.pixels(colors[i].textureView().texture().getFormat()));
            if (colors[i] != null && isCleared.test(i)) {
               Vector4fc color = colors[i].clearValue().color();
               values.put(i * 4, color.x()).put(i * 4 + 1, color.y()).put(i * 4 + 2, color.z()).put(i * 4 + 3, color.w());
               writes |= 1 << i;
            }
         }

         GpuFormat format = depth == null ? null : depth.textureView().texture().getFormat();
         DepthStencilState state = null;
         if (clearDepth) {
            values.put(MOST_COLORS * 4, depth.clearValue().depth());
            StencilTest.PerFace face = new StencilTest.PerFace(
               StencilTest.Op.REPLACE, StencilTest.Op.REPLACE, StencilTest.Op.REPLACE, CompareOp.ALWAYS_PASS, (byte)-1, (byte)-1, (byte)0
            );
            StencilTest stencil = format.hasStencilAspect() ? new StencilTest(face, face) : null;
            state = new DepthStencilState(CompareOp.ALWAYS_PASS, format.hasDepthAspect(), 0.0F, 0.0F, stencil);
            Objc.quick(encoder, SET_REFERENCE, depth.clearValue().stencil() & 0xFF);
         }

         Objc.quick(encoder, SET_PIPELINE, this.pipeline(new Key("clear" + colors.length, pixels, writes, format)));
         Objc.quick(encoder, SET_DEPTH_STENCIL, this.device.depthStencil(state));
         long address = MemoryUtil.memAddress(values);
         Objc.quick(encoder, SET_VERTEX_BYTES, address, (long)FLOATS * Float.BYTES, 0L);
         Objc.quick(encoder, SET_FRAGMENT_BYTES, address, (long)FLOATS * Float.BYTES, 0L);
         Objc.quick(encoder, DRAW, MetalConst.TRIANGLES, 0L, 3L, 1L, 0L);
         Objc.quick(encoder, SET_REFERENCE, 0L);
      }
   }

   /** The game's pictures begin at the bottom, a window begins at the top. */
   void show(long encoder, long picture, int width, int height) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         FloatBuffer values = stack.callocFloat(FLOATS);
         Objc.quick(encoder, SET_PIPELINE, this.pipeline(new Key("show", List.of(MetalConst.BGRA8), 1, null)));
         Objc.quick(encoder, SET_CULL, 0L);
         Objc.quick(encoder, SET_VIEWPORT, MemoryUtil.memAddress(stack.doubles(0.0, 0.0, width, height, 0.0, 1.0)));
         Objc.quick(encoder, SET_VERTEX_BYTES, MemoryUtil.memAddress(values), (long)FLOATS * Float.BYTES, 0L);
         Objc.quick(encoder, SET_FRAGMENT_BYTES, MemoryUtil.memAddress(stack.ints(height)), Integer.BYTES, 0L);
         Objc.quick(encoder, SET_FRAGMENT_TEXTURE, picture, 0L);
         Objc.quick(encoder, DRAW, MetalConst.TRIANGLES, 0L, 3L, 1L, 0L);
      }
   }

   void close() {
      this.pipelines.values().forEach(Objc::release);
      this.pipelines.clear();
      if (this.whole != 0L) {
         Objc.release(this.whole);
         this.whole = 0L;
      }
   }
}
