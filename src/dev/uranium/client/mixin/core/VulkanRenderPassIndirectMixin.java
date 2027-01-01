package dev.uranium.client.mixin.core;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor.Attachment;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import dev.uranium.client.vulkan.IndirectCountPass;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkSubpassBeginInfo;
import org.lwjgl.vulkan.VkSubpassEndInfoKHR;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(VulkanRenderPass.class)
abstract class VulkanRenderPassIndirectMixin implements IndirectCountPass {
   @Unique
   private static final int FB_CACHE_SIZE = 4;
   @Unique
   private static VulkanDevice uranium$fbDevice;
   @Unique
   private static final long[] uranium$fbHandles = new long[4];
   @Unique
   private static final long[] uranium$fbRenderPasses = new long[4];
   @Unique
   private static final int[] uranium$fbWidths = new int[4];
   @Unique
   private static final int[] uranium$fbHeights = new int[4];
   @Unique
   private static final GpuTextureView[][] uranium$fbViews = new GpuTextureView[4][];
   @Unique
   private static int uranium$fbNextSlot;

   @Override
   public void uranium$drawIndexedIndirectCount(long commandBuffer, long commandOffset, long countBuffer, long countOffset, int maxDrawCount) {
      if (maxDrawCount > 0) {
         VulkanRenderPass self = (VulkanRenderPass)(Object)this;
         int clampedDrawCount = Math.min(maxDrawCount, self.device.getDeviceInfo().limits().maxDrawIndirectDrawCount());
         if (clampedDrawCount > 0) {
            self.pushDescriptors();
            if (!VulkanAccess.DRAW_COUNT) {
               // The distant land's commands were cleared before; the culler of real chunks (off by default) doesn't do that.
               VK12.vkCmdDrawIndexedIndirect(self.commandBuffer(), commandBuffer, commandOffset, clampedDrawCount, VkDrawIndexedIndirectCommand.SIZEOF);
               return;
            }

            VK12.vkCmdDrawIndexedIndirectCount(
               self.commandBuffer(), commandBuffer, commandOffset, countBuffer, countOffset, clampedDrawCount, VkDrawIndexedIndirectCommand.SIZEOF
            );
         }
      }
   }

   @Override
   public VkCommandBuffer uranium$commands() {
      return ((VulkanRenderPass)(Object)this).commandBuffer();
   }

   @Override
   public void uranium$drawIndexedIndirect(long indexBuffer, long commandBuffer, long commandOffset) {
      VulkanRenderPass self = (VulkanRenderPass)(Object)this;
      self.pushDescriptors();
      VK12.vkCmdBindIndexBuffer(self.commandBuffer(), indexBuffer, 0L, VK12.VK_INDEX_TYPE_UINT32);
      VK12.vkCmdDrawIndexedIndirect(self.commandBuffer(), commandBuffer, commandOffset, 1, VkDrawIndexedIndirectCommand.SIZEOF);
   }

   @Override
   public void uranium$suspendForCompute(RenderPassLayout layout, List<GpuTextureView> attachments, Consumer<VkCommandBuffer> computeWork) {
      VulkanRenderPass self = (VulkanRenderPass)(Object)this;
      VkCommandBuffer cmd = self.commandBuffer();
      MemoryStack stack = MemoryStack.stackPush();

      try {
         VkSubpassEndInfoKHR endInfo = VkSubpassEndInfoKHR.calloc(stack).sType$Default();
         VK12.vkCmdEndRenderPass2(cmd, endInfo);
         VulkanAccess.barrier(cmd, stack, 1024L, 256L, 1024L, 384L);
         VulkanAccess.barrier(cmd, stack, 768L, 1024L, 2048L, 30064771072L);
         computeWork.accept(cmd);
         VulkanAccess.barrier(cmd, stack, 6144L, 17179873280L, 770L, 1537L);
         int count = attachments.size();
         List<Attachment> loadAttachments = new ArrayList<>(count);
         GpuTextureView[] views = new GpuTextureView[count];

         for (int i = 0; i < count; i++) {
            GpuTextureView view = attachments.get(i);
            loadAttachments.add(new Attachment(view, true, true, null));
            views[i] = view;
         }

         long vkRenderPass = self.device.renderpassCache().getRenderPass(layout, loadAttachments);
         long framebuffer = uranium$getOrCreateFramebuffer(self, stack, vkRenderPass, views, self.outputWidth, self.outputHeight);
         VkRect2D vkArea = VkRect2D.calloc(stack);
         if (self.renderArea != null) {
            vkArea.offset().set(self.renderArea.x(), self.renderArea.y());
            vkArea.extent().set(self.renderArea.width(), self.renderArea.height());
         } else {
            vkArea.offset().set(0, 0);
            vkArea.extent().set(self.outputWidth, self.outputHeight);
         }

         VkRenderPassBeginInfo beginInfo = VkRenderPassBeginInfo.calloc(stack)
            .sType$Default()
            .renderPass(vkRenderPass)
            .framebuffer(framebuffer)
            .renderArea(vkArea);
         VkSubpassBeginInfo subpassBeginInfo = VkSubpassBeginInfo.calloc(stack).sType$Default().contents(0);
         VK12.vkCmdBeginRenderPass2(cmd, beginInfo, subpassBeginInfo);
         self.setViewport(0, 0, self.outputWidth, self.outputHeight);
         self.disableScissor();
         if (self.pipeline != null) {
            VK12.vkCmdBindPipeline(cmd, 0, self.pipeline.vkPipeline());
         }

         self.anyDescriptorDirty = true;
      } catch (Throwable var19) {
         if (stack != null) {
            try {
               stack.close();
            } catch (Throwable var18) {
               var19.addSuppressed(var18);
            }
         }

         throw var19;
      }

      if (stack != null) {
         stack.close();
      }
   }

