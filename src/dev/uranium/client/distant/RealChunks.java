package dev.uranium.client.distant;

import dev.uranium.distant.LandView;
import dev.uranium.distant.Sight;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.nio.ByteBuffer;
import java.util.Arrays;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

final class RealChunks {
   static final int SIZE = 128;
   private static final int WHOLE = -1;
   private static final int FRAMES_BETWEEN_CLEANING = 20;
   private static final int MEASURED_PER_FRAME = 16;
   private static final byte UNKNOWN = -128;
   private final int[] drawn = new int[16384];
   private final int[] built = new int[16384];
   private final boolean[] seen = new boolean[16384];
   private final IntArrayList touched = new IntArrayList();
   private final int[] start = new int[16384];
   private final short[] lowest = new short[16384];
   private final short[] highest = new short[16384];
   /** What stamp said when the chunk was measured last. */
   private final long[] measured = new long[16384];
   /** When the chunk was first there, for Soft Changes. 0 if it isn't. */
   private final long[] since = new long[16384];
   private final IntArrayList changing = new IntArrayList();
   private int[] shown = new int[0];
   private int centerX;
   private int centerZ;
   private int radius;
   private int bottom;
   private int untilCleaning;
   private int next;

   RealChunks() {
      Arrays.fill(this.lowest, (short)-128);
   }

   void copy(RealChunks other) {
      System.arraycopy(other.drawn, 0, this.drawn, 0, this.drawn.length);
      System.arraycopy(other.built, 0, this.built, 0, this.built.length);
      this.centerX = other.centerX;
      this.centerZ = other.centerZ;
      this.radius = other.radius;
   }

   boolean isBuilt(long key) {
      return this.covers(key, true, 0) == 2;
   }

   int covers(long key, boolean built, int around) {
      int size = 2 << LandView.level(key);
      int x = LandView.tileX(key) * size;
      int z = LandView.tileZ(key) * size;
      return this.covers(built ? this.built : this.drawn, x - around, z - around, x + size + around, z + size + around);
   }

   private static int index(int x, int z) {
      return (z & 127) * 128 + (x & 127);
   }

   private int chunkX(int index) {
      return this.centerX + ((index & 127) - this.centerX + 64 & 127) - 64;
   }

   private int chunkZ(int index) {
      return this.centerZ + (index / 128 - this.centerZ + 64 & 127) - 64;
   }

   /** For the card: chunks that come softly don't cover all yet. */
   int[] drawn() {
      if (this.changing.isEmpty()) {
         return this.drawn;
      }

      this.shown = this.shown.length == 0 ? new int[16384] : this.shown;
      System.arraycopy(this.drawn, 0, this.shown, 0, this.shown.length);

      for (int i = 0; i < this.changing.size(); i++) {
         int index = this.changing.getInt(i);
         this.shown[index] = this.drawn[index] == -1 ? -2 : this.drawn[index];
      }

      return this.shown;
   }

   boolean isChanging() {
      return !this.changing.isEmpty();
   }

   int[] built() {
      return this.built;
   }

   int reach() {
      return this.radius + 1;
   }

   void write(ByteBuffer data) {
      int[] drawn = this.drawn();

      for (int z = -this.reach(); z <= this.reach(); z++) {
         int row = index(0, this.centerZ + z);
         data.slice(row * 4, 512).order(data.order()).asIntBuffer().put(drawn, row, 128);
         data.slice((16384 + row) * 4, 512).order(data.order()).asIntBuffer().put(this.start, row, 128);
      }

      for (int i = 0; i < this.changing.size(); i++) {
         int index = this.changing.getInt(i);
         data.putInt((16384 + index) * 4, this.start[index] | SoftChanges.chunk(this.since[index]) << 16);
      }
   }

