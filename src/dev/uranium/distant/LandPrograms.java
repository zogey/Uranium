package dev.uranium.distant;

import dev.uranium.Uranium;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction.CompileContext;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import org.jspecify.annotations.Nullable;

public final class LandPrograms {
   static final int WIDE = 4;
   private static final int LEFT_OUT = 9;
   private static final int LEFT_OUT_OF_CHOICE = 1;
   private static final int SLOW = 16;
   private static final int EDGE = 8;
   private static final int SAMPLES_IN_WORD = 8;
   private static final int LAYER_TABLES = 24;
   public static final int LAST_KIND = 3;
   public static final int JOB_BYTES = 48;
   static final int CHANNELS = 4;
   private static final int MOST_TEXTURES = 4;
   private static final int PAGE = MOST_TEXTURES * 4;
   private static final String XYZW = "xyzw";
   private static final String HEAD = "#version 330\n\nuniform usamplerBuffer Hashes;\nuniform samplerBuffer Layers;\nuniform samplerBuffer Heights;\nuniform samplerBuffer Origins;\nuniform samplerBuffer Curves;\n\nlayout(std140) uniform LandJob {\n\t// Columns to a side, columns with blocks to a side, how many of those there are between two samples, and where the layers begin.\n\tivec4 Sizes;\n\t// How far the corner is from the places that slow things are worked out at, in columns, the number 1, and layers to leave out.\n\tivec4 Corner;\n\t// Where the table of buildings begins.\n\tivec4 Houses;\n};\n\n#define Side Sizes.x\n#define Wide Sizes.y\n#define Part Sizes.z\n#define Phase float(Corner.x)\n#define Far (Part == 0)\n// Without this, some drivers write short loops out in full, and take many seconds to do so.\n#define Once Corner.y\n\n// Which of the pieces this pixel belongs to.\nint piece;\n\n";
   private static final String NOISE = "float squeeze(float value) {\n\tfloat inside = clamp(value, -1.0, 1.0);\n\treturn inside / 2.0 - inside * inside * inside / 24.0;\n}\n\nivec2 hashes(int table, int place) {\n\treturn ivec2(texelFetch(Hashes, table * 256 + (place & 255)).xy);\n}\n\n// One of the game's sixteen directions, times the way from a corner.\nfloat slope(int hash, vec3 way) {\n\tint kind = hash & 15;\n\tfloat first = kind < 8 ? way.x : way.y;\n\tfloat second = kind < 4 ? way.y : kind == 12 || kind == 14 ? way.x : way.z;\n\treturn ((kind & 1) == 0 ? first : -first) + ((kind & 2) == 0 ? second : -second);\n}\n\n// up is the true place upwards, which is not always the one in near.\nfloat gradient(int table, ivec3 cell, vec3 near, float up) {\n\tivec2 x = hashes(table, cell.x);\n\tivec2 left = hashes(table, x.x + cell.y);\n\tivec2 right = hashes(table, x.y + cell.y);\n\tivec2 a = hashes(table, left.x + cell.z);\n\tivec2 b = hashes(table, right.x + cell.z);\n\tivec2 c = hashes(table, left.y + cell.z);\n\tivec2 d = hashes(table, right.y + cell.z);\n\tvec3 far = near - 1.0;\n\tvec3 share = vec3(near.x, up, near.z);\n\tshare = share * share * share * (share * (share * 6.0 - 15.0) + 10.0);\n\tvec4 front = vec4(slope(a.x, near), slope(b.x, vec3(far.x, near.yz)), slope(c.x, vec3(near.x, far.y, near.z)), slope(d.x, vec3(far.xy, near.z)));\n\tvec4 back = vec4(slope(a.y, vec3(near.xy, far.z)), slope(b.y, vec3(far.x, near.y, far.z)), slope(c.y, vec3(near.x, far.yz)), slope(d.y, far));\n\tvec4 all = mix(front, back, share.z);\n\tvec2 both = mix(all.xz, all.yw, share.x);\n\treturn mix(both.x, both.y, share.y);\n}\n\n// The sum of some layers. The place upwards has been worked out before, and the terrain noise uses it in a way of its own.\nfloat noise(vec2 at, int k, vec3 shift, ivec2 layers) {\n\tfloat sum = 0.0;\n\tfor (int i = layers.x; i < layers.y; i++) {\n\t\tvec4 layer = texelFetch(Layers, Sizes.w + i);\n\t\tvec4 origin = texelFetch(Origins, piece * LAYERS + i);\n\t\tvec4 up = texelFetch(Heights, i * SAMPLES + k);\n\t\tvec3 way = shift * layer.y;\n\t\tivec3 cell = ivec3(origin.x, up.x, origin.z);\n\t\tif (layer.w < 0.0) {\n\t\t\t// This one gets its numbers in another order, and has no height.\n\t\t\tvec2 place = origin.yw + at.yx * layer.x;\n\t\t\tvec2 whole = floor(place);\n\t\t\tvec3 near = vec3(place - whole, up.y);\n\t\t\tsum += layer.z * gradient(int(-1.0 - layer.w), cell.xzy + ivec3(whole, 0), near, near.y);\n\t\t\tcontinue;\n\t\t}\n\n\t\tvec3 place = vec3(origin.y + at.x * layer.x, up.y, origin.w + at.y * layer.x) + way;\n\t\tvec3 whole = floor(place);\n\t\tvec3 near = vec3(place.x - whole.x, up.z + way.y - whole.y, place.z - whole.z);\n\t\tsum += layer.z * gradient(int(layer.w), cell + ivec3(whole), near, place.y - whole.y);\n\t}\n\n\treturn sum;\n}\n\n// Two noises, and a third that chooses between them. Most places get one of the two and not a mixture.\nfloat terrain(vec2 at, int k, ivec2 low, ivec2 high, ivec2 choice) {\n\tfloat share = 0.5;\n\tvec3 found = vec3(0.0);\n\tfor (int i = 0; i < 3 * Once; i++) {\n\t\tif (i == 0 || (i == 1 ? share < 1.0 : share > 0.0)) {\n\t\t\tfound[i] = noise(at, k, vec3(0.0), (i == 0 ? choice : i == 1 ? low : high) + ivec2(i == 0 ? Corner.w : Corner.z, 0));\n\t\t\tshare = found.x + 0.5;\n\t\t}\n\t}\n\n\treturn mix(found.y, found.z, clamp(share, 0.0, 1.0));\n}\n\n";
   private static final String VERTEX = "#version 330\n\nvoid main() {\n\tgl_Position = vec4(gl_VertexIndex == 1 ? 3.0 : -1.0, gl_VertexIndex == 2 ? 3.0 : -1.0, 0.0, 1.0);\n}\n";
   private final List<DensityFunction> close = new ArrayList<>();
   private final int wanted;
   private final NoiseTables tables;
   private final CurveTable curves = new CurveTable();
   private final int samples;
   private final String columns;
   private final String density;
   private final String blocks;
   private final String surface;
   private final int minY;
   private final int height;
   private final int tall;

