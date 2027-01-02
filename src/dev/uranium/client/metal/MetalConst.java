package dev.uranium.client.metal;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendOp;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.StencilTest;

/** The game's words in Metal's numbers, from the headers of Apple's SDK. */
final class MetalConst {
   static final int BGRA8 = 80;
   static final int LOAD_ANYTHING = 0;
   static final int LOAD = 1;
   static final int CLEAR = 2;
   static final int STORE_NOTHING = 0;
   static final int STORE = 1;
   /** Said when the pass ends. */
   static final int STORE_LATER = 4;
   static final int TRIANGLES = 3;
   static final int INDEX_16 = 0;
   static final int INDEX_32 = 1;
   static final int TEXTURE_2D = 2;
   static final int TEXTURE_2D_ARRAY = 3;
   static final int TEXTURE_CUBE = 5;
   static final int USAGE_READ = 1;
   static final int USAGE_TARGET = 4;
   static final int STORAGE_PRIVATE = 2;
   static final int COMPLETED = 4;
   static final int FAILED = 5;

   private MetalConst() {
   }

   static int pixels(GpuFormat format) {
      return switch (format) {
         case R8_UNORM -> 10;
         case R8_SNORM -> 12;
         case R8_UINT -> 13;
         case R8_SINT -> 14;
         case R16_UNORM -> 20;
         case R16_SNORM -> 22;
         case R16_UINT -> 23;
         case R16_SINT -> 24;
         case R16_FLOAT -> 25;
         case RG8_UNORM -> 30;
         case RG8_SNORM -> 32;
         case RG8_UINT -> 33;
         case RG8_SINT -> 34;
         case R32_UINT -> 53;
         case R32_SINT -> 54;
         case R32_FLOAT -> 55;
         case RG16_UNORM -> 60;
         case RG16_SNORM -> 62;
         case RG16_UINT -> 63;
         case RG16_SINT -> 64;
         case RG16_FLOAT -> 65;
         case RGBA8_UNORM -> 70;
         case RGBA8_SNORM -> 72;
         case RGBA8_UINT -> 73;
         case RGBA8_SINT -> 74;
         case RGB10A2_UNORM -> 90;
         case RGB10A2_UINT -> 91;
         case RG11B10_FLOAT -> 92;
         case RG32_UINT -> 103;
         case RG32_SINT -> 104;
         case RG32_FLOAT -> 105;
         case RGBA16_UNORM -> 110;
         case RGBA16_SNORM -> 112;
         case RGBA16_UINT -> 113;
         case RGBA16_SINT -> 114;
         case RGBA16_FLOAT -> 115;
         case RGBA32_UINT -> 123;
         case RGBA32_SINT -> 124;
         case RGBA32_FLOAT -> 125;
         case D16_UNORM -> 250;
         case D32_FLOAT -> 252;
         case S8_UINT -> 253;
         // no M chip has 24 bits of depth
         case D32_FLOAT_S8_UINT, D24_UNORM_S8_UINT -> 260;
         default -> throw new IllegalArgumentException("Metal has no texture format for " + format);
      };
   }