   @Unique
   private static long uranium$getOrCreateFramebuffer(VulkanRenderPass self, MemoryStack stack, long vkRenderPass, GpuTextureView[] views, int width, int height) {
      if (uranium$fbDevice != self.device) {
         Arrays.fill(uranium$fbHandles, 0L);
         Arrays.fill(uranium$fbRenderPasses, 0L);
         Arrays.fill(uranium$fbViews, null);
         uranium$fbDevice = self.device;
         uranium$fbNextSlot = 0;
         VulkanAccess.beforeClose(self.device, () -> uranium$dropAll());
      }

      for (int i = 0; i < 4; i++) {
         if (uranium$fbHandles[i] != 0L
            && uranium$fbRenderPasses[i] == vkRenderPass
            && uranium$fbWidths[i] == width
            && uranium$fbHeights[i] == height
            && Arrays.equals(uranium$fbViews[i], views)) {
            return uranium$fbHandles[i];
         }
      }

      for (int i = 0; i < 4; i++) {
         if (uranium$fbHandles[i] != 0L && Arrays.stream(uranium$fbViews[i]).anyMatch(GpuTextureView::isClosed)) {
            uranium$dropFramebuffer(self.device, i);
         }
      }

      LongBuffer fbAttachments = stack.mallocLong(views.length);

      for (GpuTextureView view : views) {
         fbAttachments.put(((VulkanGpuTextureView)view).vkImageView());
      }

      fbAttachments.flip();
      VkFramebufferCreateInfo fbInfo = VkFramebufferCreateInfo.calloc(stack)
         .sType$Default()
         .renderPass(vkRenderPass)
         .pAttachments(fbAttachments)
         .width(width)
         .height(height)
         .layers(1);
      LongBuffer fbPtr = stack.callocLong(1);
      VulkanAccess.check(VK12.vkCreateFramebuffer(self.device.vkDevice(), fbInfo, null, fbPtr), "vkCreateFramebuffer(resume)");
      long created = fbPtr.get(0);
      int slot = uranium$fbNextSlot;
      uranium$fbNextSlot = (slot + 1) % 4;
      uranium$dropFramebuffer(self.device, slot);
      uranium$fbHandles[slot] = created;
      uranium$fbRenderPasses[slot] = vkRenderPass;
      uranium$fbWidths[slot] = width;
      uranium$fbHeights[slot] = height;
      uranium$fbViews[slot] = views;
      return created;
   }

   @Unique
   private static void uranium$dropAll() {
      for (int i = 0; i < 4; i++) {
         uranium$dropFramebuffer(uranium$fbDevice, i);
      }

      uranium$fbDevice = null;
   }

   @Unique
   private static void uranium$dropFramebuffer(VulkanDevice device, int slot) {
      long old = uranium$fbHandles[slot];
      if (old != 0L) {
         device.createCommandEncoder().queueForDestroy(() -> VK12.vkDestroyFramebuffer(device.vkDevice(), old, null));
      }

      uranium$fbHandles[slot] = 0L;
      uranium$fbViews[slot] = null;
   }
}