   private LandPrograms(RandomState state, LandLattice.Ground ground, DensityFunction guess, Collection<DensityFunction> climate, int minY, int height) {
      if (!ground.known() || ground.wide() != 4) {
         throw new UnsupportedOperationException("Ground of a kind that is not known");
      }

      this.minY = minY;
      this.height = height;
      this.tall = ground.tall();
      this.samples = height / this.tall + 1;
      this.tables = new NoiseTables(minY, this.samples, this.tall);
      this.wanted = climate.size() + 1;
      this.close.add(FormulaWriter.inline(guess));
      this.close.addAll(climate);
      CompileContext context = state.densityFunctionCompiler.context;
      this.density = this.density(new FormulaWriter(context, this.tables, this.curves, 4), ground);
      String tunnels = tunnels(new FormulaWriter(context, this.tables, this.curves, 4), ground.noodles());
      this.blocks = blocks(tunnels, ground.noodles() != null, ground.squeezed());
      this.surface = surface(tunnels, ground.noodles() != null);
      this.columns = this.allColumns(context);
   }

   /** If the card can't help, the log names everything that is missing in the numbers of a column, and not only the first of it. */
   private String allColumns(CompileContext context) {
      try {
         return this.columns(new FormulaWriter(context, this.tables, this.curves, 4));
      } catch (UnsupportedOperationException e) {
         Set<String> missing = new LinkedHashSet<>();
         missing.add(e.getMessage());

         for (DensityFunction function : this.close) {
            try {
               new FormulaWriter(context, this.tables, this.curves, 4).new Block(null, null, null).write(function);
            } catch (UnsupportedOperationException other) {
               missing.add(other.getMessage());
            }
         }

         throw new UnsupportedOperationException(String.join("; ", missing));
      }
   }

   static @Nullable LandPrograms of(
      RandomState state, LandLattice.Ground ground, DensityFunction guess, Collection<DensityFunction> climate, int minY, int height
   ) {
      try {
         return new LandPrograms(state, ground, guess, climate, minY, height);
      } catch (UnsupportedOperationException e) {
         Uranium.LOGGER.info("The graphics card can't help with this land: {}", e.getMessage());
         return null;
      }
   }

   private String finish(String text) {
      // Blocks go into words of 64. Where the world ends inside of one, there is only air above its top, whatever the ground would be there.
      boolean even = this.height % 64 == 0;
      return text.replace("TOP", even ? "" : "\tif (k >= SAMPLES - 1) {\n\t\tresult0 = vec4(0.0);\n\t\treturn;\n\t}\n\n")
         .replace("MOST", even ? "4 * APART" : "min(4 * APART, SAMPLES - 1 - k)")
         .replace("ROWS", Integer.toString(2 * this.words()))
         .replace("CURVES", this.curves.functions())
         .replace("LAYERS", Integer.toString(this.tables.count()))
         .replace("SAMPLES", Integer.toString(this.samples))
         .replace("TALL", Integer.toString(this.tall))
         .replace("APART", Integer.toString(8 / this.tall))
         .replace("LOWEST", Integer.toString(this.minY))
         .replace("NOTHING", "(-32768)");
   }

