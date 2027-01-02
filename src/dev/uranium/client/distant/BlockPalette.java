package dev.uranium.client.distant;

import com.mojang.blaze3d.platform.NativeImage;
import dev.uranium.Uranium;
import dev.uranium.client.mesh.FabricBlocks;
import dev.uranium.distant.BlendedColors;
import dev.uranium.distant.Hangings;
import dev.uranium.distant.LandBuildings;
import dev.uranium.distant.LandColors;
import dev.uranium.distant.LandMesher;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.Shapes;
import dev.uranium.distant.Sprouts;
import dev.uranium.distant.Tufts;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.FluidModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.AbstractChestBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects.GrassColorModifier;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

final class BlockPalette {
   private static final BlockPos PROBE_POS_2 = new BlockPos(137, 64, 293);
   /** By the numbers of LandQuads. The top has a paint of its own for every block. */
   private static final Direction[] SIDES = new Direction[]{Direction.NORTH, Direction.WEST, null, Direction.EAST, Direction.SOUTH, Direction.DOWN};
   private static final float SHADE = 0.4F;
   static final float AMBIENT = 0.039215688F;
   private static final float[] WATER_LIGHT = new float[16];
   // Up to 4 of 255 is 0 in the 5 bits that a rectangle has for it. Black blocks have up to 25 on maps.
   private static final int BLACK = 4;
   private static final int NOT_BLACK = 32;
   /** With more than this much of it empty, a picture is one of leaves and the like. */
   private static final float HOLES = 0.02F;
   /** So much of the side of a block one face has to fill to stand for it. Less is a bar, a post or a pane. A cake has 0.44. */
   private static final float LEAST_SIDE = 0.4F;
   private final Map<BlockState, BlockPalette.Block> blocks = new ConcurrentHashMap<>();
   private final Map<BlockState, CompletableFuture<BlockPalette.Block>> pending = new ConcurrentHashMap<>();
   private final Set<Thread> asking = ConcurrentHashMap.newKeySet();
   private final Map<Biome, Integer> tufts = new ConcurrentHashMap<>();
   private final LandPaints paints;
   private volatile boolean closed;
   // Blocks whose picture came out black although maps show them in a color, by the number of their paint. Nearly always empty.
   private final Map<Integer, BlockState> mended = new ConcurrentHashMap<>();
   // Blocks without a picture that the log already names, in this game and not only in this world.
   private static final java.util.Set<net.minecraft.world.level.block.Block> TOLD = ConcurrentHashMap.newKeySet();

   BlockPalette(LandPaints paints) {
      this.paints = paints;
   }

   void warmCommon() {
      BlockState[] common = new BlockState[]{
         // First, because what lies below grass has to have a small number.
         Blocks.DIRT.defaultBlockState(),
         Blocks.GRASS_BLOCK.defaultBlockState(),
         Blocks.COARSE_DIRT.defaultBlockState(),
         Blocks.PODZOL.defaultBlockState(),
         Blocks.ROOTED_DIRT.defaultBlockState(),
         Blocks.MYCELIUM.defaultBlockState(),
         Blocks.STONE.defaultBlockState(),
         Blocks.DEEPSLATE.defaultBlockState(),
         Blocks.GRANITE.defaultBlockState(),
         Blocks.DIORITE.defaultBlockState(),
         Blocks.ANDESITE.defaultBlockState(),
         Blocks.TUFF.defaultBlockState(),
         Blocks.CALCITE.defaultBlockState(),
         Blocks.BEDROCK.defaultBlockState(),
         Blocks.SAND.defaultBlockState(),
         Blocks.RED_SAND.defaultBlockState(),
         Blocks.SANDSTONE.defaultBlockState(),
         Blocks.RED_SANDSTONE.defaultBlockState(),
         Blocks.GRAVEL.defaultBlockState(),
         Blocks.CLAY.defaultBlockState(),
         Blocks.MUD.defaultBlockState(),
         Blocks.WATER.defaultBlockState(),
         Blocks.LAVA.defaultBlockState(),
         Blocks.ICE.defaultBlockState(),
         Blocks.PACKED_ICE.defaultBlockState(),
         Blocks.BLUE_ICE.defaultBlockState(),
         Blocks.SNOW.defaultBlockState(),
         Blocks.SNOW_BLOCK.defaultBlockState(),
         Blocks.POWDER_SNOW.defaultBlockState(),
         Blocks.MOSS_BLOCK.defaultBlockState(),
         Blocks.TERRACOTTA.defaultBlockState(),
         Blocks.OAK_LEAVES.defaultBlockState(),
         Blocks.SPRUCE_LEAVES.defaultBlockState(),
         Blocks.BIRCH_LEAVES.defaultBlockState(),
         Blocks.JUNGLE_LEAVES.defaultBlockState(),
         Blocks.ACACIA_LEAVES.defaultBlockState(),
         Blocks.DARK_OAK_LEAVES.defaultBlockState(),
         Blocks.MANGROVE_LEAVES.defaultBlockState(),
         Blocks.CHERRY_LEAVES.defaultBlockState(),
         Blocks.PALE_OAK_LEAVES.defaultBlockState(),
         Blocks.AZALEA_LEAVES.defaultBlockState(),
         Blocks.OAK_LOG.defaultBlockState(),
         Blocks.SPRUCE_LOG.defaultBlockState(),
         Blocks.BIRCH_LOG.defaultBlockState(),
         Blocks.JUNGLE_LOG.defaultBlockState(),
         Blocks.ACACIA_LOG.defaultBlockState(),
         Blocks.DARK_OAK_LOG.defaultBlockState(),
         Blocks.MANGROVE_LOG.defaultBlockState(),
         Blocks.CHERRY_LOG.defaultBlockState(),
         Blocks.PALE_OAK_LOG.defaultBlockState()
      };

      for (BlockState state : common) {
         if (!this.blocks.containsKey(state)) {
            this.blocks.put(state, this.read(state));
         }
      }
   }

   boolean hasMended() {
      return !this.mended.isEmpty();
   }

   /** The block, if this color would have been black and is the one from maps instead. */
   @Nullable BlockState mended(int color) {
      return this.mended.get(color);
   }

   /** The color from maps in place of a black one, null if there is nothing wrong. Asked once for each side of each block, so it costs nothing. */
   static float @Nullable [] instead(float[] plain, float[] tinted, int map) {
      for (int i = 0; i < 3; i++) {
         if (Math.round(plain[i] + tinted[i]) > BLACK) {
            return null;
         }
      }

      return Math.max(ARGB.red(map), Math.max(ARGB.green(map), ARGB.blue(map))) < NOT_BLACK ? null : new float[]{ARGB.red(map), ARGB.green(map), ARGB.blue(map)};
   }

   private BlockPalette.Paint mend(BlockState state, BlockPalette.Paint paint) {
      float[] map = instead(paint.plain, paint.tinted, state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col);
      if (map == null) {
         return paint;
      }

      // Without its picture, because close up that would be as black.
      BlockPalette.Paint other = new BlockPalette.Paint(this.paints, state, map, new float[3], paint.opaque, null, List.of(), false, 0);
      this.mended.put(other.plainNumber, state);
      return other;
   }

   static String name(int color) {
      return (color & LandColors.TEXTURED) != 0
         ? "paint " + (color & 32767)
         : String.format(java.util.Locale.ROOT, "one color without a picture, #%02x%02x%02x", (color >> 10 & 31) * 255 / 31, (color >> 5 & 31) * 255 / 31, (color & 31) * 255 / 31);
   }

   private int tufts(Biome biome) {
      Integer known = this.tufts.get(biome);
      if (known != null) {
         return known;
      }

      int value = Math.round(Tufts.share(biome.getGenerationSettings()) * 255.0F);
      this.tufts.putIfAbsent(biome, value);
      return value;
   }

   private BlockPalette.Block get(BlockState state) {
      BlockPalette.Block block = this.blocks.get(state);
      if (block == null) {
         CompletableFuture<BlockPalette.Block> future = this.pending.computeIfAbsent(state, s -> Minecraft.getInstance().submit(() -> {
            BlockPalette.Block read = this.read(s);
            this.blocks.put(s, read);
            this.pending.remove(s);
            return read;
         }));
         if (this.closed) {
            future.cancel(false);
         }

         Thread thread = Thread.currentThread();
         this.asking.add(thread);

         try {
            block = future.join();
         } finally {
            this.asking.remove(thread);
         }
      }

      return block;
   }

   /** True while this thread only waits for the game thread, which can be busy for long while a world loads. */
   boolean isWaiting(Thread thread) {
      return this.asking.contains(thread);
   }

