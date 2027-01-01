package dev.uranium.client.entity;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.uranium.Uranium;
import dev.uranium.client.vertex.DirectVertices;
import dev.uranium.compat.Additions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.gui.font.glyphs.BakedSheetGlyph;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.AbstractSignRenderer;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.world.level.block.entity.SignText;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * terrain.sign_letters: one side of a sign. It is handed in as if it were a single line and keeps the corners of its letters, in the order the letters write them.
 * It hangs on the game's SignText, which never changes: other words, another dye or glow make a new one. The game's own lines are asked for in every frame, so the word
 * filter counts at once. Color and outline are compared, a font that is read anew (resource pack, options of the font, language) counts for all. Place and light belong to each frame.
 * Only the render thread comes here.
 */
public final class SignLetters implements FormattedCharSequence {
   /** Stands for the light while the letters are written down. No real one has these bits. */
   private static final int ANY_LIGHT = 0x5A5A3C3C;
   private static final Vector3f CORNER = new Vector3f();
   private static boolean on = true;
   private static @Nullable Boolean signsAreTheGames;
   /** Counts how often letters were made anew. */
   private static int fonts;
   private final FormattedCharSequence[] lines;
   private final int lineHeight;
   private final FormattedCharSequence[] asLines = new FormattedCharSequence[]{this};
   /** Letters with §k are others in every frame. */
   private final boolean random;
   private int madeWith = -1;
   private int color;
   private int outline;
   /** Null: something else than letters of a font is in it, a player's head for example. That may change at any time. */
   private @Nullable List<Run> runs;

   private SignLetters(FormattedCharSequence[] lines, int lineHeight) {
      this.lines = lines;
      this.lineHeight = lineHeight;
      boolean[] found = new boolean[1];
      this.accept((position, style, codepoint) -> {
         found[0] |= style.isObfuscated();
         return true;
      });
      this.random = found[0];
   }

   /** Only between two frames. */
   public static void use(boolean on) {
      SignLetters.on = on;
   }

   public static void fontsChanged() {
      fonts++;
   }

   /** What the sign hands in: its kept letters as one line, or the game's lines if this part has to stay out of it. */
   public static FormattedCharSequence[] of(SignText text, FormattedCharSequence[] lines, int lineHeight, SubmitNodeCollector collector) {
      // A collector of another mod would take all four lines for one.
      if (!on || collector.getClass() != SubmitNodeStorage.class || !signsAreTheGames()) {
         return lines;
      }

      Holder holder = (Holder)text;
      SignLetters kept = holder.uranium$letters();
      if (kept == null || kept.lines != lines || kept.lineHeight != lineHeight) {
         kept = new SignLetters(lines, lineHeight);
         holder.uranium$keepLetters(kept);
      }

      return kept.random || kept.madeWith == fonts && kept.runs == null ? lines : kept.asLines;
   }

   /** What another mod changes about letters or signs may depend on anything, on the time for example. Then every letter is made anew, as in the game. */
   private static boolean signsAreTheGames() {
      if (signsAreTheGames == null) {
         List<Class<?>> all = new ArrayList<>(List.of(AbstractSignRenderer.class, SignText.class, TextFeatureRenderer.class, Font.class, StringSplitter.class, BakedSheetGlyph.class));
         all.addAll(List.of(TextFeatureRenderer.class.getDeclaredClasses()));
         all.addAll(List.of(Font.class.getDeclaredClasses()));
         all.addAll(List.of(BakedSheetGlyph.class.getDeclaredClasses()));
         signsAreTheGames = all.stream().noneMatch(Additions::byOthers);
         if (!signsAreTheGames) {
            Uranium.LOGGER.info("Another mod changes how signs or letters are drawn, so terrain.sign_letters does nothing");
         }
      }

      return signsAreTheGames;
   }

   @Override
   public boolean accept(FormattedCharSink output) {
      for (FormattedCharSequence line : this.lines) {
         line.accept(output);
      }

      return true;
   }

   /** False: it can't be kept, and the game has to draw its lines. */
   public boolean draw(Font font, Matrix4fc pose, int light, int color, int outline, Function<RenderType, VertexConsumer> builders) {
      if (this.madeWith != fonts || this.color != color || this.outline != outline) {
         Writer writer = new Writer();
         this.eachLine(font, color, outline, text -> writeDown(font, text, writer));
         this.runs = writer.other ? null : writer.finished();
         this.madeWith = fonts;
         this.color = color;
         this.outline = outline;
      }

      if (this.runs == null) {
         return false;
      }

      for (Run run : this.runs) {
         run.draw(pose, light, builders.apply(run.type));
      }

      return true;
   }

   /** The lines as AbstractSignRenderer.submitSignText hands them in. */
   public void eachLine(Font font, int color, int outline, java.util.function.Consumer<TextFeatureRenderer.Content.Text> to) {
      int middle = 4 * this.lineHeight / 2;

      for (int i = 0; i < this.lines.length; i++) {
         float x = -font.width(this.lines[i]) / 2;
         to.accept(new TextFeatureRenderer.Content.Text(x, i * this.lineHeight - middle, this.lines[i], false, color, 0, outline));
      }
   }