   private static String outputs(int textures) {
      StringBuilder text = new StringBuilder();

      for (int i = 0; i < textures; i++) {
         text.append("layout(location = ").append(i).append(") out vec4 result").append(i).append(";\n");
      }

      return text.append('\n').toString();
   }

   private static int textures(int numbers) {
      return Math.min(MOST_TEXTURES, Math.ceilDiv(numbers, 4));
   }

   private String columns(FormulaWriter writer) {
      int textures = textures(this.close.size());
      FormulaWriter.Block main = writer.new Block(null, null, null);
      StringBuilder results = new StringBuilder();

      for (int page = 0; page < this.pages(); page++) {
         List<DensityFunction> here = this.close.subList(page * PAGE, Math.min(this.close.size(), (page + 1) * PAGE));
         FormulaWriter.Block block = this.pages() == 1 ? main : main.inside();
         block.prepareCurves(here);
         StringBuilder values = new StringBuilder();

         for (int i = 0; i < here.size(); i++) {
            values.append("result").append(i / 4).append('.').append("xyzw".charAt(i % 4)).append(" = ").append(block.write(here.get(i))).append(";\n");
         }

         results.append(this.pages() == 1 ? values : "if (page == " + page + ") {\n" + block.code() + values + "}\n");
      }

      StringBuilder empty = new StringBuilder();

      for (int i = 0; i < textures; i++) {
         empty.append("result").append(i).append(" = vec4(0.0);\n");
      }

      return "#version 330\n\nuniform usamplerBuffer Hashes;\nuniform samplerBuffer Layers;\nuniform samplerBuffer Heights;\nuniform samplerBuffer Origins;\nuniform samplerBuffer Curves;\n\nlayout(std140) uniform LandJob {\n\t// Columns to a side, columns with blocks to a side, how many of those there are between two samples, and where the layers begin.\n\tivec4 Sizes;\n\t// How far the corner is from the places that slow things are worked out at, in columns, the number 1, and layers to leave out.\n\tivec4 Corner;\n\t// Where the table of buildings begins.\n\tivec4 Houses;\n};\n\n#define Side Sizes.x\n#define Wide Sizes.y\n#define Part Sizes.z\n#define Phase float(Corner.x)\n#define Far (Part == 0)\n// Without this, some drivers write short loops out in full, and take many seconds to do so.\n#define Once Corner.y\n\n// Which of the pieces this pixel belongs to.\nint piece;\n\n"
         + outputs(textures)
         + "float squeeze(float value) {\n\tfloat inside = clamp(value, -1.0, 1.0);\n\treturn inside / 2.0 - inside * inside * inside / 24.0;\n}\n\nivec2 hashes(int table, int place) {\n\treturn ivec2(texelFetch(Hashes, table * 256 + (place & 255)).xy);\n}\n\n// One of the game's sixteen directions, times the way from a corner.\nfloat slope(int hash, vec3 way) {\n\tint kind = hash & 15;\n\tfloat first = kind < 8 ? way.x : way.y;\n\tfloat second = kind < 4 ? way.y : kind == 12 || kind == 14 ? way.x : way.z;\n\treturn ((kind & 1) == 0 ? first : -first) + ((kind & 2) == 0 ? second : -second);\n}\n\n// up is the true place upwards, which is not always the one in near.\nfloat gradient(int table, ivec3 cell, vec3 near, float up) {\n\tivec2 x = hashes(table, cell.x);\n\tivec2 left = hashes(table, x.x + cell.y);\n\tivec2 right = hashes(table, x.y + cell.y);\n\tivec2 a = hashes(table, left.x + cell.z);\n\tivec2 b = hashes(table, right.x + cell.z);\n\tivec2 c = hashes(table, left.y + cell.z);\n\tivec2 d = hashes(table, right.y + cell.z);\n\tvec3 far = near - 1.0;\n\tvec3 share = vec3(near.x, up, near.z);\n\tshare = share * share * share * (share * (share * 6.0 - 15.0) + 10.0);\n\tvec4 front = vec4(slope(a.x, near), slope(b.x, vec3(far.x, near.yz)), slope(c.x, vec3(near.x, far.y, near.z)), slope(d.x, vec3(far.xy, near.z)));\n\tvec4 back = vec4(slope(a.y, vec3(near.xy, far.z)), slope(b.y, vec3(far.x, near.y, far.z)), slope(c.y, vec3(near.x, far.yz)), slope(d.y, far));\n\tvec4 all = mix(front, back, share.z);\n\tvec2 both = mix(all.xz, all.yw, share.x);\n\treturn mix(both.x, both.y, share.y);\n}\n\n// The sum of some layers. The place upwards has been worked out before, and the terrain noise uses it in a way of its own.\nfloat noise(vec2 at, int k, vec3 shift, ivec2 layers) {\n\tfloat sum = 0.0;\n\tfor (int i = layers.x; i < layers.y; i++) {\n\t\tvec4 layer = texelFetch(Layers, Sizes.w + i);\n\t\tvec4 origin = texelFetch(Origins, piece * LAYERS + i);\n\t\tvec4 up = texelFetch(Heights, i * SAMPLES + k);\n\t\tvec3 way = shift * layer.y;\n\t\tivec3 cell = ivec3(origin.x, up.x, origin.z);\n\t\tif (layer.w < 0.0) {\n\t\t\t// This one gets its numbers in another order, and has no height.\n\t\t\tvec2 place = origin.yw + at.yx * layer.x;\n\t\t\tvec2 whole = floor(place);\n\t\t\tvec3 near = vec3(place - whole, up.y);\n\t\t\tsum += layer.z * gradient(int(-1.0 - layer.w), cell.xzy + ivec3(whole, 0), near, near.y);\n\t\t\tcontinue;\n\t\t}\n\n\t\tvec3 place = vec3(origin.y + at.x * layer.x, up.y, origin.w + at.y * layer.x) + way;\n\t\tvec3 whole = floor(place);\n\t\tvec3 near = vec3(place.x - whole.x, up.z + way.y - whole.y, place.z - whole.z);\n\t\tsum += layer.z * gradient(int(layer.w), cell + ivec3(whole), near, place.y - whole.y);\n\t}\n\n\treturn sum;\n}\n\n// Two noises, and a third that chooses between them. Most places get one of the two and not a mixture.\nfloat terrain(vec2 at, int k, ivec2 low, ivec2 high, ivec2 choice) {\n\tfloat share = 0.5;\n\tvec3 found = vec3(0.0);\n\tfor (int i = 0; i < 3 * Once; i++) {\n\t\tif (i == 0 || (i == 1 ? share < 1.0 : share > 0.0)) {\n\t\t\tfound[i] = noise(at, k, vec3(0.0), (i == 0 ? choice : i == 1 ? low : high) + ivec2(i == 0 ? Corner.w : Corner.z, 0));\n\t\t\tshare = found.x + 0.5;\n\t\t}\n\t}\n\n\treturn mix(found.y, found.z, clamp(share, 0.0, 1.0));\n}\n\nCURVES"
         + writer.functions()
         + "void main() {\nivec2 pixel = ivec2(gl_FragCoord.xy);\npiece = pixel.y / Side;\nint page = pixel.x / Side;\nvec2 at = vec2(pixel.y % Side, pixel.x % Side);\n"
         + main.code()
         + empty
         + results
         + "}\n";
   }

