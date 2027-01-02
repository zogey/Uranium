package dev.uranium.distant;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import org.jspecify.annotations.Nullable;

final class SurfaceReader {
   private static final int LEAST = 4;
   private final ChunkAccess chunk;
   private final int sea;
   /** Whether chorus plants are kept, see KnownLand. Otherwise they are looked through. */
   private final boolean chorus;
   private final byte[] full;
   private @Nullable BlockState rock;
   /** Of the column being read: the lowest block of its trunk, and of all plants without air in between. */
   private int trunkEnd;
   private int plantsEnd;
   /** The lowest logs so far that have air between them and the crown. */
   private @Nullable BlockState foot;
   private int footTop;
   private int footEnd;
   private final Surface out = new Surface(16);
   /** All stretches of air that hollow has come across in this column. */
   private final List<Gaps.Gap> found = new ArrayList<>();

   private SurfaceReader(ChunkAccess chunk, int sea, boolean chorus) {
      this.chunk = chunk;
      this.sea = sea;
      this.chorus = chorus;
      this.full = new byte[chunk.getSectionsCount()];
   }

   static Surface read(ChunkAccess chunk, int sea) {
      return read(chunk, sea, false);
   }

   static Surface read(ChunkAccess chunk, int sea, boolean chorus) {
      SurfaceReader reader = new SurfaceReader(chunk, sea, chorus);

      for (int x = 0; x < 16; x++) {
         for (int z = 0; z < 16; z++) {
            reader.column(x, z);
         }
      }

      if (Islands.on && reader.isOpenBelow()) {
         reader.islands();
         // Islands has all of them.
         reader.out.gaps = null;
      }

      if (reader.out.gaps != null) {
         reader.out.gaps.shorten();
      }

      reader.out.lamps = Lamps.of(chunk, reader.out);
      reader.shorten();
      return reader.out;
   }

   /** So much can be built here that it would be too much for the file. First rooms below a flat roof are solid again, then all below one, and only then every column. */
   private void shorten() {
      Middle middle = this.out.middle;

      for (int step = 0; step < 2 && middle != null && middle.count() > Middle.MOST_IN_CHUNK; step++) {
         for (int i = 0; i < 256; i++) {
            if (middle.has(i) && Footing.isWhole(this.out.top[i]) && (step == 1 || Arrays.stream(middle.column(i)).allMatch(block -> block != null && block.isAir()))) {
               middle.clear(i);
            }
         }
      }

      if (middle != null && middle.count() > Middle.MOST_IN_CHUNK) {
         this.out.middle = null;

         for (int i = 0; i < 256; i++) {
            if (middle.has(i) && this.out.ground[i] - this.out.footing.y[i] > Footing.CRUST) {
               // Without Middle a roof of stairs would be a stack of them down to there.
               this.out.footing.clear(i);
            }
         }
      }
   }

   /** Worlds with a floor have a block at the bottom of every column. */
   private boolean isOpenBelow() {
      LevelChunkSection lowest = this.chunk.getSection(0);
      if (lowest.hasOnlyAir()) {
         return true;
      }

      if (!lowest.getStates().maybeHas(BlockState::isAir)) {
         return false;
      }

      for (int i = 0; i < 256; i++) {
         if (lowest.getBlockState(i >> 4, 0, i & 15).isAir()) {
            return true;
         }
      }

      return false;
   }

   private void islands() {
      Islands islands = this.out.islands = new Islands(256);
      int minY = this.chunk.getMinY();

      for (int i = 0; i < 256; i++) {
         int top = LandTile.NONE;
         BlockState block = null;
         int water = LandTile.NONE;
         BlockState wet = null;

         for (int y = this.out.ground[i]; y >= minY; y--) {
            LevelChunkSection section = this.chunk.getSection(this.chunk.getSectionIndex(y));
            boolean empty = section.hasOnlyAir();
            BlockState here = empty ? null : section.getBlockState(i >> 4, y & 15, i & 15);
            boolean solid = here != null && isGround(here) && !isPlant(here) && !here.is(Blocks.ICE) && !here.is(Blocks.FROSTED_ICE);
            if (solid && top == LandTile.NONE) {
               boolean first = !islands.has(i);
               top = (first || water == LandTile.NONE ? y : water) + 1;
               block = first ? null : (water == LandTile.NONE ? here : wet);
            } else if (!solid && top != LandTile.NONE) {
               islands.add(i, top, y + 1, block);
               top = LandTile.NONE;
               water = LandTile.NONE;
            }

            if (!solid && water == LandTile.NONE && here != null && !here.getFluidState().isEmpty()) {
               water = y;
               wet = here.getFluidState().createLegacyBlock();
            }

            if (empty) {
               y &= -16;
            }
         }

         if (top != LandTile.NONE) {
            islands.add(i, top, minY, block);
         }
      }
   }

