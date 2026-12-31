package dev.uranium.distant;

import dev.uranium.mixin.UraniumMixinPlugin;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.HugeMushroomBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.PathBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.tags.BlockTags;

/**
 * Stairs, slabs, fences, walls, panes, doors, torches, carpets and the like of far buildings in their real shape, face by face as their model has them. Only on
 * the finest level. Everywhere else, and without this, those that are large enough are whole blocks and the others are left out.
 */
public final class Shapes {
   public static final String NAME = "distant.real_shapes";
   /** The shaders know such faces by the same way that small plants take. */
   public static final boolean ON = UraniumMixinPlugin.states().isOn(NAME) && UraniumMixinPlugin.states().isOn(LandBuildings.NAME) && Sprouts.ON;
   /**
    * Explored land: the highest block of a column that a player has seen gets its shape. A switch of its own, because
    * this one is a repair for everybody, while real shapes for all buildings from the seed are dear. It needs no exact buildings.
    */
   public static final String VISITED_NAME = "distant.visited_shapes";
   public static final boolean VISITED = UraniumMixinPlugin.states().isOn(VISITED_NAME) && Sprouts.ON;
   /** Whether faces of shapes are drawn at all, for buildings from the seed or for explored land. */
   public static final boolean DRAWN = ON || VISITED;
   /** So much of a block may as well be all of it. Paths and farmland have a little less, and beside grass one sees that. */
   private static final double NEARLY_WHOLE = 0.94;
   private static final int SHAPED = 1;
   private static final int SHUT = 2;
   private static final int COVERS = 2;
   private static final Direction[] SIDES = Direction.values();
   /** Bit 0: it has a shape of its own. Bit 1: light doesn't go through. Then one for each side that it closes. */
   private static final Map<BlockState, Integer> KNOWN = new ConcurrentHashMap<>();

   /** How many pixels a block has to be large. Further away it has the simple shape, a whole block or none. 0 for real shapes everywhere on the finest level. */
   private static final double PIXELS = Math.clamp(Double.parseDouble(System.getProperty("uranium.distant.shapes_pixels", "3")), 0.0, 64.0);
   private static volatile Shapes.@org.jspecify.annotations.Nullable Reach reach;

   private Shapes() {
   }

   /** Where the camera is and how many pixels a block one block away has, with the zoom in it. Before land is chosen. */
   public static void look(double x, double z, double height, double pixels) {
      reach = DRAWN && PIXELS > 0.0 ? new Shapes.Reach(x, z, height, pixels / PIXELS) : null;
   }

   /** Whether a piece of the finest level has its real shapes. times: more than 1 to keep what is there a little longer, so that nothing goes back and forth. */
   public static boolean isClose(int minX, int minZ, double times) {
      Shapes.Reach now = reach;
      if (now == null) {
         return true;
      }

      double x = Math.max(0.0, Math.max(minX - now.x, now.x - minX - LandTile.SIZE));
      double z = Math.max(0.0, Math.max(minZ - now.z, now.z - minZ - LandTile.SIZE));
      return x * x + z * z + now.height * now.height < now.blocks * now.blocks * times * times;
   }

   private record Reach(double x, double z, double height, double blocks) {
   }

   private static int look(BlockState block) {
      Integer known = KNOWN.get(block);
      if (known == null) {
         known = find(block);
         KNOWN.put(block, known);
      }

      return known;
   }

   private static int find(BlockState block) {
      if (block.is(Blocks.GLASS)) {
         // It fills its place, but one sees through it.
         return SHAPED;
      }

      boolean isOther = switch (block.getBlock()) {
         case LiquidBlock b -> true;
         case HugeMushroomBlock b -> true;
         case SnowLayerBlock b -> true;
         case CropBlock b -> false;
         case VegetationBlock b -> true;
         case BaseFireBlock b -> true;
         case CactusBlock b -> true;
         // The game doesn't draw these with a model in the chunk. Beds have one since 26.4, chests get a box of their own in the palette.
         case AbstractBannerBlock b -> true;
         case AbstractSkullBlock b -> true;
         case SignBlock b -> true;
         case DecoratedPotBlock b -> true;
         case ShulkerBoxBlock b -> true;
         default -> block.isAir() || block.is(BlockTags.LEAVES) || block.is(BlockTags.LOGS) || Hangings.is(block) || Sprouts.is(block);
      };
      double volume = 0.0;

      if (!isOther) {
         for (var box : block.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
            volume += box.getXsize() * box.getYsize() * box.getZsize();
         }
      }

      if (isOther || volume > NEARLY_WHOLE) {
         return 0;
      }

      int look = SHAPED;
      if (block.canOcclude() && block.useShapeForLightOcclusion()) {
         look |= SHUT;

         for (Direction side : SIDES) {
            look |= Block.isFaceFull(block.getOcclusionShape(), side) ? 1 << COVERS + side.ordinal() : 0;
         }
      }

      return look;
   }

   /** Whether it has a shape of its own here, in a building from the seed. */
   public static boolean is(BlockState block) {
      return ON && look(block) != 0;
   }

   /** Whether its faces are wanted, for a building from the seed or for explored land. */
   public static boolean has(BlockState block) {
      return DRAWN && look(block) != 0;
   }