   // Whoever waits for the game thread gets a CancellationException, because the game thread won't answer any more.
   void close() {
      this.closed = true;
      this.pending.values().forEach(future -> future.cancel(false));
   }

   private BlockPalette.Block read(BlockState state) {
      try {
         BlockPalette.Block block = this.readModel(state);
         BlockPalette.Paint side = this.mend(state, block.side);
         BlockPalette.Paint[] sides = block.sides;

         for (int i = 0; sides != null && i < sides.length; i++) {
            sides[i] = sides[i] == null || sides[i] == block.side ? side : this.mend(state, sides[i]);
         }

         return new BlockPalette.Block(this.mend(state, block.top), side, sides, block.hanging, block.planted, block.heads, block.parts, block.grassBlock);
      } catch (RuntimeException | LinkageError | StackOverflowError e) {
         Uranium.LOGGER.warn("Could not read the model of {}. Distant land gives it the color it has on maps", state, e);
         BlockPalette.Paint paint = this.fromMap(state);
         return new BlockPalette.Block(paint, paint, false);
      }
   }

   private BlockPalette.Block readModel(BlockState state) {
      boolean grass = state.is(Blocks.GRASS_BLOCK);
      // Stairs and planks of a sunken ship are wet, but no water.
      boolean isWetBuilding = LandBuildings.EXACT && state.hasProperty(BlockStateProperties.WATERLOGGED);
      if (!state.getFluidState().isEmpty() && !isWetBuilding) {
         FluidModel model = Minecraft.getInstance().getModelManager().getFluidStateModelSet().get(state.getFluidState());
         if (this.isNoPicture(state, null, model.stillMaterial().sprite())) {
            BlockPalette.Paint paint = this.fromMap(state);
            return new BlockPalette.Block(paint, paint, grass);
         }

         float[] color = new float[3];
         float opaque = average(model.stillMaterial().sprite().contents(), color);
         if (state.is(Blocks.WATER)) {
            this.paints.water(layer(model.stillMaterial().sprite(), false), ARGB.color(0, Math.round(color[0]), Math.round(color[1]), Math.round(color[2])));
         }

         BlockPalette.Paint paint = model.tintSource() == null
            ? new BlockPalette.Paint(
               this.paints, state, color, new float[3], opaque, null, opaque == 1.0F ? List.of(layer(model.stillMaterial().sprite(), false)) : List.of(), false,
               state.is(Blocks.LAVA) ? LandPaints.LAVA : 0
            )
            : new BlockPalette.Paint(this.paints, state, new float[3], color, opaque, model.tintSource(), List.of(), false, 0);
         return new BlockPalette.Block(paint, paint, grass);
      } else {
         BlockPalette.Paint side = this.paint(state, Direction.NORTH);
         return new BlockPalette.Block(this.paint(state, Direction.UP), side, this.others(state, side),
            Hangings.is(state) || Sprouts.ON && Sprouts.shape(state) != 0 ? this.hanging(state) : null,
            Sprouts.ON && grass ? this.paint(state, Direction.UP, LandPaints.CROSS, true) : null,
            Sprouts.ON && state.is(Blocks.SUNFLOWER) ? this.heads(state) : null,
            Shapes.has(state) ? this.parts(state) : List.of(), grass);
      }
   }

   /** The paints of all sides, by the directions of LandQuads. Null for nearly every block, because all of them look like the north one. */
   private BlockPalette.Paint @Nullable [] others(BlockState state, BlockPalette.Paint north) {
      BlockPalette.Paint[] sides = null;

      for (int i = 0; i < SIDES.length; i++) {
         if (SIDES[i] != null && SIDES[i] != Direction.NORTH) {
            // A side without any face can't be seen in a chunk. It stays like the north one.
            BlockPalette.Paint paint = this.paint(state, SIDES[i], 0, false);
            if (paint != null && !paint.looksLike(north)) {
               sides = sides == null ? new BlockPalette.Paint[SIDES.length] : sides;
               sides[i] = paint;
            }
         }
      }

      for (int i = 0; sides != null && i < sides.length; i++) {
         sides[i] = sides[i] == null ? north : sides[i];
      }

      return sides;
   }

   /** The paint of the earth below grass, podzol and the like. Only the first block of a wall has their edge. */
   private int below(BlockState state) {
      BlockState soil = LandMesher.under(state);
      if (soil == null) {
         return 0;
      }

      BlockPalette.Block known = this.blocks.get(soil);
      int number = (known == null ? this.paint(soil, Direction.NORTH) : known.side).plainNumber;
      return number >= LandColors.TEXTURED && number - LandColors.TEXTURED < LandPaints.MOST_BELOW ? number - LandColors.TEXTURED : 0;
   }

   private BlockPalette.Paint paint(BlockState state, Direction side) {
      return this.paint(state, side, 0, true);
   }

   /** always: also for a side without any face, with the picture of its particles. Otherwise that is null. */
   private BlockPalette.@Nullable Paint paint(BlockState state, Direction side, int look, boolean always) {
      BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
      ChangedModels.Faces changed = ChangedModels.ask(model, state, side);
      List<List<BakedQuad>> parts = sides(state, changed == null ? parts(model, side) : List.of(changed.quads()), side);
      List<LandPaints.Layer> layers = new ArrayList<>();
      float[] plain = new float[3];
      float[] tinted = new float[3];
      float[] color = new float[3];
      BlockTintSource tint = null;
      boolean empty = true;
      float shines = 0.0F;
      float holes = 1.0F;
      float[] shown = null;

      for (List<BakedQuad> quads : parts) {
         BakedQuad largest = sheet(quads, side);

         for (BakedQuad quad : quads) {
            TextureAtlasSprite sprite = quad.materialInfo().sprite();
            float[] seen = part(quad);
            boolean sheet = isSheet(quad, side);
            if (sheet && quad != largest) {
               continue;
            }

            if (this.isNoPicture(state, model, sprite)) {
               return this.fromMap(state);
            }

            if (layers.isEmpty() && !sheet) {
               shown = shown(state, sprite.contents(), seen, area(quad, side));
            }

            // What lies on top of the first picture has to stay in the same place of it.
            float[] cut = sheet ? seen : shown;
            float opaque = cut == null ? average(sprite.contents(), color) : average(sprite.contents(), cut, color);
            float covers = empty ? 1.0F : opaque;
            int layer = quad.materialInfo().tintIndex();
            BlockTintSource found = layer < 0 ? null : Minecraft.getInstance().getBlockColors().getTintSource(state, layer);
            Integer own = changed == null || found != null ? null : changed.colors().get(quad);
            if (own != null) {
               found = any -> own;
            }

            tint = found == null ? tint : found;
            LandPaints.Layer picture = cut == null ? layer(sprite, found != null) : layer(sprite, cut, found != null);
            // Bark goes along a lying log. Blocks with several variants have their own rule, see hasQuarterTurns.
            layers.add(model instanceof WeightedVariants ? picture : picture.turned(turned(quad)));

            for (int i = 0; i < 3; i++) {
               plain[i] = plain[i] * (1.0F - covers) + (found == null ? color[i] * covers : 0.0F);
               tinted[i] = tinted[i] * (1.0F - covers) + (found == null ? 0.0F : color[i] * covers);
            }

            holes *= 1.0F - opaque;
            opaque = quad.materialInfo().layer().translucent() ? Math.max(shines, opaque) : 1.0F;
            shines = opaque;
            empty = false;
         }
      }

      if (empty && !always) {
         return null;
      }

      if (empty) {
         if (this.isNoPicture(state, model, model.particleMaterial().sprite())) {
            return this.fromMap(state);
         }

         average(model.particleMaterial().sprite().contents(), plain);
      }

      if (!empty && shines == 1.0F) {
         for (int i = 0; i < 3; i++) {
            plain[i] *= 1.0F - holes * 0.6F;
            tinted[i] *= 1.0F - holes * 0.6F;
         }
      }

      boolean textured = !empty && shines == 1.0F && layers.size() <= 2;
      boolean turns = side == Direction.UP && model instanceof WeightedVariants;
      LandPaints.Layer clear = !empty && shines < 1.0F && layers.size() == 1 && tint == null ? layers.getFirst() : null;
      return new BlockPalette.Paint(
         this.paints,
         state,
         plain,
         tinted,
         empty ? 1.0F : shines,
         tint,
         textured ? List.copyOf(layers) : List.of(),
         turns,
         look | (turns && !hasQuarterTurns((WeightedVariants)model) ? LandPaints.NO_QUARTER : 0) | (textured && holes > HOLES ? LandPaints.LEAVES : 0) | (side.getAxis() == Direction.Axis.Y ? 0 : this.below(state) << LandPaints.BELOW),
         0L,
         clear,
         0
      );
   }