   private void column(int x, int z) {
      Surface out = this.out;
      int i = out.index(x, z);
      int bottom = this.chunk.getMinY();
      int highest = this.chunk.getHeight(Types.WORLD_SURFACE, x, z);
      boolean snow = false;
      boolean snowyCrown = false;
      this.found.clear();
      // Water or ice may have air below it, like a waterfall or a bridge of ice: where it ends, and the next water or ice below that.
      int end = LandTile.NONE;
      int lower = LandTile.NONE;
      int lowerEnd = LandTile.NONE;
      BlockState lowerWet = null;

      for (int y = highest; y >= bottom; y--) {
         LevelChunkSection section = this.chunk.getSection(this.chunk.getSectionIndex(y));
         if (section.hasOnlyAir()) {
            y &= -16;
         } else {
            BlockState block = section.getBlockState(x, y & 15, z);
            if (!block.isAir()) {
               if (isPlant(block)) {
                  if (LandPlants.isChorus(block)) {
                     if (this.chorus && out.water[i] == -32768) {
                        this.chorus(i, y, block);
                     }
                  } else if (out.water[i] == -32768 && this.plant(i, y, block)) {
                     snowyCrown = snow;
                     snow = false;
                  }
               } else if (block.is(Blocks.SNOW)) {
                  snow = true;
               } else if (block.is(Blocks.ICE) || block.is(Blocks.FROSTED_ICE) || !block.getFluidState().isEmpty() && !isGround(block)) {
                  boolean isIce = block.is(Blocks.ICE) || block.is(Blocks.FROSTED_ICE);
                  if (out.water[i] == -32768) {
                     out.water[i] = (short)y;
                     out.wet[i] = !(block.getBlock() instanceof LiquidBlock) && !block.getFluidState().isEmpty()
                        ? block.getFluidState().createLegacyBlock()
                        : block;
                     end = y;
                  } else if (lower == LandTile.NONE && y == end - 1) {
                     end = y;
                  } else if (lower != LandTile.NONE && y == lowerEnd - 1) {
                     lowerEnd = y;
                  } else if (lower == LandTile.NONE || isIce(lowerWet) && lowerEnd - y > end - lower) {
                     // The larger stretch of air is the one that counts, so ice with more air below it than above it belongs to what is on top.
                     end = lower == LandTile.NONE ? end : lowerEnd;
                     lower = y;
                     lowerEnd = y;
                     lowerWet = isIce ? block : block.getFluidState().createLegacyBlock();
                  }
               } else if (isGround(block)) {
                  out.ground[i] = (short)y;
                  out.top[i] = block;
                  out.deep[i] = this.below(x, y - 5, z, block);
                  if (isIce(lowerWet) && lowerEnd - y > end - lower) {
                     end = lowerEnd;
                     lower = LandTile.NONE;
                     lowerWet = null;
                  }

                  int gap = end == LandTile.NONE ? 0 : end - 1 - Math.max(y, lower);
                  if (gap > 0 && y > this.sea + 4) {
                     // A column keeps one stretch of air. Below the ice at the edge of a floating island that is the one under the island, or it would stand on a pillar.
                     this.hollow(i, x, z);
                  }

                  if (gap > 0 && (out.hollows == null || !out.hollows.has(i) || out.hollows.roof[i] - 1 - Math.max(out.hollows.surface(i), bottom - 1) <= gap)) {
                     this.bridge(i, end, y, block, lower, lowerWet);
                     // shortcut: a column below water or ice in the air keeps one stretch.
                     this.found.clear();
                  } else {
                     this.footing(i, x, y, z, block);
                  }

                  break;
               } else if (isUnseen(block)) {
                  // The snow lay on the barrier, not on the land below it.
                  snow = false;
               }
            }
         }
      }

      int surface = Math.max(out.ground[i], out.water[i]);
      if (this.foot != null && this.footEnd <= surface + 1 && !LandPlants.isStem(out.leaves[i])) {
         int above = out.trunk[i] == null ? out.under[i] : this.trunkEnd;
         // The trunk of a cherry or a large oak can end a little below the leaves of its branches. A log that lies under a tree is no trunk.
         if (this.footTop - this.footEnd >= above - this.footTop - 1) {
            out.trunk[i] = this.foot;
            this.trunkEnd = this.footEnd;
         }
      }

      this.foot = null;
      if (out.trunk[i] != null) {
         if (this.trunkEnd > surface + 1) {
            out.endTrunk(i, this.trunkEnd);
         } else {
            // One that lies on its side is a branch, see Surface.trunkEnd.
            out.trunk[i] = LandPlants.upright(out.trunk[i]);
         }
      }

      if (out.ground[i] > this.sea + 4 && (out.hollows == null || !out.hollows.has(i))) {
         this.hollow(i, x, z);
      }

      if (!this.found.isEmpty()) {
         this.further(i, x, z);
      }

      out.biome[i] = this.chunk.getBiome(x, Math.max(surface, bottom), z);
      out.flags[i] = (byte)(1 | (snow ? 2 : 0) | (snowyCrown ? 4 : 0) | (LandPlants.isChorus(out.leaves[i]) ? Surface.CHORUS : 0));
   }

