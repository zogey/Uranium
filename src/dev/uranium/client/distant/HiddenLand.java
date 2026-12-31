package dev.uranium.client.distant;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.uranium.Uranium;
import dev.uranium.distant.LandView;
import dev.uranium.mixin.UraniumMixinPlugin;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.ARBBufferStorage;
import org.lwjgl.opengl.ARBShaderImageLoadStore;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;

/**
 * For OpenGL: the card draws the box of each piece against the depth of what is there already, without color, and notes which boxes had a pixel. The answer is read some frames later without
 * waiting, and pieces without one aren't drawn. On Vulkan DistantGpuCuller does this.
 */
final class HiddenLand implements AutoCloseable {
   private static final int MOST = 16384;
   private static final int FRAMES = 4;
   private static final int FLOATS = 6;
   private static final int BINDING = 7;
   /** A piece that is drawn is asked about every so many frames, a hidden one in every frame. */
   private static final int REST = 8;
   private static final int MAPPING = GL30.GL_MAP_READ_BIT | ARBBufferStorage.GL_MAP_PERSISTENT_BIT | ARBBufferStorage.GL_MAP_COHERENT_BIT;
   private static final String VERTEX = """
      #version 330 core
      layout(location = 0) in vec3 low;
      layout(location = 1) in vec3 high;
      uniform mat4 sight;
      flat out int box;
      void main() {
          int corner = 1 << gl_VertexID;
          bvec3 far = bvec3((0x287a & corner) != 0, (0x02af & corner) != 0, (0x31e3 & corner) != 0);
          gl_Position = sight * vec4(mix(low, high, far), 1.0);
          box = gl_InstanceID;
      }
      """;
   private static final String FRAGMENT = """
      #version 330 core
      #extension GL_ARB_shader_storage_buffer_object : require
      #extension GL_ARB_shader_image_load_store : require
      #extension GL_ARB_shading_language_420pack : require
      layout(early_fragment_tests) in;
      layout(std430, binding = 7) buffer Seen {
          int seen[];
      };
      uniform int frame;
      flat in int box;
      void main() {
          seen[box] = frame;
      }
      """;
   private final int program;
   private final int sight;
   private final int number;
   private final int corners;
   private final int seen;
   private final int answers;
   private final ByteBuffer answer;
   private final FloatBuffer boxes;
   private final int[] vertices = new int[FRAMES];
   private final long[] fences = new long[FRAMES];
   private final int[] frames = new int[FRAMES];
   private final List<List<LandPiece>> asked = new ArrayList<>();
   private List<LandPiece> next = new ArrayList<>();
   private int frame = 1;