   private String density(FormulaWriter writer, LandLattice.Ground ground) {
      FormulaWriter.Block main = writer.new Block(null, "height", function -> {
         if (!this.close.contains(function)) {
            this.close.add(function);
         }

         int ix = this.close.indexOf(function);
         return "column" + ix / 4 + "." + "xyzw".charAt(ix % 4);
      });
      main.line("result0 = vec4(" + main.write(ground.rock()) + ", 0.0, 0.0, 1.0);");
      List<DensityFunction> noises = ground.noodles() == null ? List.of() : ground.noodles().inputs();
      if (noises.size() > 4) {
         throw new UnsupportedOperationException(noises.size() + " noises for tunnels are too many");
      }

      main.line("result1 = vec4(0.0);");

      for (int i = 0; i < noises.size(); i++) {
         main.line("result1." + "xyzw".charAt(i) + " = " + main.write(noises.get(i)) + ";");
      }

      StringBuilder samplers = new StringBuilder();
      StringBuilder reads = new StringBuilder();

      for (int i = 0; i < textures(this.close.size()); i++) {
         samplers.append("uniform sampler2D Columns").append(i).append(";\n");
      }

      for (int i = 0; i < Math.ceilDiv(this.close.size(), 4); i++) {
         reads.append("vec4 column").append(i).append(" = texelFetch(Columns").append(i % MOST_TEXTURES);
         reads.append(", ivec2(pixel.x / SAMPLES + ").append(i / MOST_TEXTURES).append(" * Side, pixel.y), 0);\n");
      }

      return "#version 330\n\nuniform usamplerBuffer Hashes;\nuniform samplerBuffer Layers;\nuniform samplerBuffer Heights;\nuniform samplerBuffer Origins;\nuniform samplerBuffer Curves;\n\nlayout(std140) uniform LandJob {\n\t// Columns to a side, columns with blocks to a side, how many of those there are between two samples, and where the layers begin.\n\tivec4 Sizes;\n\t// How far the corner is from the places that slow things are worked out at, in columns, the number 1, and layers to leave out.\n\tivec4 Corner;\n\t// Where the table of buildings begins.\n\tivec4 Houses;\n};\n\n#define Side Sizes.x\n#define Wide Sizes.y\n#define Part Sizes.z\n#define Phase float(Corner.x)\n#define Far (Part == 0)\n// Without this, some drivers write short loops out in full, and take many seconds to do so.\n#define Once Corner.y\n\n// Which of the pieces this pixel belongs to.\nint piece;\n\n"
         + samplers
         + outputs(2)
         + "float squeeze(float value) {\n\tfloat inside = clamp(value, -1.0, 1.0);\n\treturn inside / 2.0 - inside * inside * inside / 24.0;\n}\n\nivec2 hashes(int table, int place) {\n\treturn ivec2(texelFetch(Hashes, table * 256 + (place & 255)).xy);\n}\n\n// One of the game's sixteen directions, times the way from a corner.\nfloat slope(int hash, vec3 way) {\n\tint kind = hash & 15;\n\tfloat first = kind < 8 ? way.x : way.y;\n\tfloat second = kind < 4 ? way.y : kind == 12 || kind == 14 ? way.x : way.z;\n\treturn ((kind & 1) == 0 ? first : -first) + ((kind & 2) == 0 ? second : -second);\n}\n\n// up is the true place upwards, which is not always the one in near.\nfloat gradient(int table, ivec3 cell, vec3 near, float up) {\n\tivec2 x = hashes(table, cell.x);\n\tivec2 left = hashes(table, x.x + cell.y);\n\tivec2 right = hashes(table, x.y + cell.y);\n\tivec2 a = hashes(table, left.x + cell.z);\n\tivec2 b = hashes(table, right.x + cell.z);\n\tivec2 c = hashes(table, left.y + cell.z);\n\tivec2 d = hashes(table, right.y + cell.z);\n\tvec3 far = near - 1.0;\n\tvec3 share = vec3(near.x, up, near.z);\n\tshare = share * share * share * (share * (share * 6.0 - 15.0) + 10.0);\n\tvec4 front = vec4(slope(a.x, near), slope(b.x, vec3(far.x, near.yz)), slope(c.x, vec3(near.x, far.y, near.z)), slope(d.x, vec3(far.xy, near.z)));\n\tvec4 back = vec4(slope(a.y, vec3(near.xy, far.z)), slope(b.y, vec3(far.x, near.y, far.z)), slope(c.y, vec3(near.x, far.yz)), slope(d.y, far));\n\tvec4 all = mix(front, back, share.z);\n\tvec2 both = mix(all.xz, all.yw, share.x);\n\treturn mix(both.x, both.y, share.y);\n}\n\n// The sum of some layers. The place upwards has been worked out before, and the terrain noise uses it in a way of its own.\nfloat noise(vec2 at, int k, vec3 shift, ivec2 layers) {\n\tfloat sum = 0.0;\n\tfor (int i = layers.x; i < layers.y; i++) {\n\t\tvec4 layer = texelFetch(Layers, Sizes.w + i);\n\t\tvec4 origin = texelFetch(Origins, piece * LAYERS + i);\n\t\tvec4 up = texelFetch(Heights, i * SAMPLES + k);\n\t\tvec3 way = shift * layer.y;\n\t\tivec3 cell = ivec3(origin.x, up.x, origin.z);\n\t\tif (layer.w < 0.0) {\n\t\t\t// This one gets its numbers in another order, and has no height.\n\t\t\tvec2 place = origin.yw + at.yx * layer.x;\n\t\t\tvec2 whole = floor(place);\n\t\t\tvec3 near = vec3(place - whole, up.y);\n\t\t\tsum += layer.z * gradient(int(-1.0 - layer.w), cell.xzy + ivec3(whole, 0), near, near.y);\n\t\t\tcontinue;\n\t\t}\n\n\t\tvec3 place = vec3(origin.y + at.x * layer.x, up.y, origin.w + at.y * layer.x) + way;\n\t\tvec3 whole = floor(place);\n\t\tvec3 near = vec3(place.x - whole.x, up.z + way.y - whole.y, place.z - whole.z);\n\t\tsum += layer.z * gradient(int(layer.w), cell + ivec3(whole), near, place.y - whole.y);\n\t}\n\n\treturn sum;\n}\n\n// Two noises, and a third that chooses between them. Most places get one of the two and not a mixture.\nfloat terrain(vec2 at, int k, ivec2 low, ivec2 high, ivec2 choice) {\n\tfloat share = 0.5;\n\tvec3 found = vec3(0.0);\n\tfor (int i = 0; i < 3 * Once; i++) {\n\t\tif (i == 0 || (i == 1 ? share < 1.0 : share > 0.0)) {\n\t\t\tfound[i] = noise(at, k, vec3(0.0), (i == 0 ? choice : i == 1 ? low : high) + ivec2(i == 0 ? Corner.w : Corner.z, 0));\n\t\t\tshare = found.x + 0.5;\n\t\t}\n\t}\n\n\treturn mix(found.y, found.z, clamp(share, 0.0, 1.0));\n}\n\nCURVES"
         + writer.functions()
         + "void main() {\nivec2 pixel = ivec2(gl_FragCoord.xy);\npiece = pixel.y / Side;\nvec2 at = vec2(pixel.y % Side, pixel.x / SAMPLES);\nint k = pixel.x % SAMPLES;\nfloat height = float(LOWEST + k * TALL);\n"
         + reads
         + main.code()
         + "}\n";
   }