   /**
    * Ice or water with air below it: the same as an overhang, only that the upper part is nothing but that. Its ground is said to end right below it, where the
    * air begins, so files need nothing new for it and older versions read it as well.
    */
   private void bridge(int i, int end, int ground, BlockState top, int lower, @Nullable BlockState wet) {
      this.add(i, end, ground, top, lower, wet);
      this.out.ground[i] = (short)(end - 1);
      this.out.deep[i] = this.out.wet[i];
   }

   /**
    * The ground below a block that isn't land itself. Only looked for where the highest one alone would show something else. A wall goes on below its windows, so
    * the footing is the first whole block below the lowest opening.
    */
   private void footing(int i, int x, int top, int z, BlockState highest) {
      if (Footing.isLand(highest) && !isCobble(highest)) {
         return;
      }

      int foot = LandTile.NONE;
      BlockState ground = null;
      boolean open = true;

      for (int y = top - 1; y >= Math.max(this.chunk.getMinY(), top - Footing.REACH); y--) {
         BlockState block = this.chunk.getSection(this.chunk.getSectionIndex(y)).getBlockState(x, y & 15, z);
         if (!block.getFluidState().isEmpty()) {
            break;
         }

         boolean whole = isGround(block) && Footing.isWhole(block);
         if (whole && open) {
            foot = y;
            ground = block;
         }

         open = !whole;
         if (whole && Footing.isLand(block) && !isCobble(block)) {
            // Caves below the house are none of its rooms.
            break;
         }
      }

      if (ground != null && (foot < top - 1 || ground != highest)) {
         this.out.footing().set(i, foot, ground);
         if (Middle.on) {
            this.middle(i, x, top, z, foot, highest);
         }

         if (top - foot <= Footing.CRUST) {
            // The deep block is counted from the ground, not from what stands on it.
            this.out.deep[i] = this.below(x, foot - 5, z, ground);
         }
      }
   }

   /** Every block between the footing and the highest one that isn't the highest one, air too. */
   private void middle(int i, int x, int top, int z, int footing, BlockState highest) {
      BlockState[] column = new BlockState[top - footing - 1];

      for (int depth = 1; depth <= column.length; depth++) {
         int y = top - depth;
         BlockState block = this.chunk.getSection(this.chunk.getSectionIndex(y)).getBlockState(x, y & 15, z);
         // An older version would show a barrier.
         column[depth - 1] = block == highest ? null : isUnseen(block) ? Blocks.AIR.defaultBlockState() : block;
      }

      this.out.middle().set(i, column);
   }

