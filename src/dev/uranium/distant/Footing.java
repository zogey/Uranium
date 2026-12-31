package dev.uranium.distant;

import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Explored land knows the highest block of a column and one five blocks further down. What lies between them is the same as the highest one or its earth, which
 * is right for land, but a stair, a chest or a path on a ledge became a pillar of four of them. So this has the ground below such blocks: where it begins and
 * what it is. Columns that are nothing but land don't have any.
 */
final class Footing {
   /** So far down it is looked for. A cage in the End is three blocks high. */
   static final int REACH = 8;
   /** Further down than this many blocks a wall shows the deep block. */
   static final int CRUST = 4;
   /** What land is made of, besides what the game has a list for. */
   private static final Set<Block> LAND = Set.of(
      Blocks.CLAY, Blocks.GRAVEL, Blocks.END_STONE, Blocks.SANDSTONE, Blocks.RED_SANDSTONE, Blocks.MAGMA_BLOCK, Blocks.BEDROCK, Blocks.OBSIDIAN, Blocks.SOUL_SAND, Blocks.SOUL_SOIL
   );
   /** The highest block of the ground, or NONE. */
   final short[] y;
   final @Nullable BlockState[] block;

   Footing(int columns) {
      this.y = new short[columns];
      this.block = new BlockState[columns];
   }

   boolean has(int i) {
      return this.block[i] != null;
   }

   void clear(int i) {
      this.y[i] = 0;
      this.block[i] = null;
   }

   void set(int i, int y, BlockState block) {
      this.y[i] = (short)y;
      this.block[i] = block;
   }

   static boolean isSame(@Nullable Footing one, int i, @Nullable Footing other, int j) {
      boolean here = one != null && one.has(i);
      boolean there = other != null && other.has(j);
      return here && there ? one.y[i] == other.y[j] && one.block[i] == other.block[j] : here == there;
   }

   static boolean isLand(BlockState block) {
      return LandMesher.under(block) != null
         || block.is(BlockTags.SCULK_REPLACEABLE)
         || block.is(BlockTags.DIRT)
         || block.is(BlockTags.MUD)
         || block.is(BlockTags.SNOW)
         || block.is(BlockTags.ICE)
         || Rocks.isRock(block)
         || LAND.contains(block.getBlock());
   }

   /** Whether it fills its place, so that it may be what something stands on. Not glass: one sees what is below it. */
   static boolean isWhole(BlockState block) {
      return isLand(block) || !block.is(Blocks.GLASS) && Block.isShapeFullBlock(block.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
   }

   /**
    * What this column shows at this height, from its highest block down to the deep one. Null where it has no footing that says so. Known: what is between them
    * is known block for block (Middle), so that the footing counts however deep it is.
    */
   @Nullable BlockState at(int i, int top, int y, @Nullable BlockState highest, @Nullable BlockState deep, boolean known) {
      if (!this.reaches(i, top, known)) {
         return null;
      }

      int below = this.y[i] - y;
      return below < 0 ? highest : (below == 0 ? this.block[i] : (below < CRUST ? LandMesher.earth(this.block[i]) : deep));
   }

   /** With more air than that below it, it is a roof. */
   boolean reaches(int i, int top) {
      return this.reaches(i, top, false);
   }

   boolean reaches(int i, int top, boolean known) {
      return this.has(i) && this.y[i] < top && (known || top - this.y[i] <= CRUST);
   }
}