   void update(
      ClientLevel level, @Nullable ViewArea area, ObjectArrayList<RenderSection> visible, Sight sight, Vec3 camera, int centerX, int centerZ, int radius
   ) {
      boolean moved = centerX != this.centerX || centerZ != this.centerZ || radius != this.radius;
      this.centerX = centerX;
      this.centerZ = centerZ;
      this.radius = Math.min(radius, 62);
      this.bottom = level.getMinSectionY();
      if (moved || --this.untilCleaning < 0) {
         this.untilCleaning = 20;
         this.forgetUnloaded(level);
      }

      if (area != null) {
         this.measureSome(level, area);
      }

      for (int i = 0; i < this.touched.size(); i++) {
         int index = this.touched.getInt(i);
         this.drawn[index] = 0;
         this.seen[index] = false;
      }

      this.touched.clear();
      Object[] sections = visible.elements();
      int i = 0;

      for (int count = visible.size(); i < count; i++) {
         RenderSection section = (RenderSection)sections[i];
         if (section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED) {
            long node = section.getSectionNode();
            int index = index(SectionPos.x(node), SectionPos.z(node));
            if (!this.seen[index]) {
               this.seen[index] = true;
               this.touched.add(index);
               this.start[index] = this.start(level, index);
            }

            this.drawn[index] = this.drawn[index] | bit(SectionPos.y(node) - this.bottom - this.start[index]);
         }
      }

      for (int ix = 0; ix < this.touched.size(); ix++) {
         int index = this.touched.getInt(ix);
         this.drawn[index] = this.complete(level, index, sight, camera);
      }
   }

   /** After update: which chunks are so new that the land stays in some of their pixels. For this many hundredths of a second, 0 for none. */
   void soften(int soft) {
      this.changing.clear();
      long now = Util.getMillis();

      for (int ix = 0; ix < this.touched.size(); ix++) {
         int index = this.touched.getInt(ix);
         this.since[index] = this.since[index] == 0L ? now : this.since[index];
         if (now - this.since[index] < soft * 10L) {
            this.changing.add(index);
         }
      }
   }

   private static int bit(int section) {
      return section >= 0 && section <= 31 ? 1 << section : 0;
   }

   // The section that the first bit stands for. In high worlds the 32 bits end at the highest ground of the chunk.
   private int start(ClientLevel level, int index) {
      if (level.getSectionsCount() <= 32) {
         return 0;
      }

      if (this.lowest[index] == -128) {
         int x = this.chunkX(index);
         int z = this.chunkZ(index);
         LevelChunk chunk = chunk(level, x, z);
         if (chunk == null) {
            return 0;
         }

         this.measure(level, chunk, x, z);
      }

      return Math.max(0, this.highest[index] - 31);
   }

   private static @Nullable LevelChunk chunk(ClientLevel level, int x, int z) {
      return level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
   }

   private int complete(ClientLevel level, int index, Sight sight, Vec3 camera) {
      int drawn = this.drawn[index];
      int lowest = this.lowest[index];
      int x = this.chunkX(index);
      int z = this.chunkZ(index);
      LevelChunk chunk = lowest == -128 ? null : chunk(level, x, z);
      if (chunk == null) {
         return drawn;
      }

      int start = this.start[index];
      boolean whole = lowest >= start;

      for (int section = lowest; section <= this.highest[index] && whole; section++) {
         whole = (drawn & bit(section - start)) != 0 || chunk.getSection(section).hasOnlyAir() || !this.canBeSeen(x, section, z, sight, camera);
      }

      if (whole) {
         return -1;
      }

      for (int section = start; section < Math.min(start + 32, chunk.getSectionsCount()); section++) {
         drawn |= chunk.getSection(section).hasOnlyAir() ? bit(section - start) : 0;
      }

      return drawn == -1 ? -2 : drawn;
   }

   private boolean canBeSeen(int x, int section, int z, Sight sight, Vec3 camera) {
      double fromX = (x << 4) - camera.x;
      double fromY = (section + this.bottom << 4) - camera.y;
      double fromZ = (z << 4) - camera.z;
      return sight.canSee(fromX, fromY, fromZ, fromX + 16.0, fromY + 16.0, fromZ + 16.0);
   }

   private void measureSome(ClientLevel level, ViewArea area) {
      int side = 2 * this.reach() + 1;

      for (int i = 0; i < 16; i++) {
         this.next = (this.next + 1) % (side * side);
         int x = this.centerX - this.reach() + this.next % side;
         int z = this.centerZ - this.reach() + this.next / side;
         LevelChunk chunk = chunk(level, x, z);
         if (chunk != null) {
            int index = index(x, z);
            long stamp = stamp(level, x, z);
            if (stamp == 0L || stamp != this.measured[index] || this.lowest[index] == -128) {
               this.measure(level, chunk, x, z);
               this.measured[index] = stamp;
            }

            this.built[index] = this.isBuilt(area, chunk, x, z) ? -1 : 0;
            if (this.built[index] != 0 && this.since[index] == 0L) {
               this.since[index] = Util.getMillis();
            }
         }
      }
   }