   private static boolean isIce(@Nullable BlockState block) {
      return block != null && (block.is(Blocks.ICE) || block.is(Blocks.FROSTED_ICE));
   }

   /** What hollow has found besides the stretch it chose, as far as the sky shines into it. */
   private void further(int i, int x, int z) {
      Hollows hollows = this.out.hollows;
      int chosen = hollows != null && hollows.has(i) ? hollows.roof[i] : LandTile.NONE;
      this.found.removeIf(gap -> gap.roof() == chosen || !this.isLit(x, z, gap));
      if (!this.found.isEmpty()) {
         this.out.gaps().set(i, Gaps.array(this.found));
      }
   }

   private boolean isLit(int x, int z, Gaps.Gap gap) {
      if (!(this.chunk instanceof LevelChunk real)) {
         return true;
      }

      BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos(this.chunk.getPos().getMinBlockX() + x, 0, this.chunk.getPos().getMinBlockZ() + z);

      for (int y = gap.roof() - 1; y > Math.max(gap.surface(), this.chunk.getMinY() - 1); y--) {
         if (real.getLevel().getBrightness(LightLayer.SKY, at.setY(y)) > 0) {
            return true;
         }
      }

      return false;
   }

   private void find(int roof, int ground, @Nullable BlockState top, int water, @Nullable BlockState wet) {
      if (Gaps.on && roof - 1 - Math.max(ground, water) > 0) {
         this.found.add(new Gaps.Gap((short)roof, (short)ground, (short)water, top, wet));
      }
   }

   private void hollow(int i, int x, int z) {
      int bottom = this.chunk.getMinY();
      int most = 3;
      int air = -32768;
      int water = -32768;
      BlockState wet = null;
      LevelChunkSection section = null;
      boolean hasAir = false;

      for (int y = this.out.ground[i] - 1; y >= bottom; y--) {
         if (section == null || (y & 15) == 15) {
            int index = this.chunk.getSectionIndex(y);
            section = this.chunk.getSection(index);
            if (this.full[index] == 0) {
               this.full[index] = (byte)(!section.hasOnlyAir() && !section.getStates().maybeHas(blockx -> !isGround(blockx)) ? 1 : 2);
            }

            hasAir = this.full[index] == 2;
         }

         if (air == -32768) {
            if (y < this.sea) {
               return;
            }

            if (!hasAir) {
               y &= -16;
               continue;
            }
         } else if (section.hasOnlyAir() && !isIce(wet)) {
            y &= -16;
            continue;
         }

         BlockState block = section.getBlockState(x, y & 15, z);
         if (isIce(wet) && block.isAir()) {
            // The floor of a cave in a floating island, not the surface of water: the air goes on below it.
            this.find(air + 1, water, wet, -32768, null);
            if (air - water > most) {
               most = air - water;
               this.add(i, air + 1, water, wet, -32768, null);
            }

            air = y;
            water = -32768;
            wet = null;
         }

         boolean solid = block == this.rock || isGround(block) && !isPlant(block) && !block.is(Blocks.ICE) && !block.is(Blocks.FROSTED_ICE);
         this.rock = solid ? block : this.rock;
         boolean fluid = !solid && (block.is(Blocks.ICE) || block.is(Blocks.FROSTED_ICE) || !block.getFluidState().isEmpty());
         if (air == -32768) {
            air = !solid && !fluid ? y : -32768;
         } else {
            if (fluid && water == -32768) {
               water = y;
               wet = !(block.getBlock() instanceof LiquidBlock) && !block.getFluidState().isEmpty() ? block.getFluidState().createLegacyBlock() : block;
            }

            if (solid) {
               this.find(air + 1, y, block, water, wet);
               int height = air - Math.max(Math.max(y, water), this.sea - 1);
               if (height > most) {
                  most = height;
                  this.add(i, air + 1, y, block, water, wet);
               }

               air = -32768;
               water = -32768;
               wet = null;
            }
         }
      }

      if (air != -32768) {
         this.find(air + 1, -32768, null, water, wet);
         this.add(i, air + 1, -32768, null, water, wet);
      }
   }