   /** TextFeatureRenderer.renderText. */
   private static void writeDown(Font font, TextFeatureRenderer.Content.Text text, Writer writer) {
      if (text.outlineColor() != 0) {
         writer.mode = Font.DisplayMode.NORMAL;
         font.prepare8xTextOutline(text.string(), text.x(), text.y(), text.outlineColor()).visit(writer);
      }

      writer.mode = Font.DisplayMode.POLYGON_OFFSET;
      font.prepareText(text.string(), text.x(), text.y(), text.color(), false, false, 0).visit(writer);
   }

   /** On every SignText. */
   public interface Holder {
      @Nullable SignLetters uranium$letters();

      void uranium$keepLetters(SignLetters letters);
   }

   /** Corners that are written one after the other and drawn with the same: x, y, z, u, v of each. */
   private record Run(RenderType type, float[] places, int[] colors) {
      private static final int FLOATS = 5;
      private static final int VERTEX_SIZE = 28;

      private void draw(Matrix4fc pose, int light, VertexConsumer builder) {
         if (builder instanceof DirectVertices target && target.uranium$accepts(DefaultVertexFormat.POSITION_TEX_LIGHTMAP_COLOR)) {
            long out = target.uranium$reserve(this.colors.length);

            for (int i = 0, at = 0; i < this.colors.length; i++, at += FLOATS, out += VERTEX_SIZE) {
               Vector3f place = pose.transformPosition(this.places[at], this.places[at + 1], this.places[at + 2], CORNER);
               MemoryUtil.memPutFloat(out, place.x);
               MemoryUtil.memPutFloat(out + 4L, place.y);
               MemoryUtil.memPutFloat(out + 8L, place.z);
               MemoryUtil.memPutFloat(out + 12L, this.places[at + 3]);
               MemoryUtil.memPutFloat(out + 16L, this.places[at + 4]);
               MemoryUtil.memPutInt(out + 20L, light);
               MemoryUtil.memPutInt(out + 24L, ARGB.toABGR(this.colors[i]));
            }
         } else {
            for (int i = 0, at = 0; i < this.colors.length; i++, at += FLOATS) {
               builder.addVertex(pose, this.places[at], this.places[at + 1], this.places[at + 2])
                  .setColor(this.colors[i])
                  .setUv(this.places[at + 3], this.places[at + 4])
                  .setLight(light);
            }
         }
      }
   }

   /** Stands in for the buffer while the letters write themselves. */
   private static final class Writer implements Font.GlyphVisitor, VertexConsumer {
      private static final Matrix4f NOWHERE = new Matrix4f();
      private final List<Run> runs = new ArrayList<>();
      private Font.DisplayMode mode = Font.DisplayMode.NORMAL;
      private @Nullable RenderType type;
      private float[] places = new float[256 * Run.FLOATS];
      private int[] colors = new int[256];
      private int count;
      private boolean other;

      @Override
      public void acceptRenderable(TextRenderable letter) {
         if (letter.getClass().getEnclosingClass() != BakedSheetGlyph.class) {
            this.other = true;
            return;
         }

         RenderType type = letter.renderType(this.mode);
         if (type != this.type) {
            this.finish();
            this.type = type;
         }

         letter.render(NOWHERE, this, ANY_LIGHT, false);
      }

      private void finish() {
         if (this.count > 0) {
            this.runs.add(new Run(this.type, Arrays.copyOf(this.places, this.count * Run.FLOATS), Arrays.copyOf(this.colors, this.count)));
            this.count = 0;
         }
      }

      private List<Run> finished() {
         this.finish();
         return List.copyOf(this.runs);
      }

      @Override
      public VertexConsumer addVertex(Matrix4fc pose, float x, float y, float z) {
         return this.addVertex(x, y, z);
      }

      @Override
      public VertexConsumer addVertex(float x, float y, float z) {
         if (this.count == this.colors.length) {
            this.colors = Arrays.copyOf(this.colors, this.count * 2);
            this.places = Arrays.copyOf(this.places, this.count * 2 * Run.FLOATS);
         }

         int at = this.count++ * Run.FLOATS;
         this.places[at] = x;
         this.places[at + 1] = y;
         this.places[at + 2] = z;
         return this;
      }

      @Override
      public VertexConsumer setColor(int color) {
         this.colors[this.count - 1] = color;
         return this;
      }

      @Override
      public VertexConsumer setUv(float u, float v) {
         int at = this.count * Run.FLOATS;
         this.places[at - 2] = u;
         this.places[at - 1] = v;
         return this;
      }

      @Override
      public VertexConsumer setLight(int light) {
         this.other |= light != ANY_LIGHT;
         return this;
      }

      /** The game's letters need none of these. */
      private VertexConsumer unknown() {
         this.other = true;
         return this;
      }

      @Override
      public VertexConsumer setColor(int r, int g, int b, int a) {
         return this.unknown();
      }

      @Override
      public VertexConsumer setUv1(int u, int v) {
         return this.unknown();
      }

      @Override
      public VertexConsumer setUv2(int u, int v) {
         return this.unknown();
      }

      @Override
      public VertexConsumer setUv3(float u, float v) {
         return this.unknown();
      }

      @Override
      public VertexConsumer setNormal(float x, float y, float z) {
         return this.unknown();
      }

      @Override
      public VertexConsumer setLineWidth(float width) {
         return this.unknown();
      }
   }
}
