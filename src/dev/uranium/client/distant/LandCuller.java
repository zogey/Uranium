package dev.uranium.client.distant;

import com.mojang.renderpearl.api.commands.RenderPass;
import dev.uranium.client.metal.MetalAccess;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.jspecify.annotations.Nullable;

/** The graphics card picks itself what it draws of distant land. Each graphics API has its own way. */
interface LandCuller extends AutoCloseable {
   /** Null if this card can't. Then the processor picks. */
   static @Nullable LandCuller tryCreate() {
      return MetalAccess.isOn() ? MetalLandCuller.tryCreate() : DistantGpuCuller.tryCreate();
   }

   void prepareFrame(
      List<LandPiece> chosen,
      List<LandPiece> leaving,
      LandOrder order,
      boolean isChanging,
      long piecesVersion,
      RealChunks real,
      CameraRenderState camera,
      ClientLevel level,
      double allReal,
      double allPlain,
      LandMemory memory,
      LandMatrix matrix
   );

   void skipFrame();

   void invalidateHistory();

   void draw(RenderPass pass, @Nullable ImprovedFogTextures fog, PipelineBinder binder);

   /** Rectangles in the picture some frames ago. */
   int quads();

   String report();

   @Override
   void close();

   @FunctionalInterface
   interface PipelineBinder {
      boolean bind(RenderPass pass, @Nullable ImprovedFogTextures fog, LandPipelines.Kind kind);
   }
}