   /** Whether the variants of a block, as its file has them, show the picture of the top both along and across, as those of grass and sand. */
   private static boolean hasQuarterTurns(WeightedVariants model) {
      boolean along = false;
      boolean across = false;

      for (Weighted<BlockStateModel> variant : model.list.unwrap()) {
         BakedQuad quad = parts(variant.value(), Direction.UP).stream().flatMap(List::stream).findFirst().orElse(null);
         if (quad != null) {
            boolean isAcross = isAcross(quad);
            across |= isAcross;
            along |= !isAcross;
         }
      }

      return along && across;
   }

   /** Whether the rows of the picture run from north to south on a face that looks up. */
   private static boolean isAcross(BakedQuad quad) {
      float x = Math.abs(quad.position(1).x() - quad.position(0).x());
      float z = Math.abs(quad.position(1).z() - quad.position(0).z());
      TextureAtlasSprite sprite = quad.materialInfo().sprite();
      float u = Math.abs(UVPair.unpackU(quad.packedUV(1)) - UVPair.unpackU(quad.packedUV(0))) / (sprite.getU1() - sprite.getU0());
      float v = Math.abs(UVPair.unpackV(quad.packedUV(1)) - UVPair.unpackV(quad.packedUV(0))) / (sprite.getV1() - sprite.getV0());
      return x > z != u > v;
   }

   /**
    * Resource packs put more into a whole block than its faces: leaves get planes that lean out of them, grass gets sides that hang over. Far land draws the cube, with two pictures
    * on a side at most, so of these only the faces of the cube count. Without this such a side had no picture at all, only a color. What the game itself has isn't touched.
    */
   private static List<List<BakedQuad>> sides(BlockState state, List<List<BakedQuad>> parts, Direction side) {
      List<BakedQuad> all = parts.stream().flatMap(List::stream).toList();
      if (all.size() < 2 || !state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
         return parts;
      }

      List<BakedQuad> flat = all.stream().filter(quad -> isFlat(quad, side)).toList();
      if (flat.isEmpty()) {
         return List.of(List.of(all.stream().max(Comparator.comparingDouble(quad -> area(quad, side))).get()));
      }

      List<BakedQuad> whole = flat.stream().filter(quad -> area(quad, side) > 0.99F).toList();
      boolean isLeaves = state.is(BlockTags.LEAVES);
      // Something small behind a whole face belongs to the picture, as in a beacon. Mangrove roots have four whole faces on a side in the game itself and keep their color.
      if (flat.size() <= 2 || whole.isEmpty() || !isLeaves && (whole.size() < flat.size() || state.is(Blocks.MANGROVE_ROOTS))) {
         return flat.size() == all.size() ? parts : List.of(flat);
      }

      // Leaves have one picture. Others can have a second one with a tint on top of the first, as the side of grass.
      return List.of(whole.subList(0, isLeaves ? 1 : 2));
   }

   /** Whether it lies in the plane of this side and doesn't lean. */
   private static boolean isFlat(BakedQuad quad, Direction side) {
      int axis = side.getAxis().ordinal();

      for (int i = 1; i < 4; i++) {
         if (Math.abs(quad.position(i).get(axis) - quad.position(0).get(axis)) > 0.01F) {
            return false;
         }
      }

      return true;
   }

   private static List<List<BakedQuad>> parts(BlockStateModel model, Direction side) {
      List<BlockStateModelPart> parts = new ArrayList<>();
      model.collectParts(RandomSource.create(42L), parts);
      List<List<BakedQuad>> faces = new ArrayList<>(parts.size());

      for (BlockStateModelPart part : parts) {
         List<BakedQuad> quads = new ArrayList<>(part.getQuads(side));
         part.getQuads(null).stream().filter(quad -> quad.direction() == side).forEach(quads::add);
         faces.add(quads);
      }

      return faces;
   }

   /** The one color that the block has on maps, without a picture. A few blocks have none there, they get that of stone. */
   private BlockPalette.Paint fromMap(BlockState state) {
      MapColor map = state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
      int color = (map == MapColor.NONE ? MapColor.STONE : map).col;
      return new BlockPalette.Paint(this.paints, state, new float[]{ARGB.red(color), ARGB.green(color), ARGB.blue(color)}, new float[3], 1.0F, null, List.of(), false, 0);
   }

   /** Whether this isn't how the block is meant to look, and one line about it in the log for each block. */
   private boolean isNoPicture(BlockState state, @Nullable BlockStateModel model, TextureAtlasSprite sprite) {
      SpriteContents contents = sprite.contents();
      boolean missing = contents.name().equals(MissingTextureAtlasSprite.getLocation());
      if (!missing && (model == null || FabricBlocks.isOrdinary(model) || !isPlaceholder(contents.originalImage, contents.width(), contents.height(), state.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col))) {
         return false;
      }

      if (TOLD.add(state.getBlock())) {
         Uranium.LOGGER.warn(
            "{} {}. Distant land gives it the color it has on maps",
            net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()),
            missing ? "has no picture (a resource pack or mod is missing it)" : "has a picture that is nothing but magenta, " + contents.name()
         );
      }

