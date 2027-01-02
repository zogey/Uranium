package dev.uranium.client.sky;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import dev.uranium.client.metal.MetalAccess;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkViewport;

/**
 * The game paints the whole sky first and most of it disappears behind the ground. Here it comes after the ground and only where nothing was drawn.
 * The depth is 0 where nothing is. While the sky is drawn, the range of the viewport puts all of it at exactly 0, so the depth test finds these places
 * and no shader has to change.
 */
public final class SkyBehindLand {
   private static final DepthStencilState WHERE_NOTHING_IS = new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false);
   private static final Map<RenderPipeline, RenderPipeline> TESTED = new IdentityHashMap<>();
   private static @Nullable RenderPass pass;
   private static @Nullable Runnable sky;
   /** Only Turns sets it, between two frames. */
   private static boolean resting;

   private SkyBehindLand() {
   }

   public static void use(boolean on) {
      resting = !on;
   }

   /** With the depth test. Where the sky still comes first the depth is 0 everywhere, and where a pass has no depth there is no test. */
   public static synchronized RenderPipeline tested(RenderPipeline original) {
      return TESTED.computeIfAbsent(original, SkyBehindLand::copy);
   }

   private static RenderPipeline copy(RenderPipeline original) {
      if (original.getDepthStencilState() != null) {
         return original;
      }

      return new RenderPipeline(
         original.getLocation(),
         original.getShaders(),
         original.getShaderDefines(),
         original.getBindGroupLayouts(),
         original.getColorTargetStates().toArray(ColorTargetState[]::new),
         WHERE_NOTHING_IS,
         original.getPolygonMode(),
         original.isCull(),
         original.getVertexFormatBindings().toArray(VertexFormat[]::new),
         original.getPrimitiveTopology(),
         original.pushConstantSize()
      ) {};
   }

   /** Not with improved fog, the ground needs the finished sky then. With distant land
    * the sky comes behind that too, but before its clear water. */
   public static boolean postpone(RenderPass into, Runnable draw) {
      pass = null;
      sky = null;
      if (resting || into.layout() != RenderPassLayouts.COLOR_DEPTH || vulkan(into) == null && !MetalAccess.isOn()) {
         return false;
      }

      pass = into;
      sky = draw;
      return true;
   }

   public static void drawNow(RenderPass current) {
      Runnable draw = sky;
      if (draw != null && pass == current) {
         pass = null;
         sky = null;
         setDepthRange(current, 0.0F);

         try {
            draw.run();
         } finally {
            setDepthRange(current, 1.0F);
         }
      }
   }

   private static @Nullable VulkanRenderPass vulkan(RenderPass pass) {
      return pass instanceof FrontendRenderPass frontend && frontend.backend instanceof VulkanRenderPass vulkan ? vulkan : null;
   }

   private static void setDepthRange(RenderPass current, float end) {
      VulkanRenderPass pass = vulkan(current);
      if (pass == null) {
         MetalAccess.depthRange(current, end);
         return;
      }

      try (MemoryStack stack = MemoryStack.stackPush()) {
         VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
         viewport.width(pass.outputWidth).height(pass.outputHeight).minDepth(0.0F).maxDepth(end);
         VK12.vkCmdSetViewport(pass.commandBuffer(), 0, viewport);
      }
   }
}
