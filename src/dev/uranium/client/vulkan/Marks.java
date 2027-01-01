package dev.uranium.client.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointStorage;
import com.mojang.renderpearl.backend.vulkan.checkpoints.CheckpointExtension.CheckpointType;
import dev.uranium.Uranium;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import org.lwjgl.vulkan.VkCommandBuffer;

/** Names our work on the card like Minecraft names its passes, so that the message after a lost card says where it stopped. Only with -Duranium.vulkan.checkpoints=true. */
public interface Marks {
   boolean ON = Boolean.getBoolean("uranium.vulkan.checkpoints");

   /** On the command encoder. */
   CheckpointStorage uranium$marks();

   /** Into logs/uranium-card.txt and onto the disk before it returns: a fault of the card can take the whole PC with it, and the log's last lines too. */
   static void keep(String text) {
      if (ON) {
         try (FileChannel file = FileChannel.open(Path.of("logs", "uranium-card.txt"), StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            file.write(ByteBuffer.wrap((LocalDateTime.now() + " " + text.strip() + "\n").getBytes(StandardCharsets.UTF_8)));
            file.force(true);
         } catch (IOException e) {
            Uranium.LOGGER.warn("Could not write down what the graphics card does", e);
         }
      }
   }

   static void begin(VulkanDevice device, VkCommandBuffer commands, String name) {
      if (ON) {
         ((Marks)device.createCommandEncoder()).uranium$marks().recordCheckpoint(commands, CheckpointType.BEGIN_RENDER_PASS, () -> name);
      }
   }

   static void end(VulkanDevice device, VkCommandBuffer commands, String name) {
      if (ON) {
         ((Marks)device.createCommandEncoder()).uranium$marks().recordCheckpoint(commands, CheckpointType.END_RENDER_PASS, () -> name);
      }
   }
}