      return true;
   }

   /**
    * One bright magenta all over, as packs have it where another picture should come on top, on a block that isn't magenta, pink or purple on maps.
    * No picture of the game is like that, magenta concrete is much darker. A placeholder of any other color can't be told from a real picture.
    * Only asked for models that another mod has changed: with any other, chunks show the magenta as well, and some mods mean it.
    */
   static boolean isPlaceholder(NativeImage image, int width, int height, int map) {
      if (Math.min(ARGB.red(map), ARGB.blue(map)) > ARGB.green(map)) {
         return false;
      }

      int first = 0;

      for (int y = 0; y < height; y++) {
         for (int x = 0; x < width; x++) {
            int pixel = image.getPixel(x, y);
            if (ARGB.alpha(pixel) == 0) {
               continue;
            }

            if (first == 0) {
               first = pixel;
               if (Math.min(ARGB.red(pixel), ARGB.blue(pixel)) < 200 || ARGB.green(pixel) > 80) {
                  return false;
               }
            } else if (Math.abs(ARGB.red(pixel) - ARGB.red(first)) > 8 || Math.abs(ARGB.green(pixel) - ARGB.green(first)) > 8 || Math.abs(ARGB.blue(pixel) - ARGB.blue(first)) > 8) {
               return false;
            }
         }
      }

      return first != 0;
   }

   /** What the shader has to know to draw this plant as the game does: its shape, and how the game moves it from the middle of its block. */
   private static int sprout(BlockState state, int shape) {
      int moves = 0;

      for (int i = 0; i < 8; i++) {
         net.minecraft.world.phys.Vec3 offset = state.getOffset(new BlockPos(i * 7, 0, i * 3));
         moves = Math.max(moves, offset.y != 0.0 ? 2 : (offset.x != 0.0 || offset.z != 0.0 ? 1 : 0));
      }

      boolean isThick = shape == Sprouts.STALK && state.getValue(net.minecraft.world.level.block.BambooStalkBlock.AGE) == 1;
      return LandPaints.HANGING | LandPaints.CROSS | shape << LandPaints.SHAPE | moves << LandPaints.MOVES | (isThick ? 1 << LandPaints.THICK : 0);
   }

   /** The quad whose picture stands for the whole plant, or null if its model isn't built like that. */
   private static @Nullable BakedQuad face(List<BakedQuad> quads, int shape) {
      for (BakedQuad quad : quads) {
         float wideX = 0.0F;
         float wideZ = 0.0F;

         for (int i = 1; i < 4; i++) {
            wideX = Math.max(wideX, Math.abs(quad.position(i).x() - quad.position(0).x()));
            wideZ = Math.max(wideZ, Math.abs(quad.position(i).z() - quad.position(0).z()));
         }

         boolean fits = switch (shape) {
            case Sprouts.CROSS -> wideX > 0.5F && wideZ > 0.5F && quad.direction().getAxis().isHorizontal();
            case Sprouts.STALK -> Math.min(wideX, wideZ) < 0.01F && Math.max(wideX, wideZ) < 0.25F;
            default -> Math.min(wideX, wideZ) < 0.01F && Math.max(wideX, wideZ) > 0.5F;
         };
         if (fits) {
            return quad;
         }
      }

      return null;
   }

   /** Front and back of the flower on top of a sunflower. A resource pack may have none. */
   private BlockPalette.@Nullable Paint[] heads(BlockState state) {
      BlockPalette.Paint[] heads = new BlockPalette.Paint[2];
      List<BlockStateModelPart> parts = new ArrayList<>();
      BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
      model.collectParts(RandomSource.create(42L), parts);

      for (BlockStateModelPart part : parts) {
         for (BakedQuad quad : part.getQuads(null)) {
            float leans = 0.0F;

            for (int i = 1; i < 4; i++) {
               leans = Math.max(leans, Math.abs(quad.position(i).x() - quad.position(0).x()));
            }

            // The stem goes from corner to corner, the head leans a little.
            TextureAtlasSprite sprite = quad.materialInfo().sprite();
            if (leans < 0.45F && quad.direction().getAxis() != Direction.Axis.Z && !this.isNoPicture(state, model, sprite)) {
               float[] color = new float[3];
               average(sprite.contents(), color);
               heads[isEast(quad) ? 0 : 1] = new BlockPalette.Paint(
                  this.paints, state, color, new float[3], 1.0F, null, List.of(layer(sprite, false)), false, sprout(state, Sprouts.LEAVES) | 1 << LandPaints.HEAD
               );
            }
         }
      }

      return heads;
   }

   /** Every face of the model of a block with a shape of its own. Those that lean, as on torches on a wall, lean here, too. */
   private List<BlockPalette.Part> parts(BlockState state) {
      BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
      if (state.getBlock() instanceof AbstractChestBlock<?>) {
         return this.box(state, model);
      }

      List<BlockStateModelPart> all = new ArrayList<>();
      model.collectParts(RandomSource.create(42L), all);
      List<BlockPalette.Part> parts = new ArrayList<>();

      for (BlockStateModelPart part : all) {
         for (int i = 0; i <= 6; i++) {
            Direction side = i == 6 ? null : Direction.from3DDataValue(i);

            for (BakedQuad quad : part.getQuads(side)) {
               if (this.isNoPicture(state, model, quad.materialInfo().sprite())) {
                  return List.of();
               }

               parts.add(new BlockPalette.Part(this.part(state, quad), side, quad.direction()));
            }
         }
      }

      return List.copyOf(parts);
   }

   /**
    * A chest has no model in the chunk, only its particle, and the pictures of the chest itself are in another atlas than far land reads. So it is a box as
    * large as its own shape (14 of 16, a double chest reaches its other half), with the particle's picture, the wood or the copper, on every face.
    */
   private List<BlockPalette.Part> box(BlockState state, BlockStateModel model) {
      TextureAtlasSprite sprite = model.particleMaterial().sprite();
      if (this.isNoPicture(state, model, sprite)) {
         return List.of();
      }

      float[] whole = new float[]{0.0F, 0.0F, 1.0F, 1.0F};
      float[] color = new float[3];
      average(sprite.contents(), whole, color);
      List<BlockPalette.Part> parts = new ArrayList<>();

      for (AABB box : state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).toAabbs()) {
         for (Direction towards : Direction.values()) {
            boolean isUp = towards.getAxisDirection() == Direction.AxisDirection.POSITIVE;
            float at = (float)(isUp ? box.max(towards.getAxis()) : box.min(towards.getAxis()));
            Vector3f low = new Vector3f((float)box.minX, (float)box.minY, (float)box.minZ);
            Vector3f high = new Vector3f((float)box.maxX, (float)box.maxY, (float)box.maxZ);
            low.setComponent(axis(towards), at);
            high.setComponent(axis(towards), at);
            int look = LandPaints.HANGING | LandPaints.CROSS | LandPaints.PART | Shapes.group(towards) << LandPaints.FACE;
            BlockPalette.Paint paint = new BlockPalette.Paint(
               this.paints, state, color, new float[3], 1.0F, null, List.of(layer(sprite, whole, false)), false, look, box(low) | box(high) << 32
            );
            parts.add(new BlockPalette.Part(paint, at == (isUp ? 1.0F : 0.0F) ? towards : null, towards));
         }
      }

      return List.copyOf(parts);
   }

   private BlockPalette.Paint part(BlockState state, BakedQuad quad) {
      Vector3f low = new Vector3f(quad.position(0));
      Vector3f high = new Vector3f(quad.position(0));

      for (int i = 1; i < 4; i++) {
         low.min(quad.position(i));
         high.max(quad.position(i));
      }

      Direction towards = quad.direction();
      boolean leans = isLeaning(quad, low, high);
      if (!leans && low.get(axis(towards)) != high.get(axis(towards))) {
         // It leans, but not in a way that fits. Its middle is where it stands.
         float middle = (low.get(axis(towards)) + high.get(axis(towards))) / 2.0F;
         low.setComponent(axis(towards), middle);
         high.setComponent(axis(towards), middle);
      }

      TextureAtlasSprite sprite = quad.materialInfo().sprite();
      float[] seen = part(quad);
      float[] color = new float[3];
      float opaque = average(sprite.contents(), seen, color);
      int layer = quad.materialInfo().tintIndex();
      BlockTintSource tint = layer < 0 ? null : Minecraft.getInstance().getBlockColors().getTintSource(state, layer);
      int look = LandPaints.HANGING | LandPaints.CROSS | LandPaints.PART | Shapes.group(towards) << LandPaints.FACE | turned(quad, low, high, seen, leans) << LandPaints.TURNED
         | (opaque < 0.98F ? LandPaints.LEAVES : 0) | (leans ? LandPaints.LEANS : 0);
      long second = leans ? box(quad.position(1)) : 0L;
      return new BlockPalette.Paint(
         this.paints, state, tint == null ? color : new float[3], tint == null ? new float[3] : color, 1.0F, tint, List.of(layer(sprite, seen, tint != null)), false, look,
         leans ? box(quad.position(0)) | (second & 255L) << 24 | box(quad.position(2)) << 32 | (second >> 8 & 255L) << 56 : box(low) | box(high) << 32,
         null, (int)(second >> 16) << 24
      );
   }

   /**
    * Whether the edges of a face aren't in line with those of its block, as on a torch on a wall, the handle of a lever or the chain of a lantern. Such a face is
    * told by three of its corners, one after the other: the first and the third as the two ends of its box, and the second in the bytes that are left over, x and
    * y in the box and z in the tint. The fourth lies opposite of the second. Whatever isn't like that, or reaches too far out of its block, isn't told so.
    */
   private static boolean isLeaning(BakedQuad quad, Vector3f low, Vector3f high) {
      if (low.x < -0.25F || low.y < -0.25F || low.z < -0.25F || high.x > 1.742F || high.y > 1.742F || high.z > 1.742F) {
         return false;
      }

      boolean leans = false;

      for (int i = 0; i < 4; i++) {
         Vector3f edge = new Vector3f(quad.position(i + 1 & 3)).sub(quad.position(i));
         float most = Math.max(Math.abs(edge.x), Math.max(Math.abs(edge.y), Math.abs(edge.z)));
         leans |= Math.abs(edge.x) + Math.abs(edge.y) + Math.abs(edge.z) - most > 0.004F;
      }

      Vector3f fourth = new Vector3f(quad.position(0)).add(quad.position(2)).sub(quad.position(1));
      return leans && fourth.distance(quad.position(3)) < 0.01F;
   }

   private static int axis(Direction side) {
      return side.getAxis().ordinal();
   }

   // In 128 parts of a block, from a quarter of a block outside of it on.
   private static long box(Vector3fc corner) {
      return edge(corner.x()) | edge(corner.y()) << 8 | edge(corner.z()) << 16;
   }

   private static long edge(float place) {
      return Math.clamp(Math.round(place * 128.0F) + 32, 0, 255);
   }

   /** How the picture lies on the face, seen from outside with its upper left corner first: bit 0 swaps its two directions, then bit 1 turns the first around and bit 2 the second.
    * A face that leans has its corners in the order of the model instead, and the first of them counts as the upper left one. */
   private static int turned(BakedQuad quad) {
      Vector3f low = new Vector3f(quad.position(0));
      Vector3f high = new Vector3f(quad.position(0));

      for (int i = 1; i < 4; i++) {
         low.min(quad.position(i));
         high.max(quad.position(i));
      }

      return turned(quad, low, high, part(quad), false);
   }

   private static int turned(BakedQuad quad, Vector3f low, Vector3f high, float[] seen, boolean leans) {
      TextureAtlasSprite sprite = quad.materialInfo().sprite();
      int best = 0;
      float least = Float.MAX_VALUE;

      for (int way = 0; way < 8; way++) {
         float wrong = 0.0F;

         for (int i = 0; i < 4; i++) {
            float x = along(quad.position(i).x(), low.x, high.x);
            float y = along(quad.position(i).y(), low.y, high.y);
            float z = along(quad.position(i).z(), low.z, high.z);
            float right = switch (quad.direction()) {
               case NORTH -> 1.0F - x;
               case SOUTH, UP, DOWN -> x;
               case WEST -> z;
               case EAST -> 1.0F - z;
            };
            float down = quad.direction() == Direction.UP ? z : (quad.direction() == Direction.DOWN ? 1.0F - z : 1.0F - y);
            right = leans ? (i >= 2 ? 1.0F : 0.0F) : right;
            down = leans ? (i == 1 || i == 2 ? 1.0F : 0.0F) : down;
            float u = (way & 1) == 0 ? right : down;
            float v = (way & 1) == 0 ? down : right;
            u = (way & 2) == 0 ? u : 1.0F - u;
            v = (way & 4) == 0 ? v : 1.0F - v;
            float realU = (UVPair.unpackU(quad.packedUV(i)) - sprite.getU0()) / (sprite.getU1() - sprite.getU0());
            float realV = (UVPair.unpackV(quad.packedUV(i)) - sprite.getV0()) / (sprite.getV1() - sprite.getV0());
            wrong += Math.abs(u - along(realU, seen[0], seen[2])) + Math.abs(v - along(realV, seen[1], seen[3]));
         }

         if (wrong < least - 0.01F) {
            least = wrong;
            best = way;
         }
      }

      return best;
   }

   private static float along(float place, float from, float to) {
      return to - from < 1.0E-4F ? 0.5F : (place - from) / (to - from);
   }

   /** Which way a quad looks, from the order of its corners. A leaning one may count as looking up. */
   private static boolean isEast(BakedQuad quad) {
      org.joml.Vector3f one = new org.joml.Vector3f(quad.position(1)).sub(quad.position(0));
      org.joml.Vector3f other = new org.joml.Vector3f(quad.position(2)).sub(quad.position(0));
      return one.cross(other).x > 0.0F;
   }

   // All faces of vines, roots and moss show the same picture, whichever way they look.
   private BlockPalette.@Nullable Paint hanging(BlockState state) {
      List<BlockStateModelPart> parts = new ArrayList<>();
      BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
      model.collectParts(RandomSource.create(42L), parts);
      int shape = Hangings.is(state) ? 0 : Sprouts.shape(state);

      for (BlockStateModelPart part : parts) {
         List<BakedQuad> quads = new ArrayList<>(part.getQuads(null));

         for (Direction side : Direction.values()) {
            quads.addAll(part.getQuads(side));
         }

         BakedQuad quad = shape != 0 ? face(quads, shape) : (quads.isEmpty() ? null : quads.getFirst());
         if (quad != null) {
            TextureAtlasSprite sprite = quad.materialInfo().sprite();
            if (this.isNoPicture(state, model, sprite)) {
               return null;
            }

            int layer = quad.materialInfo().tintIndex();
            BlockTintSource tint = layer < 0 ? null : Minecraft.getInstance().getBlockColors().getTintSource(state, layer);
            float[] color = new float[3];
            average(sprite.contents(), color);
            return new BlockPalette.Paint(
               this.paints,
               state,
               tint == null ? color : new float[3],
               tint == null ? new float[3] : color,
               1.0F,
               tint,
               List.of(shape == Sprouts.STALK ? layer(sprite, part(quad), tint != null) : layer(sprite, tint != null)),
               false,
               shape != 0 ? sprout(state, shape) : LandPaints.HANGING | (Hangings.isCross(state) ? LandPaints.CROSS : 0)
            );
         }
      }

      return null;
   }

   // Whether it shows only a small part of its sprite, as models of chests and the like do.
   private static boolean isSheet(BakedQuad quad, Direction side) {
      float[] seen = part(quad);
      return 2.0F * (seen[2] - seen[0]) * (seen[3] - seen[1]) < area(quad, side);
   }

   // The one part of a sheet that stands for this side: a large one, and of those the outermost. The inside of a chest is as wide as its lid.
   private static @Nullable BakedQuad sheet(List<BakedQuad> quads, Direction side) {
      List<BakedQuad> sheets = quads.stream().filter(quad -> isSheet(quad, side)).toList();
      float most = 0.0F;

      for (BakedQuad quad : sheets) {
         most = Math.max(most, area(quad, side));
      }

      BakedQuad best = null;

      for (BakedQuad quad : sheets) {
         float area = area(quad, side);
         if (area > most * 0.6F) {
            float further = best == null ? 1.0F : outwards(quad, side) - outwards(best, side);
            if (further > 0.001F || further > -0.001F && area > area(best, side)) {
               best = quad;
            }
         }
      }

      return best;
   }

   /**
    * Far land draws a block that isn't as high or as wide as others, like a path or a cactus, as a whole one. Its picture is empty where the block ends, and
    * that isn't a hole in it as in leaves: those are filled with what is dark behind them, here it would be a dark line along the edge. So this is the part of
    * the picture without its empty edges, from 0 to 1 as in part, or null to take all of it. Whatever has holes inside keeps them.
    */
   private static float @Nullable [] shown(BlockState state, SpriteContents sprite, float[] seen, float area) {
      float[] color = new float[3];
      if (area < LEAST_SIDE || state.is(BlockTags.LEAVES) || average(sprite, color) >= 1.0F - HOLES) {
         return null;
      }

      if (average(sprite, seen, color) >= 1.0F - HOLES) {
         return seen;
      }

      int[] edges = new int[]{0, 0, sprite.width(), sprite.height()};

      // First what is empty, then what the block has standing out at its edges, like the thorns of a cactus.
      for (int side = 0; side < 4; side++) {
         while (edges[side & 1] < edges[side & 1 | 2] && opaque(sprite, edges, side) == 0.0F) {
            edges[side] += side < 2 ? 1 : -1;
         }
      }

      if (edges[0] >= edges[2] || edges[1] >= edges[3]) {
         return null;
      }

      for (int side = 0; side < 4; side++) {
         int most = ((side & 1) == 0 ? sprite.width() : sprite.height()) / 8;

         for (int i = 0; i < most && edges[side & 1] + 1 < edges[side & 1 | 2] && opaque(sprite, edges, side) < 1.0F - HOLES; i++) {
            edges[side] += side < 2 ? 1 : -1;
         }
      }

      float[] part = new float[]{
         (float)edges[0] / sprite.width(), (float)edges[1] / sprite.height(), (float)edges[2] / sprite.width(), (float)edges[3] / sprite.height()
      };
      return average(sprite, part, color) >= 1.0F - HOLES ? part : null;
   }

   /** How much of the outermost row or column on this side is there. edges and side: left, top, right, bottom. */
   private static float opaque(SpriteContents sprite, int[] edges, int side) {
      boolean column = (side & 1) == 0;
      int at = side < 2 ? edges[side] : edges[side] - 1;
      int from = column ? edges[1] : edges[0];
      int to = column ? edges[3] : edges[2];
      float sum = 0.0F;

      for (int i = from; i < to; i++) {
         sum += ARGB.alpha(sprite.originalImage.getPixel(column ? at : i, column ? i : at)) / 255.0F;
      }

      return sum / Math.max(1, to - from);
   }

   private static float outwards(BakedQuad quad, Direction side) {
      return quad.position(0).dot(side.getStepX(), side.getStepY(), side.getStepZ());
   }

   // Where the side lies on its sprite, from 0 to 1: left, top, right, bottom.
   private static float[] part(BakedQuad quad) {
      TextureAtlasSprite sprite = quad.materialInfo().sprite();
      float[] part = new float[]{1.0F, 1.0F, 0.0F, 0.0F};

      for (int i = 0; i < 4; i++) {
         float u = (UVPair.unpackU(quad.packedUV(i)) - sprite.getU0()) / (sprite.getU1() - sprite.getU0());
         float v = (UVPair.unpackV(quad.packedUV(i)) - sprite.getV0()) / (sprite.getV1() - sprite.getV0());
         part[0] = Math.min(part[0], Math.max(0.0F, u));
         part[1] = Math.min(part[1], Math.max(0.0F, v));
         part[2] = Math.max(part[2], Math.min(1.0F, u));
         part[3] = Math.max(part[3], Math.min(1.0F, v));
      }

      return part;
   }

   // How much of the side of a block it covers.
   private static float area(BakedQuad quad, Direction side) {
      Vector3f low = new Vector3f(quad.position(0));
      Vector3f high = new Vector3f(quad.position(0));

      for (int i = 1; i < 4; i++) {
         low.min(quad.position(i));
         high.max(quad.position(i));
      }

      high.sub(low);
      return side.getAxis() == Direction.Axis.Y ? high.x * high.z : (side.getAxis() == Direction.Axis.Z ? high.x * high.y : high.z * high.y);
   }

   /** For reports: which pictures a color of far land stands for, and which blocks have them. Not fast. */
   String explain(int color, boolean top) {
      if ((color & 32768) == 0) {
         return String.format(java.util.Locale.ROOT, "One mixed color without a picture, #%02x%02x%02x%n",
            (color >> 10 & 31) * 255 / 31, (color >> 5 & 31) * 255 / 31, (color & 31) * 255 / 31) + this.blocksOf(color, top, List.of());
      }

      int far = this.paints.average(color);
      return String.format(java.util.Locale.ROOT, "Paint %d, #%02x%02x%02x from far away%n", color & 32767, (far >> 10 & 31) * 255 / 31, (far >> 5 & 31) * 255 / 31, (far & 31) * 255 / 31) + this.blocksOf(color, top, this.paints.layers(color));
   }

   private String blocksOf(int color, boolean top, List<LandPaints.Layer> layers) {
      java.util.Set<String> blocks = new java.util.TreeSet<>();
      java.util.Set<String> pictures = new java.util.LinkedHashSet<>();

      this.blocks.forEach((state, block) -> {
         for (int i = 0; i < SIDES.length; i++) {
            if (top != (SIDES[i] == null) || block.sides == null && i > LandQuads.UP) {
               continue;
            }

            BlockPalette.Paint paint = top ? block.top : block.sides == null ? block.side : block.sides[i];
            if (layers.isEmpty() ? paint.plainNumber == color : paint.layers.equals(layers)) {
               blocks.add(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
               pictures.addAll(pictures(state, top ? Direction.UP : SIDES[i]));
            }
         }
      });
      return "Pictures: " + (pictures.isEmpty() ? "none found" : String.join(", ", pictures)) + "\nBlocks with them: "
         + (blocks.isEmpty() ? "none found, water or a mix of several" : blocks.stream().limit(12L).collect(java.util.stream.Collectors.joining(", "))) + "\n";
   }

   private static List<String> pictures(BlockState state, Direction side) {
      BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
      ChangedModels.Faces changed = ChangedModels.ask(model, state, side);
      return (changed == null ? parts(model, side).stream().flatMap(List::stream) : changed.quads().stream())
         .map(quad -> quad.materialInfo().sprite().contents().name().toString())
         .distinct()
         .toList();
   }

   private static LandPaints.Layer layer(TextureAtlasSprite sprite, float[] part, boolean tinted) {
      int width = sprite.contents().width();
      int height = sprite.contents().height();
      return new LandPaints.Layer(
         start(sprite.getU0(), sprite.getU1(), width) + Math.round(part[0] * width),
         start(sprite.getV0(), sprite.getV1(), height) + Math.round(part[1] * height),
         Math.max(1, Math.round((part[2] - part[0]) * width)),
         Math.max(1, Math.round((part[3] - part[1]) * height)),
         tinted,
         0
      );
   }

   private static LandPaints.Layer layer(TextureAtlasSprite sprite, boolean tinted) {
      int width = sprite.contents().width();
      int height = sprite.contents().height();
      return new LandPaints.Layer(start(sprite.getU0(), sprite.getU1(), width), start(sprite.getV0(), sprite.getV1(), height), width, height, tinted, 0);
   }

   static int start(float from, float to, int pixels) {
      return Math.round(from * pixels / (to - from));
   }

   private static float average(SpriteContents sprite, float[] color) {
      return average(sprite, new float[]{0.0F, 0.0F, 1.0F, 1.0F}, color);
   }

   private static float average(SpriteContents sprite, float[] part, float[] color) {
      int left = Math.min(sprite.width() - 1, Math.round(part[0] * sprite.width()));
      int top = Math.min(sprite.height() - 1, Math.round(part[1] * sprite.height()));
      int right = Math.max(left + 1, Math.round(part[2] * sprite.width()));
      int bottom = Math.max(top + 1, Math.round(part[3] * sprite.height()));
      NativeImage image = sprite.originalImage;
      float red = 0.0F;
      float green = 0.0F;
      float blue = 0.0F;
      float opaque = 0.0F;

      for (int y = top; y < bottom; y++) {
         for (int x = left; x < right; x++) {
            int pixel = image.getPixel(x, y);
            float alpha = ARGB.alpha(pixel) / 255.0F;
            red += ARGB.srgbToLinearChannel(ARGB.red(pixel)) * alpha;
            green += ARGB.srgbToLinearChannel(ARGB.green(pixel)) * alpha;
            blue += ARGB.srgbToLinearChannel(ARGB.blue(pixel)) * alpha;
            opaque += alpha;
         }
      }

      if (opaque > 0.0F) {
         color[0] = ARGB.linearToSrgbChannel(red / opaque);
         color[1] = ARGB.linearToSrgbChannel(green / opaque);
         color[2] = ARGB.linearToSrgbChannel(blue / opaque);
      }

      return opaque / ((right - left) * (bottom - top));
   }

   float waterOpacity() {
      return this.get(Blocks.WATER.defaultBlockState()).top.opaque;
   }

   LandColors forOneThread() {
      return new BlockPalette.Painter();
   }

   private static float light(int depth) {
      return WATER_LIGHT[Math.clamp(depth, 0, 15)];
   }

   static {
      for (int depth = 0; depth < WATER_LIGHT.length; depth++) {
         float level = Math.max(0, 15 - depth) / 15.0F;
         float light = Math.min(1.0F, 0.039215688F + level / (4.0F - 3.0F * level));
         float dark = 1.0F - light;
         WATER_LIGHT[depth] = (light + 1.0F - dark * dark * dark * dark) / 2.0F;
      }
   }

   /** sides: null if all of them look like side, the north one. */
   private record Block(
      BlockPalette.Paint top,
      BlockPalette.Paint side,
      BlockPalette.Paint @Nullable [] sides,
      BlockPalette.@Nullable Paint hanging,
      BlockPalette.@Nullable Paint planted,
      BlockPalette.@Nullable Paint @Nullable [] heads,
      List<BlockPalette.Part> parts,
      boolean grassBlock
   ) {
      Block(BlockPalette.Paint top, BlockPalette.Paint side, boolean grassBlock) {
         this(top, side, null, null, null, null, List.of(), grassBlock);
      }
   }

   /** One face of a block with a shape of its own. */
   private record Part(BlockPalette.Paint paint, @Nullable Direction side, Direction towards) {
   }

   private static final class Paint {
      final float[] plain;
      final float[] tinted;
      final float opaque;
      final @Nullable BlockTintSource tint;
      final List<LandPaints.Layer> layers;
      final boolean turns;
      final int look;
      final @Nullable ColorResolver biomeResolver;
      final boolean grassResolver;
      final boolean constantTint;
      final int constantTintColor;
      final int plainNumber;
      final long box;
      /** The picture of something like ice that one looks through. It has no number of its own, because what is below belongs to its color. */
      final LandPaints.@Nullable Layer clear;
      /** What goes into the byte above the tint: for a face that leans the rest of its corners. */
      final int more;

      Paint(LandPaints paints, BlockState state, float[] plain, float[] tinted, float opaque, @Nullable BlockTintSource tint, List<LandPaints.Layer> layers, boolean turns, int look) {
         this(paints, state, plain, tinted, opaque, tint, layers, turns, look, 0L);
      }

      Paint(
         LandPaints paints, BlockState state, float[] plain, float[] tinted, float opaque, @Nullable BlockTintSource tint, List<LandPaints.Layer> layers, boolean turns, int look, long box
      ) {
         this(paints, state, plain, tinted, opaque, tint, layers, turns, look, box, null, 0);
      }

      Paint(
         LandPaints paints,
         BlockState state,
         float[] plain,
         float[] tinted,
         float opaque,
         @Nullable BlockTintSource tint,
         List<LandPaints.Layer> layers,
         boolean turns,
         int look,
         long box,
         LandPaints.@Nullable Layer clear,
         int more
      ) {
         this.more = more;
         this.clear = clear;
         this.box = box;
         this.plain = plain;
         this.tinted = tinted;
         this.opaque = opaque;
         this.tint = tint;
         this.layers = layers;
         this.turns = turns;
         this.look = look;
         ColorResolver detectedResolver = null;
         boolean isConstant = tint == null;
         int constColor = -1;
         if (tint != null) {
            BlockPalette.TintProbe probe = new BlockPalette.TintProbe();

            try {
               probe.returnValue = 1193046;
               int c1 = tint.colorInWorld(state, probe, BlockPos.ZERO);
               ColorResolver r1 = probe.captured;
               int calls1 = probe.calls;
               probe.calls = 0;
               probe.captured = null;
               probe.returnValue = 6636321;
               int c2 = tint.colorInWorld(state, probe, BlockPalette.PROBE_POS_2);
               ColorResolver r2 = probe.captured;
               int calls2 = probe.calls;
               if (calls1 == 1 && calls2 == 1 && r1 != null && r1 == r2 && c1 == 1193046 && c2 == 6636321) {
                  detectedResolver = r1;
               } else if (calls1 == 0 && calls2 == 0 && c1 == c2) {
                  isConstant = true;
                  constColor = c1;
               }
            } catch (RuntimeException var20) {
            }
         }

         this.biomeResolver = detectedResolver;
         this.grassResolver = detectedResolver == BiomeColors.GRASS_COLOR_RESOLVER;
         this.constantTint = isConstant;
         this.constantTintColor = constColor;
         if (isConstant) {
            int effTint = !layers.isEmpty() ? (tint == null ? 16777215 : constColor & 16316664 | (constColor & 14737632) >> 5) : constColor;
            int avg = LandColors.pack(
               Math.round(plain[0] + tinted[0] * ARGB.red(effTint) / 255.0F),
               Math.round(plain[1] + tinted[1] * ARGB.green(effTint) / 255.0F),
               Math.round(plain[2] + tinted[2] * ARGB.blue(effTint) / 255.0F)
            );
            this.plainNumber = layers.isEmpty() ? avg : paints.number(layers, turns, look, effTint & 16777215 | more, avg, box);
         } else {
            this.plainNumber = -1;
         }
      }

      /** Whether nobody could tell them apart. The same picture twice, as on the sides of stairs, is no difference. */
      boolean looksLike(BlockPalette.Paint other) {
         return this.look == other.look
            && this.turns == other.turns
            && this.opaque == other.opaque
            && this.constantTint == other.constantTint
            && (this.constantTint ? this.constantTintColor == other.constantTintColor : this.tint == other.tint)
            && Arrays.equals(this.plain, other.plain)
            && Arrays.equals(this.tinted, other.tinted)
            && this.layers.stream().distinct().toList().equals(other.layers.stream().distinct().toList());
      }
   }

   private final class Painter implements LandColors, BlockAndTintGetter {
      private final MutableBlockPos pos = new MutableBlockPos();
      private final Map<BlockState, BlockPalette.Block> localBlocks = new IdentityHashMap<>(128);
      private final Map<Biome, Integer> localTufts = new IdentityHashMap<>(64);
      private final Map<BlockPalette.Paint, Map<Biome, Integer>> byBiome = new IdentityHashMap<>(32);
      private final Map<BlockPalette.Paint, Map<Biome, Integer>> tintByBiome = new IdentityHashMap<>(16);
      private final Map<BlockPalette.Paint, Int2IntOpenHashMap> numbers = new IdentityHashMap<>(32);
      /** Those that look the same in every biome. */
      private final Map<BlockPalette.Block, List<Shapes.Face>> faces = new IdentityHashMap<>(64);
      private @Nullable BlockState lastState;
      private BlockPalette.@Nullable Block lastBlock;
      private @Nullable Biome lastTuftBiome;
      private int lastTuftValue;
      private BlockPalette.@Nullable Paint lastBiomePaint;
      private @Nullable Biome lastBiomeKey;
      private int lastBiomeNumber;
      private Holder<Biome> biome;
      private boolean planted;
      private @Nullable BlendedColors blended;

      @Override
      public void planted(boolean planted) {
         this.planted = planted;
      }

      @Override
      public void blended(@Nullable BlendedColors blended) {
         this.blended = blended != null && BlockPalette.this.paints.isRoomy() ? blended : null;
      }

      private BlockPalette.Block localBlock(BlockState state) {
         if (state == this.lastState) {
            return this.lastBlock;
         }

         BlockPalette.Block block = this.localBlocks.get(state);
         if (block == null) {
            block = BlockPalette.this.get(state);
            this.localBlocks.put(state, block);
         }

         this.lastState = state;
         this.lastBlock = block;
         return block;
      }

      private int localTufts(Biome biome) {
         if (biome == this.lastTuftBiome) {
            return this.lastTuftValue;
         }

         Integer known = this.localTufts.get(biome);
         int value = known != null ? known : BlockPalette.this.tufts(biome);
         if (known == null) {
            this.localTufts.put(biome, value);
         }

         this.lastTuftBiome = biome;
         this.lastTuftValue = value;
         return value;
      }

      @Override
      public int top(BlockState state, Holder<Biome> biome, int x, int z) {
         BlockPalette.Block block = this.localBlock(state);
         BlockPalette.Paint paint = this.planted && block.planted != null ? block.planted : block.top;
         return paint.plainNumber >= 0 && !block.grassBlock
            ? paint.plainNumber
            : this.mix(paint, state, biome, x, z, block.grassBlock ? this.localTufts(biome.value()) : 0);
      }

      @Override
      public int side(BlockState state, Holder<Biome> biome, int x, int z) {
         return this.side(state, biome, x, z, LandQuads.NORTH);
      }

      @Override
      public int side(BlockState state, Holder<Biome> biome, int x, int z, int direction) {
         BlockPalette.Block block = this.localBlock(state);
         BlockPalette.Paint paint = block.sides == null ? block.side : block.sides[direction];
         return paint.plainNumber >= 0 ? paint.plainNumber : this.mix(paint, state, biome, x, z, 0);
      }

      @Override
      public int hanging(BlockState state, Holder<Biome> biome, int x, int z) {
         BlockPalette.Paint paint = this.localBlock(state).hanging;
         int number = paint == null ? -1 : this.mix(paint, state, biome, x, z, 0);
         // Without a number of its own the shader would take it for a wall.
         return number >= 0 && (number & LandColors.TEXTURED) != 0 ? number : -1;
      }

      @Override
      public List<Shapes.Face> faces(BlockState state, Holder<Biome> biome, int x, int z) {
         BlockPalette.Block block = this.localBlock(state);
         List<Shapes.Face> faces = this.faces.get(block);
         if (faces == null) {
            faces = new ArrayList<>(block.parts.size());
            boolean isSame = true;

            for (BlockPalette.Part part : block.parts) {
               int number = this.mix(part.paint, state, biome, x, z, 0);
               isSame &= part.paint.plainNumber >= 0;
               if (number >= 0 && (number & LandColors.TEXTURED) != 0) {
                  faces.add(new Shapes.Face(number, part.side, part.towards));
               }
            }

            if (isSame) {
               this.faces.put(block, faces);
            }
         }

         return faces;
      }

      @Override
      public int head(BlockState state, boolean front, Holder<Biome> biome, int x, int z) {
         BlockPalette.Paint[] heads = this.localBlock(state).heads;
         BlockPalette.Paint paint = heads == null ? null : heads[front ? 0 : 1];
         int number = paint == null ? -1 : this.mix(paint, state, biome, x, z, 0);
         return number >= 0 && (number & LandColors.TEXTURED) != 0 ? number : -1;
      }

      private int mix(BlockPalette.Paint paint, BlockState block, Holder<Biome> biome, int x, int z, int tufts) {
         if (paint.plainNumber >= 0 && tufts == 0) {
            return paint.plainNumber;
         }

         Biome b = biome.value();
         boolean cacheByBiome = paint.biomeResolver != null && (this.blended == null || !this.blended.isMixed(x, z)) && (!paint.grassResolver || b.getSpecialEffects().grassColorModifier() != GrassColorModifier.SWAMP);
         if (cacheByBiome) {
            if (paint == this.lastBiomePaint && b == this.lastBiomeKey) {
               return this.lastBiomeNumber;
            }

            Map<Biome, Integer> map = this.byBiome.get(paint);
            if (map != null) {
               Integer cached = map.get(b);
               if (cached != null) {
                  this.lastBiomePaint = paint;
                  this.lastBiomeKey = b;
                  this.lastBiomeNumber = cached;
                  return cached;
               }
            }
         }

         int tint = this.tint(paint, block, biome, x, z);
         if (!paint.layers.isEmpty()) {
            tint = (paint.tint == null ? 16777215 : tint & 16316664 | (tint & 14737632) >> 5) | tufts << 24 | paint.more;
         }

         Int2IntOpenHashMap known = paint.layers.isEmpty() ? null : this.numbers.computeIfAbsent(paint, any -> new Int2IntOpenHashMap());
         int number = known == null ? 0 : known.get(tint);
         int result;
         if (number != 0) {
            result = number;
         } else {
            int average = LandColors.pack(
               Math.round(paint.plain[0] + paint.tinted[0] * ARGB.red(tint) / 255.0F),
               Math.round(paint.plain[1] + paint.tinted[1] * ARGB.green(tint) / 255.0F),
               Math.round(paint.plain[2] + paint.tinted[2] * ARGB.blue(tint) / 255.0F)
            );
            if (known == null) {
               result = average;
            } else {
               result = BlockPalette.this.paints.number(paint.layers, paint.turns, paint.look, tint, average, paint.box);
               known.put(tint, result);
            }
         }

         if (cacheByBiome) {
            Map<Biome, Integer> map = this.byBiome.get(paint);
            if (map == null) {
               map = new IdentityHashMap<>(32);
               this.byBiome.put(paint, map);
            }

            map.put(b, result);
            this.lastBiomePaint = paint;
            this.lastBiomeKey = b;
            this.lastBiomeNumber = result;
         }

         return result;
      }

      private int tint(BlockPalette.Paint paint, BlockState block, Holder<Biome> biome, int x, int z) {
         if (paint.constantTint) {
            return paint.constantTintColor;
         }

         if (paint.biomeResolver != null) {
            if (this.blended != null && this.blended.isMixed(x, z)) {
               return this.blended.color(paint.biomeResolver, x, z);
            }

            Biome b = biome.value();
            if (paint.grassResolver && b.getSpecialEffects().grassColorModifier() == GrassColorModifier.SWAMP) {
               return paint.biomeResolver.getColor(b, x, z);
            }

            Map<Biome, Integer> map = this.tintByBiome.get(paint);
            if (map != null) {
               Integer cached = map.get(b);
               if (cached != null) {
                  return cached;
               }
            } else {
               map = new IdentityHashMap<>(32);
               this.tintByBiome.put(paint, map);
            }

            int color = paint.biomeResolver.getColor(b, x, z);
            map.put(b, color);
            return color;
         } else {
            this.biome = biome;
            return paint.tint.colorInWorld(block, this, this.pos.set(x, 64, z));
         }
      }

      @Override
      public int water(BlockState water, Holder<Biome> biome, int x, int z, int depth, int ground) {
         if (!(water.getBlock() instanceof LiquidBlock)) {
            ground = depth > 1 ? this.water(Blocks.WATER.defaultBlockState(), biome, x, z, depth - 1, ground) : ground;
            depth = 1;
         }

         BlockPalette.Paint paint = this.localBlock(water).top;
         if (!paint.layers.isEmpty()) {
            return paint.plainNumber;
         }

         int tint = this.tint(paint, water, biome, x, z);
         float light = (1.0F - paint.opaque) * BlockPalette.light(depth);
         ground = BlockPalette.this.paints.average(ground);
         int mixed = LandColors.pack(
            Math.round((paint.plain[0] + paint.tinted[0] * ARGB.red(tint) / 255.0F) * paint.opaque + (ground >> 10) * 255 / 31.0F * light),
            Math.round((paint.plain[1] + paint.tinted[1] * ARGB.green(tint) / 255.0F) * paint.opaque + (ground >> 5 & 31) * 255 / 31.0F * light),
            Math.round((paint.plain[2] + paint.tinted[2] * ARGB.blue(tint) / 255.0F) * paint.opaque + (ground & 31) * 255 / 31.0F * light)
         );
         return paint.clear == null ? mixed : this.through(paint, mixed);
      }

      /** Ice with its picture, and behind it what makes the average of both the mixed color. One number for each color, so no rectangle more. */
      private int through(BlockPalette.Paint paint, int mixed) {
         Int2IntOpenHashMap known = this.numbers.computeIfAbsent(paint, any -> new Int2IntOpenHashMap());
         int number = known.get(mixed);
         if (number == 0) {
            if (!BlockPalette.this.paints.isRoomy()) {
               return mixed;
            }

            number = BlockPalette.this.paints.number(List.of(paint.clear), false, 0, LandPaints.behind(mixed, paint.plain, paint.opaque), mixed);
            known.put(mixed, number);
         }

         return number;
      }

      @Override
      public int clear(BlockState water, Holder<Biome> biome, int x, int z) {
         BlockPalette.Paint paint = this.localBlock(water).top;
         if (!paint.layers.isEmpty()) {
            // Nobody looks through lava, so it has its picture like any other block.
            return paint.plainNumber;
         }

         int tint = this.tint(paint, water, biome, x, z);
         return LandColors.pack(
            Math.round(paint.plain[0] + paint.tinted[0] * ARGB.red(tint) / 255.0F),
            Math.round(paint.plain[1] + paint.tinted[1] * ARGB.green(tint) / 255.0F),
            Math.round(paint.plain[2] + paint.tinted[2] * ARGB.blue(tint) / 255.0F)
         );
      }

      @Override
      public int bedAt(int bed, int looks) {
         return Math.min(15, Math.round((bed >> 4) * BlockPalette.light(bed & 15) / BlockPalette.light(looks))) << 4 | looks;
      }

      @Override
      public int below(int color, int depth) {
         float light = BlockPalette.light(depth);
         int plain = BlockPalette.this.paints.average(color);
         return Math.round((plain >> 10) * light) << 10 | Math.round((plain >> 5 & 31) * light) << 5 | Math.round((plain & 31) * light);
      }

      @Override
      public int mean(int[] colors, int[] shares, int count) {
         int red = 0;
         int green = 0;
         int blue = 0;
         int all = 0;

         for (int i = 0; i < count; i++) {
            int color = BlockPalette.this.paints.average(colors[i]);
            red += (color >> 10) * shares[i];
            green += (color >> 5 & 31) * shares[i];
            blue += (color & 31) * shares[i];
            all += shares[i];
         }

         return (red + all / 2) / all << 10 | (green + all / 2) / all << 5 | (blue + all / 2) / all;
      }

      @Override
      public int mix(int first, int second, float share) {
         int one = BlockPalette.this.paints.average(first);
         int two = BlockPalette.this.paints.average(second);
         int red = Math.round((one >> 10) * (1.0F - share) + (two >> 10) * share);
         int green = Math.round((one >> 5 & 31) * (1.0F - share) + (two >> 5 & 31) * share);
         int blue = Math.round((one & 31) * (1.0F - share) + (two & 31) * share);
         return red << 10 | green << 5 | blue;
      }

      @Override
      public int getBlockTint(BlockPos pos, ColorResolver color) {
         return color.getColor(this.biome.value(), pos.getX(), pos.getZ());
      }

      @Override
      public CardinalLighting cardinalLighting() {
         return CardinalLighting.DEFAULT;
      }

      @Override
      public LevelLightEngine getLightEngine() {
         return LevelLightEngine.EMPTY;
      }

      @Override
      public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
         return null;
      }

      @Override
      public BlockState getBlockState(BlockPos pos) {
         return EMPTY.getBlockState(pos);
      }

      @Override
      public FluidState getFluidState(BlockPos pos) {
         return EMPTY.getFluidState(pos);
      }

      @Override
      public int getHeight() {
         return 0;
      }

      @Override
      public int getMinY() {
         return 0;
      }
   }

   private static final class TintProbe implements BlockAndTintGetter {
      int calls;
      @Nullable ColorResolver captured;
      int returnValue;

      @Override
      public int getBlockTint(BlockPos pos, ColorResolver color) {
         this.calls++;
         this.captured = color;
         return this.returnValue;
      }

      @Override
      public CardinalLighting cardinalLighting() {
         return CardinalLighting.DEFAULT;
      }

      @Override
      public LevelLightEngine getLightEngine() {
         return LevelLightEngine.EMPTY;
      }

      @Override
      public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
         return null;
      }

      @Override
      public BlockState getBlockState(BlockPos pos) {
         return EMPTY.getBlockState(pos);
      }

      @Override
      public FluidState getFluidState(BlockPos pos) {
         return EMPTY.getFluidState(pos);
      }

      @Override
      public int getHeight() {
         return 0;
      }

      @Override
      public int getMinY() {
         return 0;
      }
   }
}