   private static String tunnels(FormulaWriter writer, @Nullable Noodles noodles) {
      if (noodles == null) {
         return "";
      }

      FormulaWriter.Block body = writer.new Block(null, "none", null);
      List<UpscaleFunction> noises = noodles.noises();

      for (int i = 0; i < noises.size(); i++) {
         body.know(noises.get(i), "noises." + "xyzw".charAt(i));
      }

      String value = body.write(noodles.function());
      return writer.functions() + "float tunnels(vec4 noises) {\n" + body.code() + "return " + value + ";\n}\n\n";
   }

   private static String surface(String tunnels, boolean hasTunnels) {
      return "#version 330\n\nuniform usamplerBuffer Hashes;\nuniform samplerBuffer Layers;\nuniform samplerBuffer Heights;\nuniform samplerBuffer Origins;\nuniform samplerBuffer Curves;\n\nlayout(std140) uniform LandJob {\n\t// Columns to a side, columns with blocks to a side, how many of those there are between two samples, and where the layers begin.\n\tivec4 Sizes;\n\t// How far the corner is from the places that slow things are worked out at, in columns, the number 1, and layers to leave out.\n\tivec4 Corner;\n\t// Where the table of buildings begins.\n\tivec4 Houses;\n};\n\n#define Side Sizes.x\n#define Wide Sizes.y\n#define Part Sizes.z\n#define Phase float(Corner.x)\n#define Far (Part == 0)\n// Without this, some drivers write short loops out in full, and take many seconds to do so.\n#define Once Corner.y\n\n// Which of the pieces this pixel belongs to.\nint piece;\n\nuniform sampler2D Density;\nuniform sampler2D Tunnels;\n\n"
         + outputs(1)
         + tunnels
         + "void main() {\n\tivec2 lowest = ivec2(int(gl_FragCoord.x) * SAMPLES, int(gl_FragCoord.y));\n\tresult0 = vec4(NOTHING);\n\tfloat above = texelFetch(Density, lowest + ivec2(SAMPLES - 1, 0), 0).x;\n\tfor (int k = SAMPLES - 2; k >= 0; k--) {\n\t\tivec2 at = lowest + ivec2(k, 0);\n\t\tfloat below = texelFetch(Density, at, 0).x;\n\t\tfor (int y = TALL - 1; y >= 0 && (below > 0.0 || above > 0.0); y--) {\n\t\t\tif (mix(below, above, float(y) / float(TALL)) > 0.0"
         + (hasTunnels ? " && tunnels(mix(texelFetch(Tunnels, at - ivec2(k % APART, 0), 0), texelFetch(Tunnels, at + ivec2(APART - k % APART, 0), 0), float(k % APART * TALL + y) / 8.0)) > 0.0" : "")
         + ") {\n\t\t\t\tresult0 = vec4(LOWEST + k * TALL + y);\n\t\t\t\treturn;\n\t\t\t}\n\t\t}\n\n\t\tabove = below;\n\t}\n}\n";
   }