   private void add(int i, int roof, int ground, @Nullable BlockState top, int water, @Nullable BlockState wet) {
      Hollows hollows = this.out.hollows();
      hollows.roof[i] = (short)roof;
      hollows.ground[i] = (short)ground;
      hollows.top[i] = top;
      hollows.water[i] = (short)water;
      hollows.wet[i] = wet;
   }

   /** A stem or branch, down to where there is air below it. It has no trunk: that would be a post down to the ground below the end of every branch. */
   private void chorus(int i, int y, BlockState block) {
      Surface out = this.out;
      if (out.cover[i] == 0.0F) {
         this.plant(i, y, block);
      } else if (y == out.under[i] - 1 && LandPlants.isChorus(out.leaves[i])) {
         out.under[i] = (short)y;
         // Most of it is stem, whatever is at its upper end.
         out.leaves[i] = LandPlants.isStem(block) ? block : out.leaves[i];
      }
   }

   private boolean plant(int i, int y, BlockState block) {
      Surface out = this.out;
      boolean log = LandPlants.isStem(block);
      if (out.cover[i] == 0.0F) {
         out.cover[i] = 1.0F;
         out.crown[i] = (short)y;
         out.under[i] = (short)y;
         out.leaves[i] = block;
         return true;
      }

      if (out.trunk[i] == null) {
         if (y == out.under[i] - 1) {
            if (log == LandPlants.isStem(out.leaves[i])) {
               out.under[i] = (short)y;
            } else {
               out.trunk[i] = block;
               this.trunkEnd = y;
               this.plantsEnd = y;
            }
         }
      } else if (y == this.plantsEnd - 1) {
         // Leaves around a trunk don't end it, but those below a branch aren't a part of it.
         this.plantsEnd = y;
         if (log || !LandPlants.isStem(out.trunk[i])) {
            this.trunkEnd = y;
         }

         return false;
      }

      if (log && y < out.under[i] - 1 && (out.trunk[i] == null || y < this.plantsEnd)) {
         if (this.foot == null || y != this.footEnd - 1) {
            this.foot = block;
            this.footTop = y;
         }

         this.footEnd = y;
      }

      return false;
   }

   private BlockState below(int x, int y, int z, BlockState top) {
      if (y < this.chunk.getMinY()) {
         return top;
      }

      // Above a cave or below an overhang there is air. A wall of far land goes on there, with the lowest block that is left.
      for (int up = 0; up < 5; up++) {
         BlockState block = this.chunk.getSection(this.chunk.getSectionIndex(y + up)).getBlockState(x, y + up & 15, z);
         if (isGround(block)) {
            return LandMesher.earth(block);
         }
      }

      return LandMesher.earth(top);
   }

   static boolean isPlant(BlockState block) {
      return block.is(BlockTags.LEAVES)
         || LandPlants.isStem(block)
         || LandPlants.isFlower(block)
         || block.is(Blocks.RED_MUSHROOM_BLOCK)
         || block.is(Blocks.BROWN_MUSHROOM_BLOCK)
         || block.is(Blocks.MUSHROOM_STEM);
   }

   /** Stone as far as the land goes, but nearly always built by somebody. */
   private static boolean isCobble(BlockState block) {
      return block.is(Blocks.COBBLESTONE) || block.is(Blocks.MOSSY_COBBLESTONE);
   }

   /** Powder snow too: one sinks into it, but it looks like any other ground. */
   static boolean isGround(BlockState block) {
      return (Types.OCEAN_FLOOR.isOpaque().test(block) || block.is(Blocks.POWDER_SNOW)) && !isUnseen(block);
   }

   /** Barriers, and what mods make like them. Moving pistons and the End portal have no model either, but a picture of their own. */
   static boolean isUnseen(BlockState block) {
      return block.getRenderShape() == RenderShape.INVISIBLE && !block.hasBlockEntity();
   }
}
