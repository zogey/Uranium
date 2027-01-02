package dev.uranium.client.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import dev.uranium.client.metal.MetalAccess;
import dev.uranium.client.timer.PassTimers;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTMemoryBudget;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkMemoryHeap;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryBudgetPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties2;
import org.lwjgl.vulkan.VkMemoryBarrier2.Buffer;

public final class VulkanAccess {
   private static final boolean ENABLED = !"false".equals(System.getProperty("uranium.vulkan.cull"));
   private static final Matrix4f LEVEL_PROJECTION = new Matrix4f();
   private static boolean hasLevelProjection;
   private static @Nullable VulkanDevice cachedMemoryDevice;
   private static long cachedDeviceLocalMB = -1L;
   private static final Map<VulkanDevice, List<Runnable>> BEFORE_CLOSE = new IdentityHashMap<>();
   private static final List<Runnable> BEFORE_METAL_CLOSES = new ArrayList<>();

   private VulkanAccess() {
   }

   public static void recordLevelProjection(Matrix4f projection) {
      LEVEL_PROJECTION.set(projection);
      hasLevelProjection = true;
   }

   public static boolean hasLevelProjection() {
      return hasLevelProjection;
   }

   public static Matrix4f levelProjection(Matrix4f fallback, Matrix4f out) {
      return out.set(hasLevelProjection ? LEVEL_PROJECTION : fallback);
   }

   public static @Nullable VulkanDevice device() {
      return RenderSystem.tryGetDevice() instanceof FrontendGpuDevice frontend && frontend.backend instanceof VulkanDevice vulkan ? vulkan : null;
   }

   /** Vulkan or Metal. Both let a buffer be written while the card reads another part of it, and both count their submits. OpenGL does neither. */
   public static boolean isModern() {
      return device() != null || MetalAccess.isOn();
   }

   /** When the card is done with what is written now. Without a device it is Metal's. */
   public static void later(@Nullable VulkanDevice device, Runnable work) {
      if (device != null) {
         device.createCommandEncoder().queueForDestroy(work::run);
      } else {
         MetalAccess.later(work);
      }
   }

   /** The number of the submit that is written now, -1 on OpenGL. */
   public static long submitIndex() {
      VulkanDevice device = device();
      return device != null ? device.createCommandEncoder().currentSubmitIndex : MetalAccess.isOn() ? MetalAccess.submitIndex() : -1L;
   }

   /** For things kept as long as the device lives. Vulkan wants all of them gone before the device is. */
   public static synchronized void beforeClose(VulkanDevice device, Runnable cleanUp) {
      BEFORE_CLOSE.computeIfAbsent(device, d -> new ArrayList<>()).add(cleanUp);
   }

   /** The same without a device at hand. On OpenGL nothing has to be done, the context takes everything with it. */
   public static void beforeClose(Runnable cleanUp) {
      VulkanDevice device = device();
      if (device != null) {
         beforeClose(device, cleanUp);
      } else if (MetalAccess.isOn()) {
         synchronized (VulkanAccess.class) {
            BEFORE_METAL_CLOSES.add(cleanUp);
         }
      }
   }

   /** The device ends now. It waits for the card and empties its queue of things to destroy after this. */
   public static synchronized void closing(VulkanDevice device) {
      ComputePipeline.forgetAll();
      List<Runnable> all = BEFORE_CLOSE.remove(device);
      if (all != null) {
         all.forEach(Runnable::run);
      }

      if (cachedMemoryDevice == device) {
         cachedMemoryDevice = null;
      }
   }

   /** The same for Metal. */
   public static synchronized void closing() {
      List<Runnable> all = List.copyOf(BEFORE_METAL_CLOSES);
      BEFORE_METAL_CLOSES.clear();
      all.forEach(Runnable::run);
   }

   public static boolean isAvailable() {
      return device() != null;
   }

   public static long deviceLocalMemoryMB() {
      VulkanDevice dev = device();
      if (dev == null) {
         return MetalAccess.isOn() ? MetalAccess.memoryMB() : -1L;
      }

      if (dev == cachedMemoryDevice && cachedDeviceLocalMB >= 0L) {
         return cachedDeviceLocalMB;
      }

      long largestBytes = 0L;
      MemoryStack stack = MemoryStack.stackPush();

      try {
         VkPhysicalDeviceMemoryProperties props = VkPhysicalDeviceMemoryProperties.calloc(stack);
         VK12.vkGetPhysicalDeviceMemoryProperties(dev.vkDevice().getPhysicalDevice(), props);
         int count = props.memoryHeapCount();

         for (int i = 0; i < count; i++) {
            VkMemoryHeap heap = props.memoryHeaps(i);
            if ((heap.flags() & 1) != 0 && heap.size() > largestBytes) {
               largestBytes = heap.size();
            }
         }
      } catch (Throwable var9) {
         if (stack != null) {
            try {
               stack.close();
            } catch (Throwable var8) {
               var9.addSuppressed(var8);
            }
         }

         throw var9;
      }

      if (stack != null) {
         stack.close();
      }

      cachedMemoryDevice = dev;
      cachedDeviceLocalMB = largestBytes > 0L ? largestBytes >> 20 : -1L;
      return cachedDeviceLocalMB;
   }