   private HiddenLand() {
      this.program = GL20.glCreateProgram();
      this.add(GL20.GL_VERTEX_SHADER, VERTEX);
      this.add(GL20.GL_FRAGMENT_SHADER, FRAGMENT);
      GL20.glLinkProgram(this.program);
      if (GL20.glGetProgrami(this.program, GL20.GL_LINK_STATUS) == 0) {
         String why = GL20.glGetProgramInfoLog(this.program);
         GL20.glDeleteProgram(this.program);
         throw new IllegalStateException(why);
      }

      this.sight = GL20.glGetUniformLocation(this.program, "sight");
      this.number = GL20.glGetUniformLocation(this.program, "frame");
      this.boxes = MemoryUtil.memAllocFloat(MOST * FLOATS);
      this.corners = GL30.glGenVertexArrays();
      this.seen = GL15.glGenBuffers();
      GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, this.seen);
      GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, new int[MOST], GL15.GL_DYNAMIC_COPY);
      this.answers = GL15.glGenBuffers();
      GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, this.answers);
      long size = (long)FRAMES * MOST * Integer.BYTES;
      ARBBufferStorage.glBufferStorage(GL31.GL_COPY_WRITE_BUFFER, size, MAPPING | ARBBufferStorage.GL_CLIENT_STORAGE_BIT);
      this.answer = GL30.glMapBufferRange(GL31.GL_COPY_WRITE_BUFFER, 0L, size, MAPPING);
      GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
      GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);

      for (int i = 0; i < FRAMES; i++) {
         this.vertices[i] = GL15.glGenBuffers();
         this.asked.add(new ArrayList<>());
      }
   }

   private void add(int type, String source) {
      int shader = GL20.glCreateShader(type);
      GL20.glShaderSource(shader, source);
      GL20.glCompileShader(shader);
      GL20.glAttachShader(this.program, shader);
      GL20.glDeleteShader(shader);
   }

   static @Nullable HiddenLand tryCreate() {
      if (!UraniumMixinPlugin.states().isOn("distant.hidden_land")
         || !"OpenGL".equals(RenderSystem.getDevice().getDeviceInfo().backendName())
         || !hasAll(GL.getCapabilities())) {
         return null;
      }

      try {
         return new HiddenLand();
      } catch (IllegalStateException e) {
         Uranium.LOGGER.warn("Could not look for hidden distant land, all of it is drawn", e);
         return null;
      }
   }

   private static boolean hasAll(GLCapabilities card) {
      return card.GL_ARB_buffer_storage
         && card.GL_ARB_shader_storage_buffer_object
         && card.GL_ARB_shader_image_load_store
         && card.GL_ARB_shading_language_420pack;
   }

   /** Before the pieces of a frame are chosen: takes the answers that are there. */
   void begin() {
      this.frame++;
      // What was collected for a frame that then drew no land.
      this.next.clear();
      this.boxes.clear();

      for (int i = 0; i < FRAMES; i++) {
         if (this.fences[i] != 0L && GL32.glClientWaitSync(this.fences[i], 0, 0L) != GL32.GL_TIMEOUT_EXPIRED) {
            GL32.glDeleteSync(this.fences[i]);
            this.fences[i] = 0L;
            List<LandPiece> pieces = this.asked.get(i);

            for (int j = 0; j < pieces.size(); j++) {
               LandPiece piece = pieces.get(j);
               if (piece.checkedAt < this.frames[i]) {
                  piece.checkedAt = this.frames[i];
                  piece.hidden = this.answer.getInt((i * MOST + j) * Integer.BYTES) != this.frames[i];
               }
            }

            pieces.clear();
         }
      }
   }

   /** Whether the last answer says so and is fresh enough. Also puts the piece on the list for the next question. */
   boolean hides(LandPiece piece, Vec3 camera) {
      boolean hidden = piece.hidden && this.frame - piece.checkedAt <= FRAMES + 1;
      if ((hidden || (this.frame + LandView.tileZ(piece.key) + LandView.tileX(piece.key) & REST - 1) == 0) && this.next.size() < MOST) {
         AABB box = piece.box;
         // A little larger, more so far away, where the depth is coarse and the camera moves on until the answer is there.
         float more = 1.0F + (float)Math.max(Math.abs(box.minX - camera.x), Math.abs(box.minZ - camera.z)) * 0.002F;
         float x = (float)(box.minX - camera.x) - more;
         float y = (float)(box.minY - camera.y) - more;
         float z = (float)(box.minZ - camera.z) - more;
         float toX = (float)(box.maxX - camera.x) + more;
         float toY = (float)(box.maxY - camera.y) + more;
         float toZ = (float)(box.maxZ - camera.z) + more;
         if (x < 1.0F && toX > -1.0F && y < 1.0F && toY > -1.0F && z < 1.0F && toZ > -1.0F) {
            // The camera is in it.
            return false;
         }

         this.boxes.put(x).put(y).put(z).put(toX).put(toY).put(toZ);
         this.next.add(piece);
      }

      return hidden;
   }

   /** After the solid land is drawn and before its water. */
   void ask(Matrix4f matrix) {
      int slot = this.frame % FRAMES;
      if (this.next.isEmpty() || this.fences[slot] != 0L) {
         return;
      }

      int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
      int corners = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
      boolean culls = GL11.glIsEnabled(GL11.GL_CULL_FACE);
      boolean writes = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
      GL30.glBindVertexArray(this.corners);
      GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, this.vertices[slot]);
      GL15.glBufferData(GL15.GL_ARRAY_BUFFER, this.boxes.flip(), GL15.GL_STREAM_DRAW);
      this.boxes.clear();

      for (int i = 0; i < 2; i++) {
         GL20.glEnableVertexAttribArray(i);
         GL20.glVertexAttribPointer(i, 3, GL11.GL_FLOAT, false, FLOATS * Float.BYTES, i * 3L * Float.BYTES);
         GL33.glVertexAttribDivisor(i, 1);
      }

      GL20.glUseProgram(this.program);
      GL20.glUniformMatrix4fv(this.sight, false, matrix.get(new float[16]));
      GL20.glUniform1i(this.number, this.frame);
      GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, this.seen);
      GL11.glColorMask(false, false, false, false);
      GL11.glDepthMask(false);
      GL11.glDisable(GL11.GL_CULL_FACE);
      GL11.glEnable(GL32.GL_DEPTH_CLAMP);
      GL31.glDrawArraysInstanced(GL11.GL_TRIANGLE_STRIP, 0, 14, this.next.size());
      GL11.glDisable(GL32.GL_DEPTH_CLAMP);
      if (culls) {
         GL11.glEnable(GL11.GL_CULL_FACE);
      }

      GL11.glDepthMask(writes);
      GL11.glColorMask(true, true, true, true);
      ARBShaderImageLoadStore.glMemoryBarrier(ARBShaderImageLoadStore.GL_BUFFER_UPDATE_BARRIER_BIT);
      GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, this.seen);
      GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, this.answers);
      GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, 0L, (long)slot * MOST * Integer.BYTES, (long)this.next.size() * Integer.BYTES);
      this.fences[slot] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
      this.frames[slot] = this.frame;
      this.next = this.asked.set(slot, this.next);
      GL20.glUseProgram(program);
      GL30.glBindVertexArray(corners);
   }

   @Override
   public void close() {
      for (long fence : this.fences) {
         if (fence != 0L) {
            GL32.glDeleteSync(fence);
         }
      }

      GL15.glDeleteBuffers(this.vertices);
      GL15.glDeleteBuffers(this.answers);
      GL15.glDeleteBuffers(this.seen);
      GL30.glDeleteVertexArrays(this.corners);
      GL20.glDeleteProgram(this.program);
      MemoryUtil.memFree(this.boxes);
   }
}