   /** Another number as soon as measuring could say something else: after a change in this chunk or one of the four beside it. 0 if nobody knows. */
   private static long stamp(ClientLevel level, int x, int z) {
      // Also every 16 seconds, in case another mod writes blocks past the game. Not all chunks in the same frame.
      long all = Util.getMillis() + index(x, z) >> 14;

      for (int i = 0; i < 5; i++) {
         LevelChunk chunk = chunk(level, x + (i == 1 ? 1 : i == 2 ? -1 : 0), z + (i == 3 ? 1 : i == 4 ? -1 : 0));
         long one = chunk == null ? -1L : chunk instanceof ChunkStamp stamped ? stamped.uranium$stamp() : 0L;
         if (one == 0L) {
            return 0L;
         }

         all = all * 0x9E3779B97F4A7C15L + one;
      }

      return all;
   }

   private void measure(ClientLevel level, LevelChunk chunk, int x, int z) {
      int lowest = Integer.MAX_VALUE;
      int highest = Integer.MIN_VALUE;
      // Below a ceiling like that of the Nether nobody looks down from above.
      int sea = level.dimensionType().hasCeiling() ? level.getMaxY() : level.getSeaLevel();
      int air = lowestAir(chunk, sea);

      for (int i = 0; i < 256; i++) {
         int height = chunk.getHeight(Types.WORLD_SURFACE, i & 15, i >> 4);
         lowest = Math.min(lowest, bed(chunk, i & 15, i >> 4, height, air));
         highest = Math.max(highest, height);
      }

      lowest = Math.min(lowest, edge(chunk(level, x - 1, z), 15, 0, 0, 1, sea));
      lowest = Math.min(lowest, edge(chunk(level, x + 1, z), 0, 0, 0, 1, sea));
      lowest = Math.min(lowest, edge(chunk(level, x, z - 1), 0, 15, 1, 0, sea));
      lowest = Math.min(lowest, edge(chunk(level, x, z + 1), 0, 0, 1, 0, sea));
      int most = chunk.getSectionsCount() - 1;
      int index = index(x, z);
      this.lowest[index] = (short)Math.clamp(SectionPos.blockToSectionCoord(lowest) - this.bottom, 0, most);
      this.highest[index] = (short)Math.clamp(SectionPos.blockToSectionCoord(highest) - this.bottom, this.lowest[index], most);
   }

   /** The lowest bed of the 16 blocks from x, z in the direction stepX, stepZ. */
   private static int edge(@Nullable LevelChunk chunk, int x, int z, int stepX, int stepZ, int sea) {
      int lowest = Integer.MAX_VALUE;
      if (chunk != null) {
         int air = lowestAir(chunk, sea);

         for (int i = 0; i < 16; i++, x += stepX, z += stepZ) {
            lowest = Math.min(lowest, bed(chunk, x, z, chunk.getHeight(Types.WORLD_SURFACE, x, z), air));
         }
      }

      return lowest;
   }

   // Through water and ice one sees the ground below. The game leaves out sections that are too far below the camera, so the surface alone says nothing
   // about them. This is some block in the section of the ground.
   private static int bed(LevelChunk chunk, int x, int z, int height) {
      if (height < chunk.getMinY() || !chunk.getSection(chunk.getSectionIndex(height)).hasFluid()) {
         return height;
      }

      if (!isWet(chunk, x, height, z) && !(block(chunk, x, height, z).getBlock() instanceof HalfTransparentBlock && isWet(chunk, x, height - 1, z))) {
         return height;
      }

      int y = height & -16;

      while (y > chunk.getMinY() && isWet(chunk, x, y, z)) {
         y -= 16;
      }

      return y;
   }

   /** The height at which the lowest section of nothing but air above the sea begins. */
   private static int lowestAir(LevelChunk chunk, int sea) {
      for (int section = Math.max(0, chunk.getSectionIndex(sea) + 1); section < chunk.getSectionsCount(); section++) {
         if (chunk.getSection(section).hasOnlyAir()) {
            return chunk.getMinY() + section * 16;
         }
      }

      return Integer.MAX_VALUE;
   }