   private static String houses() {
      return "// How much denser buildings make the ground, for 32 blocks above each other. Returns whether there are any.\nbool build(vec2 at, float lowest, inout vec4 more[8]) {\n\tbool found = false;\n\tvec2 part = texelFetch(Origins, Houses.x + piece).xy;\n\tfor (int i = int(part.x); i < int(part.y); i++) {\n\t\tvec4 place = texelFetch(Origins, Houses.x + 2 * i);\n\t\tvec4 heights = texelFetch(Origins, Houses.x + 2 * i + 1);\n\t\tvec2 way = max(vec2(0.0), max(place.xy - at, at - place.zw));\n\t\tif (max(way.x, way.y) >= 12.0 || heights.x - 12.0 > lowest + 31.0 || heights.z + 12.0 < lowest) {\n\t\t\tcontinue;\n\t\t}\n\n\t\tfound = true;\n\t\tfor (int j = 0; j < 8 * Once; j++) {\n\t\t\tvec4 y = lowest + float(j * 4) + vec4(0.0, 1.0, 2.0, 3.0);\n\t\t\tvec4 up = y - heights.y;\n\t\t\tvec4 beside = max(vec4(0.0), max((heights.w == BOX ? heights.y : heights.x) - y, y - heights.z));\n\t\t\tif (heights.w == BURY) {\n\t\t\t\tmore[j] += max(vec4(0.0), 1.0 - sqrt(dot(way, way) + up * up / 4.0) / 6.0);\n\t\t\t} else if (heights.w == AROUND) {\n\t\t\t\tmore[j] += 0.8 * max(vec4(0.0), 1.0 - sqrt(dot(way, way) + beside * beside) / 12.0);\n\t\t\t} else {\n\t\t\t\tvec4 away = heights.w == BOX ? beside : up;\n\t\t\t\tvec4 middle = up + 0.5;\n\t\t\t\tvec4 value = -middle * inversesqrt((dot(way, way) + middle * middle) / 2.0) / 2.0 * exp(-(dot(way, way) + (away + 0.5) * (away + 0.5)) / 16.0);\n\t\t\t\tmore[j] += (heights.w == PATH ? 0.4 : 0.8) * value * step(-12.0, away) * step(away, vec4(11.0));\n\t\t\t}\n\t\t}\n\t}\n\n\treturn found;\n}\n\n"
         .replace("BURY", number(TerrainAdjustment.BURY.ordinal()))
         .replace("AROUND", number(TerrainAdjustment.ENCAPSULATE.ordinal()))
         .replace("BOX", number(TerrainAdjustment.BEARD_BOX.ordinal()))
         .replace("PATH", number(TerrainAdjustment.values().length));
   }

