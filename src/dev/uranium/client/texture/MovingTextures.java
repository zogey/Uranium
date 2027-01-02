package dev.uranium.client.texture;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.timer.PassTimers;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

/**
 * Draws the moving textures of one atlas with the game's own shaders and draws. For each of them the game fills a new descriptor set, although place,
 * frame and level never change: how far a texture is between two frames travels in the number of the first corner. So every set is filled once, when
 * its step comes for the first time, and then only bound. Each of the two pipelines is bound once for a level.
 */
public final class MovingTextures implements AutoCloseable {
   private static final int SETS = 256;
   private static final int CORNERS = 6;
   /** Tests switch it off to get the game's own way. */
   static boolean on = true;
   /** Null on Metal. There are no sets there, so every texture is bound for its draw, but without the detour over the game's own interfaces. */
   private final @Nullable VulkanDevice device;
   private final List<Long> pools = new ArrayList<>();
   private int left;
   /** The sets belong to this. They are only good for the pipelines they were made for. */
   private Object owner = new Object();
   private @Nullable VulkanRenderPipeline blit;
   private @Nullable VulkanRenderPipeline blend;
   private final Draws now = new Draws();
   private final long sampler;
   private final @Nullable TexturesAhead ahead;

   private MovingTextures(@Nullable VulkanDevice device) {
      this.device = device;
      this.ahead = device != null && TexturesAhead.on ? new TexturesAhead(device, this) : null;
      this.sampler = device == null ? 0L : VulkanAccess.vkSampler(RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true));
   }

   /** Null on OpenGL, which has no descriptor sets. */
   public static @Nullable MovingTextures create() {
      VulkanDevice device = VulkanAccess.device();
      return on && VulkanAccess.isModern() ? new MovingTextures(device) : null;
   }

   /** The whole of TextureAtlas.cycleAnimationFrames, without the game's own counting. False: nothing was done. */
   public boolean tickLater() {
      return this.ahead != null && this.ahead.tickLater();
   }

   /** What TextureAtlas.uploadAnimationFrames does. False: nothing was done, the game has to do it. */
   public boolean draw(List<SpriteContents.AnimationState> states, GpuTextureView[] levels, Identifier atlas) {
      this.now.clear();

      for (SpriteContents.AnimationState state : states) {
         if (state.needsToDraw()) {
            this.now.add(state, ((MovingState)state).uranium$step());
         }
      }

      if (this.now.isEmpty()) {
         if (this.ahead != null) {
            this.ahead.ticked(states, levels);
         }

         return true;
      }

      CompiledRenderPipeline blit = pipeline(RenderPipelines.ANIMATE_SPRITE_BLIT);
      CompiledRenderPipeline blend = pipeline(RenderPipelines.ANIMATE_SPRITE_INTERPOLATE);
      if (blit == null || blend == null) {
         return false;
      }

      if (this.device != null) {
         this.keepSetsFor(vulkan(blit), vulkan(blend));
      }

      if (this.ahead != null) {
         this.ahead.pipelines(blit, blend);
      }

      boolean handedIn = this.ahead != null && this.ahead.handIn(this.now);
      if (!handedIn) {
         this.drawNow(levels, atlas, blit, blend);
      }

      if (this.ahead != null) {
         this.ahead.ticked(states, levels);
      }

      return true;
   }

   private void drawNow(GpuTextureView[] levels, Identifier atlas, CompiledRenderPipeline blit, CompiledRenderPipeline blend) {
      for (int level = 0; level < levels.length; level++) {
         try (RenderPass pass = RenderSystem.getDevice()
               .createCommandEncoder()
               .createRenderPass(() -> "Animate " + atlas, RenderPassLayouts.COLOR_ONLY, levels[level])) {
            if (pass instanceof FrontendRenderPass frontend && frontend.backend instanceof VulkanRenderPass vulkan) {
               this.draw(pass, vulkan.commandBuffer(), this.now.blits, blit, level, levels.length);
               this.draw(pass, vulkan.commandBuffer(), this.now.blends, blend, level, levels.length);
            } else if (this.device == null) {
               this.drawWithMetal(pass, this.now.blits, blit, level);
               this.drawWithMetal(pass, this.now.blends, blend, level);
            } else {
               this.drawLikeTheGame(pass, level);
            }
         }
      }
   }

   private void drawWithMetal(RenderPass pass, Draws.Kind draws, CompiledRenderPipeline pipeline, int level) {
      if (draws.states.isEmpty()) {
         return;
      }

      pass.setPipeline(pipeline);
      GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST, true);

      for (int i = 0; i < draws.states.size(); i++) {
         SpriteContents.AnimationState state = draws.states.get(i);
         long step = draws.steps.getLong(i);
         MetalAccess.drawMoving(pass, (MovingState)state, (int)(step >> 32), state.getDrawUbo(level), sampler, CORNERS, (int)step << 3);
      }
   }

   private void drawLikeTheGame(RenderPass pass, int level) {
      RenderSystem.bindDefaultUniforms(pass);

      for (Draws.Kind kind : List.of(this.now.blits, this.now.blends)) {
         for (SpriteContents.AnimationState state : kind.states) {
            state.drawToAtlas(pass, state.getDrawUbo(level));
         }
      }
   }

   private void draw(RenderPass pass, VkCommandBuffer commands, Draws.Kind draws, CompiledRenderPipeline pipeline, int level, int levels) {
      if (draws.states.isEmpty()) {
         return;
      }

      pass.setPipeline(pipeline);
      if (PassTimers.ON) {
         PassTimers.draw(pass::writeTimestamp, draws.states.size(), 0L, (long)CORNERS * draws.states.size());
      }

      this.record(commands, draws, vulkan(pipeline), level, levels);
   }

   /** All draws of one level inside a pass, straight into these commands. */
   void recordLevel(VkCommandBuffer commands, Draws draws, int level, int levels) {
      for (Draws.Kind kind : List.of(draws.blits, draws.blends)) {
         VulkanRenderPipeline pipeline = kind == draws.blits ? this.blit : this.blend;
         if (!kind.states.isEmpty()) {
            VK12.vkCmdBindPipeline(commands, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.vkPipeline());
            this.record(commands, kind, pipeline, level, levels);
         }
      }
   }

   private void record(VkCommandBuffer commands, Draws.Kind draws, VulkanRenderPipeline pipeline, int level, int levels) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         LongBuffer bound = stack.mallocLong(1);

         for (int i = 0; i < draws.states.size(); i++) {
            SpriteContents.AnimationState state = draws.states.get(i);
            MovingState moving = (MovingState)state;
            long step = draws.steps.getLong(i);
            int frame = (int)(step >> 32);
            long[] sets = moving.uranium$sets(this.owner, levels);
            int place = frame * levels + level;
            if (sets[place] == 0L) {
               sets[place] = this.newSet(pipeline, moving, frame, state.getDrawUbo(level));
            }

            VK12.vkCmdBindDescriptorSets(commands, 0, pipeline.pipelineLayout(), 0, bound.put(0, sets[place]), null);
            VK12.vkCmdDraw(commands, CORNERS, 1, (int)step << 3, 0);
         }
      }
   }

   /** Only after the first tick with these pipelines. */
   boolean hasPipelines() {
      return this.blit != null && this.blend != null;
   }

   /** Null: on OpenGL, or a resource pack's shader reads something that can change. */
   private static @Nullable CompiledRenderPipeline pipeline(RenderPipeline pipeline) {
      CompiledRenderPipeline compiled = compiled(pipeline);
      if (compiled instanceof FrontendRenderPipeline frontend && VulkanAccess.isModern()) {
         return frontend.uniforms().stream().allMatch(MovingTextures::staysTheSame) ? compiled : null;
      } else {
         return null;
      }
   }

   static @Nullable CompiledRenderPipeline compiled(RenderPipeline pipeline) {
      return RenderSystem.getCompiledPipelineNullable(pipeline, RenderPassLayouts.COLOR_ONLY.subpass(0));
   }

   private static boolean staysTheSame(CompiledRenderPipeline.CreateInfo.Uniform uniform) {
      return switch (uniform.name()) {
         case "SpriteAnimationInfo" -> uniform.type() == UniformType.UNIFORM_BUFFER;
         case "Sprite", "CurrentSprite", "NextSprite" -> uniform.type() == UniformType.COMBINED_IMAGE_SAMPLER;
         default -> false;
      };
   }

   private static VulkanRenderPipeline vulkan(CompiledRenderPipeline pipeline) {
      return (VulkanRenderPipeline)((FrontendRenderPipeline)pipeline).backendRenderPipeline();
   }

   private void keepSetsFor(VulkanRenderPipeline blit, VulkanRenderPipeline blend) {
      if (this.blit != blit || this.blend != blend) {
         this.forgetSets();
         this.blit = blit;
         this.blend = blend;
      }
   }

   private long newSet(VulkanRenderPipeline pipeline, MovingState state, int step, GpuBufferSlice place) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         LongBuffer out = stack.callocLong(1);
         if (this.left == 0) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(2, stack);
            sizes.get(0).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(SETS);
            sizes.get(1).type(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(2 * SETS);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(SETS).pPoolSizes(sizes);
            VulkanAccess.check(VK12.vkCreateDescriptorPool(this.device.vkDevice(), info, null, out), "vkCreateDescriptorPool(moving textures)");
            this.pools.add(out.get(0));
            this.left = SETS;
         }

         VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
            .sType$Default()
            .descriptorPool(this.pools.getLast())
            .pSetLayouts(stack.longs(pipeline.descriptorSetLayout()));
         VulkanAccess.check(VK12.vkAllocateDescriptorSets(this.device.vkDevice(), info, out), "vkAllocateDescriptorSets(moving textures)");
         this.left--;
         long set = out.get(0);
         List<CompiledRenderPipeline.CreateInfo.Uniform> uniforms = pipeline.uniforms();
         VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(uniforms.size(), stack);

         for (int i = 0; i < uniforms.size(); i++) {
            CompiledRenderPipeline.CreateInfo.Uniform uniform = uniforms.get(i);
            VkWriteDescriptorSet write = writes.get(i).sType$Default().dstSet(set).dstBinding(uniform.binding()).descriptorCount(1);
            if (uniform.type() == UniformType.UNIFORM_BUFFER) {
               write.descriptorType(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                  .pBufferInfo(
                     VkDescriptorBufferInfo.calloc(1, stack).buffer(VulkanAccess.vkBuffer(place.buffer())).offset(place.offset()).range(place.length())
                  );
            } else {
               GpuTextureView frame = state.uranium$picture(step, uniform.name().equals("NextSprite"));
               write.descriptorType(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                  .pImageInfo(
                     VkDescriptorImageInfo.calloc(1, stack)
                        .sampler(this.sampler)
                        .imageView(VulkanAccess.vkImageView(frame))
                        .imageLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                  );
            }
         }

         VK12.vkUpdateDescriptorSets(this.device.vkDevice(), writes, null);
         return set;
      }
   }

   /** The card may still be reading them. */
   private void forgetSets() {
      if (this.ahead != null) {
         this.ahead.forget();
      }

      this.owner = new Object();
      this.left = 0;
      if (!this.pools.isEmpty()) {
         List<Long> old = List.copyOf(this.pools);
         this.pools.clear();
         this.device.createCommandEncoder().queueForDestroy(() -> old.forEach(pool -> VK12.vkDestroyDescriptorPool(this.device.vkDevice(), pool, null)));
      }
   }

   @Override
   public void close() {
      this.forgetSets();
      this.now.clear();
      if (this.ahead != null) {
         this.ahead.close();
      }
   }
}
