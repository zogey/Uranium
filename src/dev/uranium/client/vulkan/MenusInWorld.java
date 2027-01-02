package dev.uranium.client.vulkan;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.client.metal.MetalAccess;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.client.renderer.RenderPassLayouts;
import org.jspecify.annotations.Nullable;

/**
 * Menus draw onto the color of the picture only, world and hand onto color and depth. For the card these are two kinds of passes, so it has to stop between them.
 * With pipelines made for the world's kind, the menus go on in the world's pass. They neither look at the depth nor change it.
 */
public final class MenusInWorld {
   private MenusInWorld() {
   }

   /** The depth of the pass the menus can go on in, or nothing. */
   public static @Nullable GpuTextureView depthToGoOnWith(GpuTextureView color) {
      RenderPassDescriptor open = openPass();
      if (open == null || !open.layout().equals(RenderPassLayouts.COLOR_DEPTH)) {
         return null;
      }

      List<RenderPassDescriptor.Attachment> attachments = open.attachments();
      return attachments.size() == 2
            && attachments.getFirst().textureView() == color
            && open.renderArea().equals(new RenderPass.RenderArea(0, 0, color.getWidth(0), color.getHeight(0)))
         ? attachments.get(1).textureView()
         : null;
   }

   private static @Nullable RenderPassDescriptor openPass() {
      if (MetalAccess.isOn()) {
         return MetalAccess.openPass();
      }

      VulkanDevice device = VulkanAccess.device();
      return device != null && (Object)device.createCommandEncoder() instanceof OpenPass encoder ? encoder.uranium$openPass() : null;
   }

   /** One that compares depths would find none in the menus' own pass and draw everything. In the world's pass it would find some. */
   public static boolean ignoresDepth(RenderPipeline pipeline) {
      return pipeline.getDepthStencilState() == null;
   }

   /** Made while loading like the game's own, so that the first menu doesn't have to wait for them. */
   public static Stream<PipelineCache.Key> withWorldKind(Stream<PipelineCache.Key> keys) {
      return keys.flatMap(
            key -> key.subpass().equals(RenderPassLayouts.COLOR_ONLY.subpass(0)) && ignoresDepth(key.pipeline())
               ? Stream.of(key, new PipelineCache.Key(key.pipeline(), RenderPassLayouts.COLOR_DEPTH.subpass(0)))
               : Stream.of(key)
         )
         .distinct();
   }
}