   private static String number(int value) {
      return value + ".0";
   }

   private static String blocks(String tunnels, boolean hasTunnels, boolean squeezed) {
      return "#version 330\n\nuniform usamplerBuffer Hashes;\nuniform samplerBuffer Layers;\nuniform samplerBuffer Heights;\nuniform samplerBuffer Origins;\nuniform samplerBuffer Curves;\n\nlayout(std140) uniform LandJob {\n\t// Columns to a side, columns with blocks to a side, how many of those there are between two samples, and where the layers begin.\n\tivec4 Sizes;\n\t// How far the corner is from the places that slow things are worked out at, in columns, the number 1, and layers to leave out.\n\tivec4 Corner;\n\t// Where the table of buildings begins.\n\tivec4 Houses;\n};\n\n#define Side Sizes.x\n#define Wide Sizes.y\n#define Part Sizes.z\n#define Phase float(Corner.x)\n#define Far (Part == 0)\n// Without this, some drivers write short loops out in full, and take many seconds to do so.\n#define Once Corner.y\n\n// Which of the pieces this pixel belongs to.\nint piece;\n\nuniform sampler2D Density;\nuniform sampler2D Tunnels;\n\n"
         + outputs(1)
         + tunnels
         + houses()
         + """
            float squeeze(float value) {
            	float inside = clamp(value, -1.0, 1.0);
            	return inside / 2.0 - inside * inside * inside / 24.0;
            }

            // The samples around a cell of four blocks to a side.
            mat4 around(sampler2D samples, ivec2 corner, int k) {
            	ivec2 from = ivec2(k + SAMPLES * corner.y, corner.x);
            	ivec2 right = ivec2(SAMPLES, 0);
            	ivec2 down = ivec2(0, 1);
            	return mat4(texelFetch(samples, from, 0), texelFetch(samples, from + down, 0), texelFetch(samples, from + right, 0), texelFetch(samples, from + right + down, 0));
            }

            void main() {
            	ivec2 pixel = ivec2(gl_FragCoord.xy);
            	int rows = ROWS;
            	ivec2 column = ivec2(pixel.y % Wide, pixel.x / rows);
            	ivec2 corner = column / Part;
            	// A column is ground where at least half of its blocks are, see LandLattice.isMostlySolid.
            	int side = 4 / Part;
            	int needed = max(1, side * side / 2);
            	vec4 shares[16];
            	for (int i = 0; i < side * side; i++) {
            		vec2 share = vec2((column - corner * Part) * side + ivec2(i / side, i % side)) / 4.0;
            		shares[i] = vec4((1.0 - share.x) * (1.0 - share.y), share.x * (1.0 - share.y), (1.0 - share.x) * share.y, share.x * share.y);
            	}

            	piece = pixel.y / Wide;
            	corner.x += piece * Side;
            	int k = pixel.x % rows * 4 * APART;
            TOP	vec4 more[8] = vec4[8](vec4(0.0), vec4(0.0), vec4(0.0), vec4(0.0), vec4(0.0), vec4(0.0), vec4(0.0), vec4(0.0));
            	bool built = build(vec2(column * side) + 0.5 * float(side - 1), float(LOWEST + k * TALL), more);
            	vec4 result = vec4(0.0);
            	vec4 below = transpose(around(Density, corner, k))[0];
            	for (int i = 0; i < MOST; i++) {
            		vec4 above = transpose(around(Density, corner, k + i + 1))[0];
            		if (any(greaterThan(below, vec4(0.0))) || any(greaterThan(above, vec4(0.0))) || built) {
            """
         + (
            !hasTunnels
               ? ""
               : """
            			mat4 noisesBelow = around(Tunnels, corner, k + i - i % APART);
            			mat4 noisesAbove = around(Tunnels, corner, k + i - i % APART + APART);
            """
         )
         + """
            			float bits = 0.0;
            			float bit = i % APART == 0 ? 1.0 : 16.0;
            			for (int y = 0; y < TALL; y++) {
            				vec4 rock = mix(below, above, float(y) / float(TALL));
            				int missing = needed;
            				for (int j = 0; j < side * side && missing > 0; j++) {
            					float value = dot(rock, shares[j]);
            					if ((built ? VALUE + more[(i * TALL + y) / 4][y % 4] : value) > 0.0SOLID) {
            						missing--;
            					}
            				}

            				if (missing == 0) {
            					bits += bit;
            				}

            				bit *= 2.0;
            			}

            			result[i / APART] += bits / 255.0;
            		}

            		below = above;
            	}

            	result0 = result;
            }
            """
            .replace("VALUE", squeezed ? "squeeze(value)" : "value")
            .replace("SOLID", hasTunnels ? " && tunnels(mix(noisesBelow * shares[j], noisesAbove * shares[j], float(i % APART * TALL + y) / 8.0)) > 0.0" : "");
   }

