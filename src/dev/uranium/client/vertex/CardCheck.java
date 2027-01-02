package dev.uranium.client.vertex;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.PoseStack.Pose;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.uranium.client.vulkan.StorageBuffer;
import dev.uranium.client.vulkan.VulkanAccess;
import java.util.EnumSet;
import java.util.Random;
import net.minecraft.client.model.geom.ModelPart.Cube;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.core.Direction;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Before the card may work out corners, it does some hundred boxes that nobody sees, and every bit has to be like the processor's. No card
 * promises that in so many words, and layers over a mob are only drawn where the depth is equal. Nobody waits for the answer, it comes some frames later.
 */
final class CardCheck {
   private static final int BOXES = 256;
   private static final int SHAPES = 32;
   static final int BOX_BYTES = 24 * LateShape.VERTEX_SIZE;
   private static final int BYTES = BOXES * BOX_BYTES;
   private final StorageBuffer got;
   private long want;
   private boolean arrived;

   CardCheck(@Nullable VulkanDevice device, CardCorners card) {
      this.want = MemoryUtil.nmemAllocChecked(BYTES);
      StorageBuffer memory = null;

      try {
         memory = StorageBuffer.hostReadback(device, BYTES, "Uranium mob check");
         this.got = memory;
         this.start(device, card);
      } catch (RuntimeException e) {
         if (memory != null) {
            memory.close();
         }

         this.freeWant();
         throw e;
      }
   }

   private void start(@Nullable VulkanDevice device, CardCorners card) {
      Random random = new Random(1L);
      CubeVertices[] shapes = new CubeVertices[SHAPES];

      for (int i = 0; i < SHAPES; i++) {
         Cube cube = new Cube(
            random.nextInt(64), random.nextInt(32), random.nextFloat(-8.0F, 8.0F), random.nextFloat(-8.0F, 8.0F), random.nextFloat(-8.0F, 8.0F),
            random.nextInt(1, 13), random.nextInt(1, 13), random.nextInt(1, 13), 0.0F, i % 4 * 0.25F, 0.1F, i % 2 == 0, 64.0F, 32.0F, EnumSet.allOf(Direction.class)
         );
         shapes[i] = CubeVertices.of(null, cube.polygons);
         shapes[i].seenForCard = true;
      }

      LateShape[] boxes = new LateShape[BOXES];
      Pose[] poses = new Pose[BOXES];
      int[] details = new int[BOXES * 4];
      long[] targets = new long[BOXES];
      int[] order = new int[BOXES];
      Place[] places = new Place[BOXES];
      CubeVertices.Scratch scratch = new CubeVertices.Scratch();

      for (int i = 0; i < BOXES; i++) {
         PoseStack stack = new PoseStack();
         stack.translate(random.nextFloat(-90.0F, 90.0F), random.nextFloat(-40.0F, 40.0F), random.nextFloat(-90.0F, 90.0F));
         Quaternionf turn = new Quaternionf();
         stack.last().rotate(turn.rotationZYX(random.nextFloat(-3.0F, 3.0F), random.nextFloat(-3.0F, 3.0F), random.nextFloat(-3.0F, 3.0F)));
         if (i % 3 != 0) {
            stack.scale(-random.nextFloat(0.5F, 2.0F), -random.nextFloat(0.5F, 2.0F), random.nextFloat(0.5F, 2.0F));
         }

         boxes[i] = shapes[i % SHAPES];
         poses[i] = stack.last();
         places[i] = new Place(random.nextFloat(), random.nextFloat(), random.nextFloat(), random.nextFloat());
         details[i * 4] = i;
         details[i * 4 + 1] = i;
         details[i * 4 + 2] = random.nextInt();
         details[i * 4 + 3] = random.nextInt();
         targets[i] = this.want + (long)i * BOX_BYTES;
         order[i] = i;
         boxes[i].write(targets[i], poses[i], places[i], details[i * 4 + 1], details[i * 4 + 2], details[i * 4 + 3], scratch);
      }

      CardCorners.Batch batch = card.gather(boxes, new Object[BOXES], details, targets, order, BOXES, BOXES, BOXES, this.want, BYTES, 0L);
      if (batch == null || batch.boxes() != BOXES) {
         throw new IllegalStateException("The check's boxes were not taken");
      }

      for (int i = 0; i < BOXES; i++) {
         CubeVertices.writePose(batch.poses() + (long)i * CardCorners.POSE_BYTES, poses[i], scratch.vector);
         // each box has a light of its own, so it has a look of its own
         long place = batch.looks() + (long)i * CardCorners.LOOK_BYTES + 16L;
         MemoryUtil.memPutFloat(place, places[i].u);
         MemoryUtil.memPutFloat(place + 4L, places[i].v);
         MemoryUtil.memPutFloat(place + 8L, places[i].width);
         MemoryUtil.memPutFloat(place + 12L, places[i].height);
      }

      batch.send(this.got);
      VulkanAccess.later(device, () -> this.arrived = true);
   }

   boolean hasArrived() {
      return this.arrived;
   }

   boolean isSame() {
      return MemoryUtil.memByteBuffer(this.want, BYTES).mismatch(MemoryUtil.memByteBuffer(this.got.address(), BYTES)) == -1;
   }

   void close() {
      this.got.close();
      this.freeWant();
   }

   private void freeWant() {
      MemoryUtil.nmemFree(this.want);
      this.want = 0L;
   }

   /** The same maths as the game's sprites. */
   private record Place(float u, float v, float width, float height) implements UvMapping {
      @Override
      public float getU(float offset) {
         return this.u + this.width * offset;
      }

      @Override
      public float getV(float offset) {
         return this.v + this.height * offset;
      }
   }
}