   static int vertex(GpuFormat format) {
      return switch (format) {
         case RG8_UINT -> 1;
         case RGB8_UINT -> 2;
         case RGBA8_UINT -> 3;
         case RG8_SINT -> 4;
         case RGB8_SINT -> 5;
         case RGBA8_SINT -> 6;
         case RG8_UNORM -> 7;
         case RGB8_UNORM -> 8;
         case RGBA8_UNORM -> 9;
         case RG8_SNORM -> 10;
         case RGB8_SNORM -> 11;
         case RGBA8_SNORM -> 12;
         case RG16_UINT -> 13;
         case RGB16_UINT -> 14;
         case RGBA16_UINT -> 15;
         case RG16_SINT -> 16;
         case RGB16_SINT -> 17;
         case RGBA16_SINT -> 18;
         case RG16_UNORM -> 19;
         case RGB16_UNORM -> 20;
         case RGBA16_UNORM -> 21;
         case RG16_SNORM -> 22;
         case RGB16_SNORM -> 23;
         case RGBA16_SNORM -> 24;
         case RG16_FLOAT -> 25;
         case RGB16_FLOAT -> 26;
         case RGBA16_FLOAT -> 27;
         case R32_FLOAT -> 28;
         case RG32_FLOAT -> 29;
         case RGB32_FLOAT -> 30;
         case RGBA32_FLOAT -> 31;
         case R32_SINT -> 32;
         case RG32_SINT -> 33;
         case RGB32_SINT -> 34;
         case RGBA32_SINT -> 35;
         case R32_UINT -> 36;
         case RG32_UINT -> 37;
         case RGB32_UINT -> 38;
         case RGBA32_UINT -> 39;
         case RGB10A2_UNORM -> 41;
         case R8_UINT -> 45;
         case R8_SINT -> 46;
         case R8_UNORM -> 47;
         case R8_SNORM -> 48;
         case R16_UINT -> 49;
         case R16_SINT -> 50;
         case R16_UNORM -> 51;
         case R16_SNORM -> 52;
         case R16_FLOAT -> 53;
         case RG11B10_FLOAT -> 54;
         default -> throw new IllegalArgumentException("Metal has no vertex format for " + format);
      };
   }

   static int compare(CompareOp op) {
      return switch (op) {
         case NEVER_PASS -> 0;
         case LESS_THAN -> 1;
         case EQUAL -> 2;
         case LESS_THAN_OR_EQUAL -> 3;
         case GREATER_THAN -> 4;
         case NOT_EQUAL -> 5;
         case GREATER_THAN_OR_EQUAL -> 6;
         case ALWAYS_PASS -> 7;
      };
   }

   static int stencil(StencilTest.Op op) {
      return switch (op) {
         case KEEP -> 0;
         case ZERO -> 1;
         case REPLACE -> 2;
         case INCREMENT_CLAMP -> 3;
         case DECREEMENT_CLAMP -> 4;
         case INVERT -> 5;
         case INCREMENT_WRAP -> 6;
         case DECREMENT_WRAP -> 7;
      };
   }

   static int blend(BlendFactor factor) {
      return switch (factor) {
         case ZERO -> 0;
         case ONE -> 1;
         case SRC_COLOR -> 2;
         case ONE_MINUS_SRC_COLOR -> 3;
         case SRC_ALPHA -> 4;
         case ONE_MINUS_SRC_ALPHA -> 5;
         case DST_COLOR -> 6;
         case ONE_MINUS_DST_COLOR -> 7;
         case DST_ALPHA -> 8;
         case ONE_MINUS_DST_ALPHA -> 9;
         case SRC_ALPHA_SATURATE -> 10;
         case CONSTANT_COLOR -> 11;
         case ONE_MINUS_CONSTANT_COLOR -> 12;
         case CONSTANT_ALPHA -> 13;
         case ONE_MINUS_CONSTANT_ALPHA -> 14;
      };
   }

   static int blend(BlendOp op) {
      return switch (op) {
         case ADD -> 0;
         case SUBTRACT -> 1;
         case REVERSE_SUBTRACT -> 2;
         case MIN -> 3;
         case MAX -> 4;
      };
   }

   /** Metal counts the four from the other end. */
   static int writes(ColorTargetState state) {
      return (state.writeRed() ? 8 : 0) | (state.writeGreen() ? 4 : 0) | (state.writeBlue() ? 2 : 0) | (state.writeAlpha() ? 1 : 0);
   }

   /** Fans don't exist in Metal. {@link MetalRenderPass} makes triangles of them. */
   static int shape(PrimitiveTopology topology) {
      return switch (topology) {
         case POINTS -> 0;
         case DEBUG_LINES -> 1;
         case DEBUG_LINE_STRIP -> 2;
         case LINES, TRIANGLES, TRIANGLE_FAN, QUADS -> TRIANGLES;
         case TRIANGLE_STRIP -> 4;
      };
   }
}