   public static String vertex() {
      return "#version 330\n\nvoid main() {\n\tgl_Position = vec4(gl_VertexIndex == 1 ? 3.0 : -1.0, gl_VertexIndex == 2 ? 3.0 : -1.0, 0.0, 1.0);\n}\n";
   }

   public String columns() {
      return this.finish(this.columns);
   }

   public String density() {
      return this.finish(this.density);
   }

   public String blocks() {
      return this.finish(this.blocks);
   }

   public String surface() {
      return this.finish(this.surface);
   }

   public int columnTextures() {
      return textures(this.close.size());
   }

   /** The game draws into four textures at once at most. More numbers go beside each other. */
   public int pages() {
      return Math.ceilDiv(this.close.size(), PAGE);
   }

   public int resultTextures() {
      return textures(this.wanted);
   }

   public void writeJob(ByteBuffer out, int level, int pieces) {
      boolean far = level > 2;
      out.putInt(side(level)).putInt(wide(level)).putInt(far ? 0 : 4 >> level).putInt(far ? (level - 2) * this.layers() : 0);
      out.putInt(far ? 0 : 2).putInt(1).putInt(far ? 9 : 0).putInt(far ? 1 : 0);
      out.putInt(pieces * this.layers()).putInt(0).putInt(0).putInt(0);
   }

   public static boolean isFar(int level) {
      return level > 2;
   }

   public static int side(int level) {
      return isFar(level) ? 34 : ((32 << level) + 16) / 4 + 1;
   }

   public static int wide(int level) {
      return isFar(level) ? 0 : 32 + 2 * LandBlocks.margin(level);
   }

   public int rows(int level) {
      return isFar(level) ? 1 : 2 * this.words();
   }

   public static int lastSide(int level) {
      return isFar(level) ? 34 : wide(level);
   }

   static int firstBlock(int level, int corner) {
      return isFar(level) ? corner - (1 << level) + (1 << level >> 1) : corner - 8;
   }

   public static int columnBytes(int level) {
      return side(level) * side(level) * 4 * 4;
   }

   public int bytes(int level) {
      return this.resultTextures() * columnBytes(level) + lastSide(level) * lastSide(level) * this.rows(level) * 4;
   }

   int words() {
      return Math.ceilDiv(this.height, 64);
   }

   public int samples() {
      return this.samples;
   }

   public int layers() {
      return this.tables.count();
   }

   public int hashBytes() {
      return this.tables.hashBytes();
   }

   public void writeHashes(ByteBuffer out) {
      this.tables.writeHashes(out);
   }

   public int layerEntries() {
      return 24 * this.layers();
   }

   public void writeLayers(FloatBuffer out) {
      for (int i = 0; i < 24; i++) {
         this.tables.writeLayers(out, i == 0 ? 4 : 1 << i + 2);
      }
   }

   public void writeHeights(FloatBuffer out) {
      this.tables.writeHeights(out);
   }

   public int curves() {
      return this.curves.count();
   }

   public void writeCurves(FloatBuffer out) {
      this.curves.write(out);
   }

   public static float[] houses(List<float[]> houses) {
      int at = Math.ceilDiv(houses.size(), 2);
      int all = at * 2 * 4 + houses.stream().mapToInt(numbersx -> numbersx.length).sum();
      float[] result = new float[all];

      for (int i = 0; i < houses.size(); i++) {
         float[] numbers = houses.get(i);
         result[i * 4] = at;
         System.arraycopy(numbers, 0, result, at * 2 * 4, numbers.length);
         at += numbers.length / 8;
         result[i * 4 + 1] = at;
      }

      return result;
   }

   public void writeOrigins(FloatBuffer out, LandTile tile) {
      this.tables.writeOrigins(out, firstBlock(tile.level, tile.x), firstBlock(tile.level, tile.z));
   }
}
