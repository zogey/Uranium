package dev.uranium.client.mixin.view.frame_data;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import dev.uranium.client.vulkan.VulkanAccess;
import java.util.List;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.DynamicGpuData.ChunkSectionInfo;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The places of the sections: 24 bytes for each, new in every frame. The commands that go with them are written in place by the game already. */
@Mixin(DynamicGpuData.class)
abstract class DynamicGpuDataMixin {
   @Shadow
   @Final
   public static int CHUNK_SECTION_UBO_SIZE;
   @Shadow
   private @Nullable DynamicGpuDataStorage<ChunkSectionInfo> chunkSections;

   @Inject(method = "writeChunkSectionsInstanced", at = @At("HEAD"))
   private void uranium$inPlace(List<ChunkSectionInfo> infos, CallbackInfoReturnable<GpuBufferSlice> cir) {
      if (VulkanAccess.isModern() && (this.chunkSections == null || (this.chunkSections.usage() & GpuBuffer.USAGE_VERTEX) == 0)) {
         if (this.chunkSections != null) {
            this.chunkSections.close();
         }

         this.chunkSections = new DynamicGpuDataStorageMapped<>("Chunk Sections Instanced", CHUNK_SECTION_UBO_SIZE, GpuBuffer.USAGE_VERTEX, 2);
      }
   }
}
