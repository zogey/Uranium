package dev.uranium.client.metal;

import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding2;

/** A program for the card, written in GLSL like those for Vulkan. What has a binding there has the same number here. */
public final class MetalComputePipeline {
   /** Bindings go up to here, one number further are the push constants. */
   static final int MOST_BINDINGS = 30;
   static final int PUSH_CONSTANTS = 30;
   private static final int MOST_SAMPLERS = 16;
   private static final int COMPUTE = 5;
   private static final int LOCAL_SIZE = 17;
   private static final long NEW_PIPELINE = Objc.selector("newComputePipelineStateWithFunction:error:");
   /** Compiling takes long, and the same few are needed again for every level. */
   private static final Map<String, MetalComputePipeline> COMPILED = new HashMap<>();
   private final long handle;
   private final int[] size;

   private MetalComputePipeline(long handle, int[] size) {
      this.handle = handle;
      this.size = size;
   }

   public static synchronized MetalComputePipeline of(String name, String glsl) {
      MetalDevice device = MetalAccess.device();
      if (device == null) {
         throw new IllegalStateException("The game doesn't run on Metal");
      }

      return COMPILED.computeIfAbsent(name + '\n' + glsl, key -> compile(device, name, glsl));
   }

   static synchronized void forgetAll() {
      COMPILED.values().forEach(pipeline -> Objc.release(pipeline.handle));
      COMPILED.clear();
   }

   long handle() {
      return this.handle;
   }

   /** How many lanes a group has to each side. */
   int[] size() {
      return this.size;
   }

   private static MetalComputePipeline compile(MetalDevice device, String name, String glsl) {
      return MetalShaders.withSpirv(name, glsl, Shaderc.shaderc_compute_shader, words -> translate(device, name, words));
   }

   private static MetalComputePipeline translate(MetalDevice device, String name, IntBuffer words) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer out = stack.callocPointer(1);
         MetalShaders.check(0L, Spvc.spvc_context_create(out), name);
         long context = out.get(0);

         try {
            long compiler = MetalShaders.compiler(context, words, out, name);
            long options = MetalShaders.options(context, compiler, out, name);
            MetalShaders.check(context, Spvc.spvc_compiler_install_compiler_options(compiler, options), name);

            for (int i = 0; i < MOST_BINDINGS; i++) {
               SpvcMslResourceBinding2 binding = SpvcMslResourceBinding2.calloc(stack);
               Spvc.spvc_msl_resource_binding_init_2(binding);
               binding.stage(COMPUTE).desc_set(0).binding(i).count(1).msl_buffer(i).msl_texture(i).msl_sampler(i % MOST_SAMPLERS);
               MetalShaders.check(context, Spvc.spvc_compiler_msl_add_resource_binding_2(compiler, binding), name);
            }

            MetalShaders.pushConstantsAt(context, compiler, COMPUTE, PUSH_CONSTANTS, stack, name);
            MetalShaders.check(context, Spvc.spvc_compiler_compile(compiler, out), name);
            String text = out.getStringUTF8(0);
            int[] size = new int[3];

            for (int i = 0; i < size.length; i++) {
               size[i] = Math.max(1, Spvc.spvc_compiler_get_execution_mode_argument_by_index(compiler, LOCAL_SIZE, i));
            }

            // Numbers that travel as floats have to arrive bit by bit, and a test against the depth has to round like the corners it stands for.
            long function = MetalRenderPipeline.function(device, name, text, Spvc.spvc_compiler_get_cleansed_entry_point_name(compiler, "main", COMPUTE), false);

            try {
               long error = stack.ncalloc(8, 1, 8);
               long handle = Objc.send(device.handle(), NEW_PIPELINE, function, error);
               if (handle == 0L) {
                  throw new IllegalStateException(name + ": " + Objc.describe(MemoryUtil.memGetLong(error)));
               }

               return new MetalComputePipeline(handle, size);
            } finally {
               Objc.release(function);
            }
         } finally {
            Spvc.spvc_context_destroy(context);
         }
      }
   }
}
