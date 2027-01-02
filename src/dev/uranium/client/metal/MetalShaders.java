package dev.uranium.client.metal;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import java.nio.IntBuffer;
import java.util.List;
import java.util.function.Function;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding2;

/**
 * Turns the SPIR-V the game hands to every renderer into Metal's language, with the SPIRV-Cross that comes with the game. So the shaders of the game, of
 * resource packs and our own need no second version.
 */
final class MetalShaders {
   /** Metal 2.4, which macOS 12 and everything after it understands. */
   private static final int LANGUAGE = 20400;
   static final long LANGUAGE_FOR_COMPILER = (2L << 16) + 4L;
   /** Buffers of a stage: first the game's uniforms, then the push constants, then the vertices. There are 31. */
   static final int PUSH_CONSTANTS = 22;
   static final int FIRST_VERTEX_BUFFER = 23;
   private static final int MOST_TEXTURES = 31;
   private static final int MOST_SAMPLERS = 16;
   private static final int VERTEX = 0;
   private static final int FRAGMENT = 4;

   private MetalShaders() {
   }

   /** Where a uniform of the game lies in Metal. -1 for what it doesn't need. */
   record Place(CompiledRenderPipeline.CreateInfo.Uniform uniform, int buffer, int texture, int sampler, boolean inVertex, boolean inFragment) {
      private Place seenBy(ShaderType stage) {
         return new Place(
            this.uniform, this.buffer, this.texture, this.sampler, this.inVertex || stage == ShaderType.VERTEX, this.inFragment || stage == ShaderType.FRAGMENT
         );
      }
   }

   record Source(ShaderType stage, String text, String entryPoint) {
   }

   static Place[] places(String pipeline, List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms) {
      Place[] result = new Place[uniforms.size()];
      int buffers = 0;
      int textures = 0;
      int samplers = 0;

      for (int i = 0; i < result.length; i++) {
         CompiledRenderPipeline.CreateInfo.Uniform uniform = uniforms.get(i);
         boolean buffer = uniform.type() == UniformType.UNIFORM_BUFFER;
         boolean sampler = uniform.type() == UniformType.COMBINED_IMAGE_SAMPLER;
         result[i] = new Place(uniform, buffer ? buffers++ : -1, buffer ? -1 : textures++, sampler ? samplers++ : -1, false, false);
      }

      if (buffers > PUSH_CONSTANTS || textures > MOST_TEXTURES || samplers > MOST_SAMPLERS) {
         throw new IllegalArgumentException(
            pipeline + " needs more than Metal has: " + buffers + " buffers, " + textures + " textures, " + samplers + " samplers"
         );
      }

      return result;
   }

   /** Also writes into places which stage sees what. */
   static Source translate(SpvModule module, Place[] places, boolean points, boolean depth) {
      int model = module.type() == ShaderType.VERTEX ? VERTEX : FRAGMENT;

      try (MemoryStack stack = MemoryStack.stackPush()) {
         PointerBuffer out = stack.callocPointer(1);
         check(0L, Spvc.spvc_context_create(out), module.name());
         long context = out.get(0);

         try {
            String name = module.name();
            long compiler = compiler(context, module.spv().asIntBuffer(), out, name);
            long options = options(context, compiler, out, name);
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_POINT_SIZE_BUILTIN, points);
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_FRAG_DEPTH_BUILTIN, depth);
            // In Vulkan y points down and in Metal up. Turned here, every picture lies in memory as it does on Vulkan.
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, model == VERTEX);
            check(context, Spvc.spvc_compiler_install_compiler_options(compiler, options), name);

            for (Place place : places) {
               SpvcMslResourceBinding2 binding = SpvcMslResourceBinding2.calloc(stack);
               Spvc.spvc_msl_resource_binding_init_2(binding);
               binding.stage(model).desc_set(0).binding(place.uniform.binding()).count(1);
               binding.msl_buffer(Math.max(0, place.buffer)).msl_texture(Math.max(0, place.texture)).msl_sampler(Math.max(0, place.sampler));
               check(context, Spvc.spvc_compiler_msl_add_resource_binding_2(compiler, binding), name);
            }

            pushConstantsAt(context, compiler, model, PUSH_CONSTANTS, stack, name);
            check(context, Spvc.spvc_compiler_compile(compiler, out), name);
            String text = out.getStringUTF8(0);

            for (int i = 0; i < places.length; i++) {
               if (Spvc.spvc_compiler_msl_is_resource_used(compiler, model, 0, places[i].uniform.binding())) {
                  places[i] = places[i].seenBy(module.type());
               }
            }

            return new Source(module.type(), text, Spvc.spvc_compiler_get_cleansed_entry_point_name(compiler, module.entryPoint(), model));
         } finally {
            Spvc.spvc_context_destroy(context);
         }
      }
   }

   /** For our own shaders, those of the game come finished. */
   static <T> T withSpirv(String name, String glsl, int kind, Function<IntBuffer, T> use) {
      long compiler = Shaderc.shaderc_compiler_initialize();
      long options = Shaderc.shaderc_compile_options_initialize();
      long compiled = 0L;

      try {
         Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
         Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
         compiled = Shaderc.shaderc_compile_into_spv(compiler, glsl, kind, name, "main", options);
         if (Shaderc.shaderc_result_get_compilation_status(compiled) != Shaderc.shaderc_compilation_status_success) {
            throw new IllegalStateException(name + " failed to compile:\n" + Shaderc.shaderc_result_get_error_message(compiled));
         }

         return use.apply(Shaderc.shaderc_result_get_bytes(compiled).asIntBuffer());
      } finally {
         if (compiled != 0L) {
            Shaderc.shaderc_result_release(compiled);
         }

         Shaderc.shaderc_compile_options_release(options);
         Shaderc.shaderc_compiler_release(compiler);
      }
   }

   static long compiler(long context, IntBuffer words, PointerBuffer out, String name) {
      check(context, Spvc.spvc_context_parse_spirv(context, words, words.remaining(), out), name);
      check(context, Spvc.spvc_context_create_compiler(context, Spvc.SPVC_BACKEND_MSL, out.get(0), Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, out), name);
      return out.get(0);
   }

   /** What every shader wants. They still have to be installed. */
   static long options(long context, long compiler, PointerBuffer out, String name) {
      check(context, Spvc.spvc_compiler_create_compiler_options(compiler, out), name);
      long options = out.get(0);
      Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, LANGUAGE);
      Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM, Spvc.SPVC_MSL_PLATFORM_MACOS);
      Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_TEXTURE_BUFFER_NATIVE, true);
      return options;
   }

   static void pushConstantsAt(long context, long compiler, int model, int slot, MemoryStack stack, String name) {
      SpvcMslResourceBinding2 constants = SpvcMslResourceBinding2.calloc(stack);
      Spvc.spvc_msl_resource_binding_init_2(constants);
      constants.stage(model).desc_set(Spvc.SPVC_MSL_PUSH_CONSTANT_DESC_SET).binding(Spvc.SPVC_MSL_PUSH_CONSTANT_BINDING).count(1).msl_buffer(slot);
      check(context, Spvc.spvc_compiler_msl_add_resource_binding_2(compiler, constants), name);
   }

   static void check(long context, int result, String name) {
      if (result != Spvc.SPVC_SUCCESS) {
         String reason = context == 0L ? null : Spvc.spvc_context_get_last_error_string(context);
         throw new IllegalArgumentException("Can't turn " + name + " into Metal's language: " + reason);
      }
   }
}