   /** Below an island one sees the land or water it hangs over, too, and the game can leave out those sections while it draws the island. */
   private static int bed(LevelChunk chunk, int x, int z, int height, int air) {
      int bed = bed(chunk, x, z, height);
      if (height < air) {
         return bed;
      }

      int y = air - 1;

      while (y >= chunk.getMinY() && block(chunk, x, y, z).isAir()) {
         y--;
      }

      return y < chunk.getMinY() ? bed : Math.min(bed, bed(chunk, x, z, y));
   }

   private static BlockState block(LevelChunk chunk, int x, int y, int z) {
      return chunk.getSection(chunk.getSectionIndex(y)).getBlockState(x, y & 15, z);
   }

   private static boolean isWet(LevelChunk chunk, int x, int y, int z) {
      if (y < chunk.getMinY()) {
         return false;
      }

      FluidState fluid = block(chunk, x, y, z).getFluidState();
      return !fluid.isEmpty() && !(fluid.getType() instanceof LavaFluid);
   }

   private boolean isBuilt(ViewArea area, LevelChunk chunk, int x, int z) {
      int index = index(x, z);

      for (int section = this.lowest[index]; section <= this.highest[index]; section++) {
         if (!chunk.getSection(section).hasOnlyAir()) {
            RenderSection there = area.getRenderSectionAt(new BlockPos(x << 4, section + this.bottom << 4, z << 4));
            if (there == null || there.getSectionMesh() == CompiledSectionMesh.UNCOMPILED) {
               return false;
            }
         }
      }

      return true;
   }

   /** What isDrawn asks for, to keep it for some frames. */
   void copyDrawn(RealChunks other) {
      this.copy(other);
      this.bottom = other.bottom;
      System.arraycopy(other.start, 0, this.start, 0, this.start.length);
   }

   /** Whether the game itself drew the section around this place, so that far land leaves it out. */
   boolean isDrawn(double x, double y, double z) {
      int chunkX = SectionPos.blockToSectionCoord(x);
      int chunkZ = SectionPos.blockToSectionCoord(z);
      if (Math.max(Math.abs(chunkX - this.centerX), Math.abs(chunkZ - this.centerZ)) > this.reach()) {
         return false;
      }

      int index = index(chunkX, chunkZ);
      return (this.drawn[index] & bit(SectionPos.blockToSectionCoord(y) - this.bottom - this.start[index])) != 0;
   }

   String explain(int x, int z) {
      int index = index(x, z);
      return "sections drawn "
         + Integer.toBinaryString(this.drawn[index])
         + ", surface from "
         + this.lowest[index]
         + " to "
         + this.highest[index]
         + ", "
         + (this.built[index] == -1 ? "built" : "not built");
   }

   private void forgetUnloaded(ClientLevel level) {
      for (int z = -64; z < 64; z++) {
         for (int x = -64; x < 64; x++) {
            int index = index(this.centerX + x, this.centerZ + z);
            if (this.lowest[index] != -128 && (Math.max(Math.abs(x), Math.abs(z)) > this.reach() || chunk(level, this.centerX + x, this.centerZ + z) == null)) {
               this.lowest[index] = -128;
               this.built[index] = 0;
               this.since[index] = 0L;
            }
         }
      }
   }

   int covers(int[] sections, int fromX, int fromZ, int toX, int toZ) {
      int reach = this.reach();
      boolean inside = fromX >= this.centerX - reach && fromZ >= this.centerZ - reach && toX <= this.centerX + reach + 1 && toZ <= this.centerZ + reach + 1;
      boolean some = false;
      boolean all = inside;

      for (int z = Math.max(fromZ, this.centerZ - reach); z < Math.min(toZ, this.centerZ + reach + 1); z++) {
         for (int x = Math.max(fromX, this.centerX - reach); x < Math.min(toX, this.centerX + reach + 1); x++) {
            int here = sections[index(x, z)];
            some |= here != 0;
            all &= here == -1;
            if (some && !all) {
               return 1;
            }
         }
      }

      return some ? (all ? 2 : 1) : 0;
   }
}
