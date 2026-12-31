package dev.uranium.client.distant;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import dev.uranium.client.vulkan.VulkanAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * What somebody looks at in a zoom: the land behind some points of the picture, the crosshair first and then outwards. Read from the depth of the picture, so land behind a hill isn't among it. Without
 * this the land close by came first, and the far hill in the middle of the picture last.
 */
final class LandAim {
   static final int ACROSS = 9;
   static final int DOWN = 7;
   private static final long AGAIN = 100L;
   /** The points in their order, each as its place across and up, from -1 to 1. */
   private static final float[] POINTS = points();
   /** x and z of each place in the world, NaN where the sky is. */
   private double @Nullable [] places;
   private boolean isReading;
   private long readAt;
   private int number;

   private static float[] points() {
      Integer[] order = new Integer[ACROSS * DOWN];
      Arrays.setAll(order, i -> i);
      Arrays.sort(order, (a, b) -> Float.compare(length(a), length(b)));
      float[] points = new float[2 * order.length];

      for (int i = 0; i < order.length; i++) {
         points[2 * i] = across(order[i]);
         points[2 * i + 1] = up(order[i]);
      }

      return points;
   }

   private static float across(int point) {
      return (point % ACROSS * 2 + 1.0F) / ACROSS - 1.0F;
   }

   private static float up(int point) {
      return (point / ACROSS * 2 + 1.0F) / DOWN - 1.0F;
   }

   private static float length(int point) {
      return (float)Math.hypot(across(point), up(point));
   }

   double @Nullable [] places() {
      return this.places;
   }

   void forget() {
      this.places = null;
      this.number++;
   }

   /** When the world is drawn and nothing in front of it yet. changed is told on the render thread some frames later if other land is there. */
   void read(RenderTarget target, CameraRenderState camera, long now, Runnable changed) {
      if (this.isReading || now - this.readAt < AGAIN || target.getDepthTexture() == null || VulkanAccess.device() == null) {
         return;
      }

      this.isReading = true;
      this.readAt = now;
      int count = POINTS.length / 2;
      GpuBuffer copy = RenderSystem.getDevice().createBuffer(() -> "Uranium aim", GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, 4L * count);
      CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();

      for (int i = 0; i < count; i++) {
         encoder.copyTextureToBuffer(target.getDepthTexture(), copy, 4L * i, 0, pixel(POINTS[2 * i], target.width), pixel(POINTS[2 * i + 1], target.height), 1, 1);
      }

      Matrix4f projection = VulkanAccess.levelProjection(camera.projectionMatrix, new Matrix4f());
      Quaternionf turned = new Quaternionf(camera.orientation);
      double x = camera.pos.x;
      double z = camera.pos.z;
      int then = this.number;
      RenderSystem.queueFencedTask(() -> {
         try (var read = copy.map(true, false)) {
            double[] found = places(read.data().order(ByteOrder.nativeOrder()), projection, turned, x, z);
            if (then == this.number && !isSameLand(found, this.places)) {
               this.places = found;
               changed.run();
            }
         } finally {
            this.isReading = false;
            copy.close();
         }
      });
   }

   private static int pixel(float place, int size) {
      return Math.clamp((int)((place + 1.0F) / 2.0F * size), 0, size - 1);
   }

   static double[] places(ByteBuffer depths, Matrix4f projection, Quaternionf turned, double x, double z) {
      double[] places = new double[POINTS.length];

      for (int i = 0; i < places.length; i += 2) {
         float depth = depths.getFloat(2 * i);
         float away = projection.m32() / (depth + projection.m22());
         Vector3f way = new Vector3f(POINTS[i] * away / projection.m00(), POINTS[i + 1] * away / projection.m11(), -away).rotate(turned);
         places[i] = depth == 0.0F ? Double.NaN : x + way.x;
         places[i + 1] = depth == 0.0F ? Double.NaN : z + way.z;
      }

      return places;
   }

   /** Whether all lie in the same tiles of the finest level. */
   private static boolean isSameLand(double[] some, double @Nullable [] others) {
      for (int i = 0; others != null && i < some.length; i++) {
         if (Double.isNaN(some[i]) != Double.isNaN(others[i]) || Math.floor(some[i] / 32.0) != Math.floor(others[i] / 32.0) && !Double.isNaN(some[i])) {
            return false;
         }
      }

      return others != null;
   }

   /** The first of the places that lies in this tile, -1 if none does. */
   static int first(double[] places, int level, int tileX, int tileZ) {
      double size = 32 << level;

      for (int i = 0; i < places.length; i += 2) {
         if (Math.floor(places[i] / size) == tileX && Math.floor(places[i + 1] / size) == tileZ) {
            return i / 2;
         }
      }

      return -1;
   }
}