   /** What the card says is free for this game right now, or -1 if it doesn't tell (VK_EXT_memory_budget). */
   public static long freeMemoryMB() {
      VulkanDevice device = device();
      if (device == null) {
         return MetalAccess.isOn() ? MetalAccess.freeMemoryMB() : -1L;
      }

      VkPhysicalDevice card = device.vkDevice().getPhysicalDevice();
      if (!tellsBudget(card)) {
         return -1L;
      }

      try (MemoryStack stack = MemoryStack.stackPush()) {
         VkPhysicalDeviceMemoryBudgetPropertiesEXT budget = VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(stack).sType$Default();
         VkPhysicalDeviceMemoryProperties2 all = VkPhysicalDeviceMemoryProperties2.calloc(stack).sType$Default().pNext(budget);
         VK12.vkGetPhysicalDeviceMemoryProperties2(card, all);
         VkPhysicalDeviceMemoryProperties heaps = all.memoryProperties();
         long largest = 0L;
         long free = -1L;

         for (int i = 0; i < heaps.memoryHeapCount(); i++) {
            VkMemoryHeap heap = heaps.memoryHeaps(i);
            if ((heap.flags() & 1) != 0 && heap.size() > largest) {
               largest = heap.size();
               free = Math.max(0L, budget.heapBudget(i) - budget.heapUsage(i)) >> 20;
            }
         }

         return free;
      }
   }

   private static boolean tellsBudget(VkPhysicalDevice card) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         IntBuffer count = stack.callocInt(1);
         VK12.vkEnumerateDeviceExtensionProperties(card, (String)null, count, null);

         try (VkExtensionProperties.Buffer extensions = VkExtensionProperties.calloc(count.get(0))) {
            VK12.vkEnumerateDeviceExtensionProperties(card, (String)null, count, extensions);

            for (VkExtensionProperties extension : extensions) {
               if (extension.extensionNameString().equals(EXTMemoryBudget.VK_EXT_MEMORY_BUDGET_EXTENSION_NAME)) {
                  return true;
               }
            }
         }
      }

      return false;
   }

   public static boolean supportsIndirectCount() {
      if (!ENABLED) {
         return false;
      }

      VulkanDevice device = device();
      return device != null && device.enabledFeatures.contains(VulkanFeatures.DRAW_INDIRECT_COUNT_FEATURESET);
   }

   public static long vkBuffer(GpuBuffer buffer) {
      return ((VulkanGpuBuffer)buffer).vkBuffer();
   }

   public static long vkImage(GpuTexture texture) {
      return ((VulkanGpuTexture)texture).vkImage();
   }

   public static long vkImageView(GpuTextureView view) {
      return ((VulkanGpuTextureView)view).vkImageView();
   }

   public static long vkSampler(GpuSampler sampler) {
      return ((VulkanGpuSampler)sampler).vkSampler();
   }

   public static void submitCompute(VulkanDevice device, Consumer<VkCommandBuffer> recorder) {
      submitCompute(device, "Uranium compute", recorder);
   }

   public static void submitCompute(VulkanDevice device, String name, Consumer<VkCommandBuffer> recorder) {
      if (PassTimers.ON) {
         PassTimers.compute();
      }

      VulkanCommandEncoder encoder = device.createCommandEncoder();
      VkCommandBuffer cmd = encoder.allocateAndBeginTransientCommandBuffer();
      Marks.begin(device, cmd, name);
      recorder.accept(cmd);
      Marks.end(device, cmd, name);
      check(VK12.vkEndCommandBuffer(cmd), "vkEndCommandBuffer");
      encoder.execute(cmd);
   }

   /** For looking for the fault of the old Radeons, see DistantGpuCuller.stopsTheCard: "full" makes each of our barriers wait for everything and make everything visible. */
   public static final boolean FULL_BARRIERS = "full".equals(System.getProperty("uranium.vulkan.barriers"));
   /** For the same: false draws each list of commands with its full room, without a count made by the card. */
   public static final boolean DRAW_COUNT = !"false".equals(System.getProperty("uranium.vulkan.count"));

   public static void barrier(VkCommandBuffer cmd, MemoryStack stack, long srcStage, long srcAccess, long dstStage, long dstAccess) {
      if (FULL_BARRIERS) {
         srcStage = dstStage = 0x10000L;
         srcAccess = dstAccess = 0x18000L;
      }

      Buffer barrier = VkMemoryBarrier2.calloc(1, stack).sType$Default();
      barrier.srcStageMask(srcStage);
      barrier.srcAccessMask(srcAccess);
      barrier.dstStageMask(dstStage);
      barrier.dstAccessMask(dstAccess);
      VkDependencyInfo dep = VkDependencyInfo.calloc(stack).sType$Default();
      dep.pMemoryBarriers(barrier);
      KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, dep);
   }

   public static void check(int vkResult, String action) {
      if (vkResult != 0) {
         throw new IllegalStateException("Vulkan error " + vkResult + " during " + action);
      }
   }
}