   /** Whether the highest block of an explored column gets its shape. The kinds come one after the other, each with its tests. */
   public static boolean isVisited(@org.jspecify.annotations.Nullable BlockState block) {
      return VISITED && block != null && isVisitedKind(block) && look(block) != 0;
   }

   static boolean isVisitedKind(BlockState block) {
      return switch (block.getBlock()) {
         case StairBlock b -> true;
         case SlabBlock b -> block.getValue(SlabBlock.TYPE) != SlabType.DOUBLE;
         case TrapDoorBlock b -> true;
         case WallBlock b -> true;
         case FenceBlock b -> true;
         // Panes and bars. Their sides are in the state, as the player saw them.
         case IronBarsBlock b -> true;
         case AbstractBedBlock b -> true;
         case BellBlock b -> true;
         case AbstractChestBlock<?> b -> true;
         case FarmlandBlock b -> true;
         case PathBlock b -> true;
         default -> block.is(Blocks.GLASS);
      };
   }

   /** Whether it is dark behind it, as behind the stairs of a roof. */
   static boolean isShut(BlockState block) {
      return (look(block) & SHUT) != 0;
   }

   /** Whether nothing behind this side of it can be seen. */
   static boolean covers(BlockState block, Direction side) {
      return (look(block) >> COVERS + side.ordinal() & 1) != 0;
   }

   /** One face of a model: its color with a paint, the side of the block it lies on or null, and where it looks. */
   public record Face(int color, @org.jspecify.annotations.Nullable Direction side, Direction towards) {
   }

   /**
    * The highest block of an explored column that has no faces, as a block of a mod without a model: whole again, as it was before, instead of a hole. Before
    * anything is lit, because it closes its cell. Also for the columns around, so that both sides of a border see the same.
    */
   static void keepWhole(LandTile tile, LandBlocks blocks, LandColors colors) {
      if (!VISITED || !blocks.hasShapes) {
         return;
      }

      for (int x = -1; x <= 32; x++) {
         for (int z = -1; z <= 32; z++) {
            int i = LandTile.index(x, z);
            int column = blocks.index(x, z);
            int y = tile.ground[i];
            if (tile.seen[i] && y != LandTile.NONE && blocks.has(blocks.shaped, column, y)) {
               BlockState block = blocks.built(column, y);
               if (block != null && block == tile.top[i] && colors.faces(block, tile.biome[i], tile.blockX(x), tile.blockZ(z)).isEmpty()) {
                  blocks.unshape(column, y);
               }
            }
         }
      }
   }

   static void add(LandTile tile, LandBlocks blocks, LandColors colors, LandQuads.Builder quads) {
      quads.isPlain = tile.isPlain;
      quads.hasShapes = blocks.hasShapes;
      if (!blocks.hasShapes) {
         return;
      }

      int words = blocks.words();

      for (int x = 0; x < 32; x++) {
         for (int z = 0; z < 32; z++) {
            int column = blocks.index(x, z);

            for (int word = 0; word < words; word++) {
               for (long bits = blocks.shaped[column * words + word] & blocks.open[column * words + word]; bits != 0L; bits &= bits - 1L) {
                  add(tile, blocks, colors, quads, x, blocks.minY + word * 64 + Long.numberOfTrailingZeros(bits), z);
               }
            }
         }
      }
   }

   private static void add(LandTile tile, LandBlocks blocks, LandColors colors, LandQuads.Builder quads, int x, int y, int z) {
      int column = blocks.index(x, z);
      BlockState block = blocks.built(column, y);
      if (block == null) {
         return;
      }

      int water = tile.water[LandTile.index(x, z)];
      int shade = y > water ? blocks.shade(column, y) : LandLight.code(Math.max(0, 15 - (water - y)), 0);
      Holder<Biome> biome = tile.biome[LandTile.index(x, z)];

      for (Shapes.Face face : colors.faces(block, biome, tile.blockX(x), tile.blockZ(z))) {
         boolean upright = face.towards.getAxis().isHorizontal();
         // Where the game looks for its dark corners at the foot of the face: in front of it one lower, or below it for a face inside the block.
         int front = face.side != null && upright ? blocks.index(x + face.side.getStepX(), z + face.side.getStepZ()) : column;
         boolean stands = upright && blocks.has(blocks.solid, front, y - 1);
         if (face.side != null) {
            int next = blocks.index(x + face.side.getStepX(), z + face.side.getStepZ());
            int nextY = y + face.side.getStepY();
            if (!blocks.has(blocks.open, next, nextY)) {
               continue;
            }

            BlockState beside = blocks.has(blocks.shaped, next, nextY) ? blocks.built(next, nextY) : null;
            if (beside != null && !Block.shouldRenderFace(block, beside, face.side)) {
               continue;
            }
         }

         // Always packed as a wall of one block. The paint knows where on the block it lies and which way it looks.
         quads.hasHangings = true;
         quads.add(group(face.towards), LandQuads.shape(LandQuads.EAST, x, z, y + 1, y, face.color, stands, shade), y, y + 1);
      }
   }

   public static int group(Direction side) {
      return switch (side) {
         case UP -> LandQuads.UP;
         case DOWN -> LandQuads.DOWN;
         default -> Hangings.group(side);
      };
   }
}
