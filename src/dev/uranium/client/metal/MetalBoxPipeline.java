package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.List;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding2;

/** What dev.uranium.client.vulkan.BoxPipeline is on Vulkan: boxes that change no pixel and only note in the buffers 0, 1 and 2 that one of theirs was in front. */
public final class MetalBoxPipeline implements AutoCloseable {
   private static final long DESCRIPTOR = Objc.type("MTLRenderPipelineDescriptor");
   private static final long SET_VERTEX = Objc.selector("setVertexFunction:");
   private static final long SET_FRAGMENT = Objc.selector("setFragmentFunction:");
   private static final long COLORS = Objc.selector("colorAttachments");
   private static final long AT = Objc.selector("objectAtIndexedSubscript:");
   private static final long SET_PIXELS = Objc.selector("setPixelFormat:");
   private static final long SET_WRITES = Objc.selector("setWriteMask:");
   private static final int BUFFERS = 3;
   private static final int CORNERS = 18;
   private static final int VERTEX = 0;
   private static final int FRAGMENT = 4;
   private final MetalDevice device;
   private final long handle;
   private final long depthStencil;

   public MetalBoxPipeline(RenderPassLayout.Subpass subpass, String vertex, String fragment) {
      this.device = MetalAccess.device();
      this.depthStencil = this.device.depthStencil(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false));
      long vertexFunction = this.function("uranium_boxes.vert", vertex, Shaderc.shaderc_vertex_shader, VERTEX);
      long fragmentFunction = this.function("uranium_boxes.frag", fragment, Shaderc.shaderc_fragment_shader, FRAGMENT);
      long pool = Objc.openPool();
      long descriptor = Objc.create(DESCRIPTOR);

      try {
         Objc.send(descriptor, SET_VERTEX, vertexFunction);
         Objc.send(descriptor, SET_FRAGMENT, fragmentFunction);
         List<GpuFormat> formats = subpass.renderPassLayout().attachmentFormats();

         for (int i = 0; i < subpass.colorAttachments().size(); i++) {
            int attachment = subpass.colorAttachments().getByte(i);
            if (attachment >= 0) {
               long color = Objc.send(Objc.send(descriptor, COLORS), AT, i);
               Objc.send(color, SET_PIXELS, MetalConst.pixels(formats.get(attachment)));
               Objc.send(color, SET_WRITES, 0L);
            }
         }

         MetalRenderPipeline.describeDepth(descriptor, formats.get(subpass.depthStencilAttachment()));
         this.handle = MetalRenderPipeline.create(this.device, descriptor, "Uranium boxes");
      } finally {
         Objc.release(vertexFunction);
         Objc.release(fragmentFunction);
         Objc.release(descriptor);
         Objc.closePool(pool);
      }
   }

   private long function(String name, String glsl, int kind, int model) {
      return MetalShaders.withSpirv(name, glsl, kind, words -> this.translate(name, words, model));
   }

   private long translate(String name, IntBuffer words, int model) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer out = stack.callocPointer(1);
         MetalShaders.check(0L, Spvc.spvc_context_create(out), name);
         long context = out.get(0);

         try {
            long compiler = MetalShaders.compiler(context, words, out, name);
            long options = MetalShaders.options(context, compiler, out, name);
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, model == VERTEX);
            MetalShaders.check(context, Spvc.spvc_compiler_install_compiler_options(compiler, options), name);

            for (int i = 0; i < BUFFERS; i++) {
               SpvcMslResourceBinding2 binding = SpvcMslResourceBinding2.calloc(stack);
               Spvc.spvc_msl_resource_binding_init_2(binding);
               binding.stage(model).desc_set(0).binding(i).count(1).msl_buffer(i);
               MetalShaders.check(context, Spvc.spvc_compiler_msl_add_resource_binding_2(compiler, binding), name);
            }

            MetalShaders.pushConstantsAt(context, compiler, model, MetalShaders.PUSH_CONSTANTS, stack, name);
            MetalShaders.check(context, Spvc.spvc_compiler_compile(compiler, out), name);
            return MetalRenderPipeline.function(this.device, name, out.getStringUTF8(0), Spvc.spvc_compiler_get_cleansed_entry_point_name(compiler, "main", model));
         } finally {
            Spvc.spvc_context_destroy(context);
         }
      }
   }

   long handle() {
      return this.handle;
   }

   long depthStencil() {
      return this.depthStencil;
   }

   /** One draw for all boxes: six corners for each of the three sides that look towards the eye. */
   public void draw(RenderPass pass, ByteBuffer pushed, int boxes, GpuBuffer... buffers) {
      ((MetalRenderPass)((FrontendRenderPass)pass).backend).drawBoxes(this, buffers, pushed, CORNERS, boxes);
   }

   @Override
   public void close() {
      this.device.encoder().releaseLater(this.handle);
   }
}
