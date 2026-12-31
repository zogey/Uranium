#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>
#include <minecraft:globals.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <uranium:land_info.glsl>

uniform sampler2D Sampler0;
uniform sampler2D Sampler2;
uniform usamplerBuffer LandPaints;
uniform usamplerBuffer LandQuads;
#ifdef SKY_IN_FOG
uniform sampler2D SkySampler;
#endif
#ifdef CLOUDS_IN_FOG
uniform sampler2D CloudsSampler;
uniform sampler2D CloudsDepthSampler;
#endif

#ifdef PACKED
// distant.packed_corners: the same values in fewer places. A corner costs the card by the number of places, and from high up there are tens of millions of corners.
// What is the same for the whole rectangle goes as whole numbers, so nothing is rounded, and becomes colors only in the pixels.
vec3 fromCamera;
float landShade;
vec3 landColor;
ivec2 landShape;
vec2 shapePlace;
#ifndef FAR_LAND
vec3 face;
#endif
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
ivec2 landPaint;
#endif
// 1. The color from far away (15 bits), then that of the earth below grass or what is under water, then 1 for earth and 2 for water.
// 2. The page where the picture of Distant Shading ends (21), 1 for water, how the face is shaded (2), the light (8).
#ifdef FAR_LAND
// 3. The tile, counted from the one of the camera, x and z. 4. How high a wall is (10), and the size of the columns.
// Where in the tile, in columns, and how high above the camera. The way from the camera follows from that.
layout(location = 0) in vec3 cornerOne;
layout(location = 1) flat in uvec4 rectangle;
#else
// 3. The paint and 2 (16), how high a wall is (10), the size of the columns or 24 and the side (5). 4. landPaint.y.
layout(location = 0) in vec4 cornerOne;
#ifdef FAR_LAND
layout(location = 1) in float cornerTwo;
#else
layout(location = 1) in vec4 cornerTwo;
#endif
layout(location = 2) flat in uvec4 rectangle;
#endif
#ifdef HOLE
layout(location = 3) in vec3 section;
layout(location = 4) flat in int landCode;
#endif
#else
layout(location = 0) in vec3 fromCamera;
layout(location = 1) flat in float landShade;
#ifndef FAR_LAND
layout(location = 2) in vec3 section;
#endif
layout(location = 3) flat in vec3 landColor;
#ifndef FAR_LAND
layout(location = 4) in vec3 face;
#endif
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
layout(location = 5) flat in ivec2 landPaint;
#endif

#ifdef HOLE
layout(location = 8) flat in int landCode;
#endif
layout(location = 6) flat in ivec2 landShape;
layout(location = 7) in vec2 shapePlace;
#endif

layout(location = 0) out vec4 fragColor;

#ifdef HOLE
// One bit for each section that the game draws itself. Wraps around after 128 chunks. After all of these the section that the first bit stands for.
uniform usamplerBuffer LandReal;

// How far a change is, from 0 to 1. It may begin a little later than now.
float progress(float clock, int start, float round, float length) {
    float gone = mod(clock - float(start) + round, round);
    return gone > round - 2.0 ? 0.0 : min(gone / length, 1.0);
}

// Each pixel of 8 x 8 has another number between 0 and 1, and close ones differ much.
float dots() {
    ivec2 at = ivec2(gl_FragCoord.xy) & 7;
    int mixed = at.x ^ at.y;
    int number = (mixed & 1) << 5 | (at.y & 1) << 4 | (mixed & 2) << 2 | (at.y & 2) << 1 | (mixed & 4) >> 1 | (at.y & 4) >> 2;
    return (float(number) + 0.5) / 64.0;
}

// Pieces that come have the pixels that the ones that go give up.
bool isGone() {
    if (landCode == 0) {
        return false;
    }

    bool leaves = (landCode - 1 & 1) != 0;
    return (dots() < progress(LandChange.x, landCode - 1 >> 1, 31.0, LandChange.y)) == leaves;
}

bool isReal(ivec3 section) {
    if (any(greaterThan(abs(section.xz), ivec2(LandCamera.z)))) {
        return false;
    }

    ivec2 place = (section.xz + LandCamera.xy) & 127;
    int chunk = place.y * 128 + place.x;
    uint real = texelFetch(LandReal, chunk).r;
    if (real == 0u || real == 0xFFFFFFFFu) {
        return real != 0u;
    }

    // Above the last bit there is only air.
    uint start = texelFetch(LandReal, 16384 + chunk).r;
    int code = int(start >> 16);
    if (code != 0 && LandChange.z > 0.0 && dots() >= progress(LandChange.w, code - 1, 1000.0, LandChange.z)) {
        // It came just now.
        return false;
    }

    int bit = section.y - int(start & 0xFFFFu);
    return bit > 31 || bit >= 0 && ((real >> uint(bit)) & 1u) != 0u;
}
#endif

#ifndef FAR_LAND
// One texture of the atlas. Never reads the ones next to it.
vec4 layer(uvec2 where, vec2 inside, float blocks) {
    // The highest bits say how the picture lies on the face, see BlockPalette.turned.
    inside = (where.y & 0x4000u) != 0u ? inside.yx : inside;
    inside.x = (where.y & 0x8000u) != 0u ? 1.0 - inside.x : inside.x;
    inside.y = (where.y & 0x80000000u) != 0u ? 1.0 - inside.y : inside.y;
    vec2 size = vec2(where.y & 0x3FFFu, where.y >> 16 & 0x7FFFu);
    float level = log2(max(blocks * size.x, 1.0));
    vec2 texel = level > 0.0 ? inside * size : floor(inside * size) + 0.5;
    vec2 edge = min(vec2(0.5 * exp2(ceil(level))), size * 0.5);
    return textureLod(Sampler0, (vec2(where.x & 0xFFFFu, where.x >> 16) + clamp(texel, edge, size - edge)) / vec2(textureSize(Sampler0, 0)), level);
}

// Four ways to lay a texture on a block, so that grass, sand and stone don't show how they repeat, as the game does it close by.
// halves: the game never turns this picture by a quarter, as that of stone, it only mirrors it.
// The numbers are mixed as in pause_wave.fsh. A block west or north of the middle of the world keeps its bits, so nothing changes at 0.
vec2 turn(vec2 inside, bool halves) {
    uvec2 block = uvec2(CameraBlockPos.xz + ivec2(floor(face.xy)));
    uint n = block.x * 0xD3A84B6Du + block.y * 0x6F29E3B5u;
    n = (n ^ n >> 16) * 0xA91C5D47u;
    uint way = (n ^ n >> 13) * 0x6F29E3B5u >> 30;
    vec2 laid = (way & 1u) == 0u ? inside : halves ? vec2(1.0 - inside.x, inside.y) : inside.yx;
    return way < 2u ? laid : 1.0 - laid;
}

// 0 in the holes of something that has nothing behind them.
float solid = 1.0;

vec3 textured(float blocks) {
    int number = landPaint.x;
    uvec2 paint = texelFetch(LandPaints, number * 3).xy;
    vec2 inside = fract(face.xy);
    if ((landPaint.y & 1 << 28) != 0 && int(floor(face.y)) + (landPaint.y >> 11 & 0xFFFF) > 32768) {
        // Below the first block of a wall of grass there is only earth.
        number = int(paint.x >> 23);
        paint = texelFetch(LandPaints, number * 3).xy;
    }

    if ((paint.x & 0x80000u) != 0u) {
        inside = turn(inside, (paint.x & 0x8000u) != 0u);
    }

    vec3 tint = vec3((paint.y >> 16) & 255u, (paint.y >> 8) & 255u, paint.y & 255u) / 255.0;
    vec4 base = layer(texelFetch(LandPaints, number * 3 + 1).xy, inside, blocks);
#ifdef HOLE
    if ((landPaint.y & 1 << 27) != 0) {
        solid = base.a;
#ifdef SHAPES
        // From afar the frame of glass is thinner than a pixel. Then so many pixels show it as it covers of the block, or it would be gone all at once.
        solid += (landPaint.y & 1 << 29) != 0 ? (0.5 - dots()) * smoothstep(0.0625, 0.125, blocks) : 0.0;
#endif
        return base.rgb * ((paint.x & 0x20000u) != 0u ? tint : vec3(1.0));
    }

#endif
    // Through the holes in leaves you see others in the shade, and through ice what LandPaints has for it.
    bool isClear = (paint.x & 0x60000u) == 0u && (paint.y & 0xFFFFFFu) != 0xFFFFFFu;
    vec3 color = mix(isClear ? tint : landColor * 0.65, (paint.x & 0x20000u) != 0u ? base.rgb * tint : base.rgb, base.a);
    if ((paint.x & 0x10000u) != 0u) {
        vec4 over = layer(texelFetch(LandPaints, number * 3 + 2).xy, inside, blocks);
        color = mix(color, (paint.x & 0x40000u) != 0u ? over.rgb * tint : over.rgb, over.a);
    }

    return color;
}

float corner(int one, int other, int between) {
    return 1.0 - 0.2 * float((landPaint.y >> one & 1) + (landPaint.y >> other & 1) + (landPaint.y >> between & 1));
}

// As dark as the game makes the corners between blocks.
float corners() {
    if (LandShape.y > 0.0) {
        return 1.0;
    }

    vec2 inside = fract(face.xy);
    float north = mix(corner(0, 2, 4), corner(0, 3, 5), inside.x);
    float south = mix(corner(1, 2, 6), corner(1, 3, 7), inside.x);
    return min((landPaint.y & 255) == 0 ? 1.0 : mix(north, south, inside.y), 0.6 + 0.4 * face.z);
}

// Where a wall of blocks meets another one.
float besideWalls() {
    // Leaves have a shape of their own.
    if (landShape.x == 0 || landShape.y < 0 || LandShape.y > 0.0 || (landPaint.y & 1024) != 0) {
        return 1.0;
    }

    ivec2 column = clamp(ivec2(shapePlace), ivec2(0), ivec2(31));
    int number = column.x * 32 + column.y;
    uvec2 eight = texelFetch(LandQuads, abs(landShape.x) - 192 + (number >> 3)).xy;
    uint bits = ((number & 4) == 0 ? eight.x : eight.y) >> 8 * (number & 3) + 2 * landShape.y & 3u;
    if (bits == 0u) {
        return 1.0;
    }

    // That was found at the height of the ground. A house or a mushroom above it isn't beside what the ground is beside. Of the height only the last byte is known.
    eight = texelFetch(LandQuads, abs(landShape.x) - 320 + (number >> 3)).xy;
    int ground = int(((number & 4) == 0 ? eight.x : eight.y) >> 8 * (number & 3) & 255u);
    int above = int(floor(-face.y - 0.01)) + CameraBlockPos.y - ground & 255;
    if (above > 0 && above <= 128) {
        return 1.0;
    }

    float along = fract(landShape.y < 2 ? shapePlace.x : shapePlace.y);
    return 1.0 - 0.3 * max((bits & 1u) != 0u ? 1.0 - along : 0.0, (bits & 2u) != 0u ? along : 0.0);
}

#ifdef WAVES
// The waves of the game's own water, as sharp and as far as the player's texture filter shows them on real water, so that they go on over the border.
// The color of far water already has the average of them in it: only what is lighter or darker than that comes on top.
vec3 waves(vec2 right, vec2 down) {
    // How many blocks a pixel is long, and how many it is wide. From the shore that differs more than twenty times.
    vec2 along = dot(right, right) > dot(down, down) ? right : down;
    float longest = length(along);
    float area = abs(right.x * down.y - right.y * down.x);
    float blocks = longest;
    if (LandWaves.x == 1) {
        blocks = max(sqrt(area), longest * 0.25);
    } else if (LandWaves.x == 2) {
        blocks = max(area / max(longest, 1.0e-6), longest * 0.25);
    }

    // Two blocks in a pixel: nothing is left of any texture, however large it is.
    uint paint = texelFetch(LandPaints, 0).y;
    if (blocks >= 2.0 || paint == 0u) {
        return landColor;
    }

    uvec2 where = texelFetch(LandPaints, 1).xy;
    float size = float(where.y & 0xFFFFu);
    // The smallest picture of the texture is one color already. Without small pictures the waves have to go before they flicker.
    float gone = log2(max(blocks * size, 1.0)) - min(log2(size), float(LandWaves.y));
    if (gone >= 1.0) {
        return landColor;
    }

    vec3 seen;
    if (LandWaves.x == 0 || longest * size <= 1.0) {
        seen = layer(where, fract(face.xy), blocks).rgb;
    } else {
        // Four places along the pixel, so that nothing between them is missed.
        seen = 0.25 * (layer(where, fract(face.xy - 0.375 * along), blocks).rgb + layer(where, fract(face.xy - 0.125 * along), blocks).rgb
            + layer(where, fract(face.xy + 0.125 * along), blocks).rgb + layer(where, fract(face.xy + 0.375 * along), blocks).rgb);
    }

    vec3 average = vec3((paint >> 16) & 255u, (paint >> 8) & 255u, paint & 255u) / 255.0;
    return landColor * mix(seen / max(average, 1.0 / 255.0), vec3(1.0), clamp(gone, 0.0, 1.0));
}
#endif

// What is painted on the land. The further away, the less of it can be seen.
vec3 painted(float blocks) {
#if defined(PLANTS) && defined(HOLE)
    // Seen from the side, a plant would else be a line without holes.
#ifdef SHAPES
    if ((landPaint.y & 1 << 27) != 0 && (landPaint.y & 1 << 29) == 0) {
#else
    if ((landPaint.y & 1 << 27) != 0) {
#endif
        return textured(min(blocks, 0.25));
    }
#endif
    float plain = smoothstep(0.35, 0.8, blocks);
#if defined(HOLE) && defined(SHAPES)
    // Its picture also says where it has holes, and it has them from any distance.
    if (plain == 1.0 && (landPaint.y & 1 << 27) == 0) {
#else
    if (plain == 1.0) {
#endif
        return landColor;
    }

    return landPaint.x < 0 ? landColor : mix(textured(blocks), landColor, plain);
}
#endif

float shape(int picture, ivec2 cell, vec2 inside) {
    int number = cell.x * 8 + cell.y;
    uvec2 two = texelFetch(LandQuads, picture + (number >> 1)).xy;
    uint four = (number & 1) == 0 ? two.x : two.y;
    vec4 corners = vec4(four & 255u, four >> 8 & 255u, four >> 16 & 255u, four >> 24) - 128.0;
    vec2 sides = mix(corners.xz, corners.yw, inside.y);
    return mix(sides.x, sides.y, inside.x);
}

// How dark the shape of the land makes this place. Real chunks don't have it, so it begins with nothing where they end.
float shape() {
    float out_ = length(fromCamera.xz);
    float near = smoothstep(LandFog.x, 3.0 * LandFog.x + 256.0, out_);
    if (near == 0.0) {
        return 1.0;
    }

    ivec2 cell = clamp(ivec2(shapePlace * 0.25), ivec2(0), ivec2(7));
    vec2 inside = clamp(shapePlace * 0.25 - vec2(cell), 0.0, 1.0);
    // The same rule as in LandView.visit. Where the next coarser tile takes over, this one already looks like it.
    float larger = 1.0 + clamp((out_ / max(LandShape.w, 80.0) - 32.0) / 96.0, 0.0, 1.0);
    float coarser = smoothstep(0.6, 0.95, length(vec2(out_, LandShape.w)) * larger / (LandShape.z * exp2(float(max(-landShape.y, 1)))));
    float own = coarser < 1.0 ? shape(abs(landShape.x) - 32, cell, inside) : 0.0;
    float next = coarser > 0.0 ? shape(abs(landShape.x) - 64, cell, inside) : 0.0;
    // Dark water looks like dirt, so it only gets a part.
    return 1.0 + (landShape.x < 0 ? 0.4 : 1.0) * LandShape.x * near * mix(own, next, coarser) / 256.0;
}

// Behind the fog there is the sky, or a cloud in front of it.
vec3 background() {
#ifdef SKY_IN_FOG
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    vec3 color = texelFetch(SkySampler, pixel, 0).rgb;
#ifdef CLOUDS_IN_FOG
    vec4 cloud = texelFetch(CloudsSampler, pixel, 0);
    if (cloud.a > 0.0 && texelFetch(CloudsDepthSampler, pixel, 0).r <= gl_FragCoord.z) {
        color = mix(color, cloud.rgb / cloud.a, cloud.a);
    }
#endif
    return color;
#else
    return FogColor.rgb;
#endif
}

#ifdef PACKED
void unpack() {
    int light = int(rectangle.y >> 24);
    int page = int(rectangle.y & 0x1FFFFFu) * ((rectangle.y & 1u << 21) != 0u ? -PAGE : PAGE);
#ifdef FAR_LAND
    float tall = float(rectangle.w & 1023u);
    int level = int(rectangle.w >> 10);
    ivec2 tile = ivec2(int(rectangle.z << 16) >> 16, int(rectangle.z) >> 16);
    vec2 corner = vec2(((CameraBlockPos.xz >> 5 + level) + tile << 5 + level) - CameraBlockPos.xz) + CameraOffset.xz;
    shapePlace = cornerOne.xy;
    fromCamera = vec3(corner + shapePlace * exp2(float(level)), cornerOne.z).xzy;
    landShape = ivec2(page, -1 - level);
#else
    float tall = float(rectangle.z >> 16 & 1023u);
    int side = int(rectangle.z >> 26 & 31u);
    int level = side < 24 ? side : 0;
    fromCamera = cornerOne.xyz;
#ifdef FAR_LAND
    shapePlace = vec2(cornerOne.w, cornerTwo);
#else
    shapePlace = vec2(cornerOne.w, cornerTwo.x);
    face = cornerTwo.yzw;
#endif
    landShape = ivec2(page, side < 24 ? -1 - side : side - 24);
    landPaint = ivec2(int(rectangle.z & 0xFFFFu) - 2, int(rectangle.w));
#endif
    uint number = rectangle.y >> 22 & 3u;
    landShade = float(light) + 0.5 * (number == 0u ? 1.0 : number == 1u ? 0.8 : number == 2u ? 0.6 : 0.5);

    uint colors = rectangle.x;
    landColor = vec3(colors >> 10 & 31u, colors >> 5 & 31u, colors & 31u) / 31.0;
    if (colors >> 30 == 1u) {
        landColor = mix(vec3(colors >> 25 & 31u, colors >> 20 & 31u, colors >> 15 & 31u) / 31.0, landColor, 1.0 / tall);
    }

#ifndef CLEAR_WATER
    if (colors >> 30 == 2u) {
        landColor = landColor * LandWater.x + land_bed(int(colors >> 15 & 255u)) * (1.0 - LandWater.x);
    }
#endif

    if (LandFog.w > 0.0) {
        landColor = 0.25 + 0.75 * clamp(abs(fract(float(level) / 6.0 + vec3(0.0, 2.0, 1.0) / 3.0) * 6.0 - 3.0) - 1.0, 0.0, 1.0);
    }
}
#endif

void main() {
#ifdef PACKED
    unpack();
#endif
#ifndef FAR_LAND
    vec2 right = dFdx(face.xy);
    vec2 down = dFdy(face.xy);
    // How many of them are in a pixel.
    float blocks = sqrt(max(dot(right, right), dot(down, down)));
#endif
#ifdef HOLE
    if (isGone() || isReal(ivec3(floor(section)))) {
        discard;
    }
#endif

    // Up to the last real chunk the fog is the game's own. From there it gets thicker until the end of the land.
    // The land ends far out, not far down: from high up, what is below you is as clear as before.
    float distance = length(fromCamera);
    // Real chunks do get the fog of their height. So beside them land has it too, and loses it further out. From higher up than they reach the game draws none.
    float onMap = length(fromCamera.xz);
    float real = linear_fog_value(length(vec2(min(onMap, LandFog.x), fromCamera.y)), FogEnvironmentalStart, FogEnvironmentalEnd);
    float start = mix(real, LandFog.z, max(smoothstep(1.0, 3.0, onMap / max(LandFog.x, 1.0)), smoothstep(0.95, 1.05, abs(fromCamera.y) / max(LandFog.x, 1.0))));
    float fog = mix(start, 1.0, clamp((onMap - LandFog.x) / max(LandFog.y - LandFog.x, 1.0), 0.0, 1.0));
    if (LandWaves.w > 0) {
        // What comes through the fog still has to come through the haze. The larger of the two would leave nothing of a light one.
        float haze = float(LandWaves.w) * 0.001 * (1.0 - exp(-max(length(fromCamera.xz) - LandFog.x, 0.0) / float(LandWaves.z)));
        haze *= air_between(LandAir.z, LandAir.z + fromCamera.y, LandAir.xy);
        fog += (1.0 - fog) * haze;
    }
#ifdef FAR_LAND
    float corner = 1.0;
    vec3 paint = landColor;
#else
    float corner = blocks < 0.7 ? mix(corners() * besideWalls(), 1.0, smoothstep(0.25, 0.7, blocks)) : 1.0;
#ifdef WAVES
    // -2 is the surface of water.
    vec3 paint = landPaint.x == -2 ? waves(right, down) : painted(blocks);
#else
    vec3 paint = painted(blocks);
#endif
#ifdef HOLE
    if (solid < 0.5) {
        discard;
    }
#endif
#endif
#ifdef CLEAR_WATER
    int depth = landPaint.y >> 11 & 15;
    float bed = land_bed(landPaint.y >> 11);
    // Further away and in deep water there is only the surface with the bed painted onto it. Fades into that, so that no edge shows where it starts.
    float painted = max(smoothstep(0.4, 0.9, length(fromCamera.xz) / LandWater.y), smoothstep(9.0, 15.0, float(depth)));
    float opaque = mix(LandWater.x, 1.0, painted);
    // What is drawn is mixed with the bed behind it once more.
    paint = mix(paint, vec3(bed), (1.0 - LandWater.x) * painted / opaque);
#endif
    // Like a real block: the light map knows the time of day, the brightness setting, night vision and what each world has without any light.
    int light = int(landShade);
    vec3 landLight = 2.0 * fract(landShade) * sample_lightmap(Sampler2, ivec2(light & 15, light >> 4) * 16).rgb;
    vec3 color = paint * corner * landLight;
    if (landShape.x != 0) {
        color *= shape();
    }

    // Fog that is switched off, by the game with F3 and F or by us, starts further away than anything.
    if (fog > 0.0 && FogEnvironmentalEnd < 1.0e8) {
        float gone = smoothstep(0.9, 1.0, fog);
        vec3 behind = FogColor.rgb;
        color = mix(color, gone > 0.0 ? mix(behind, background(), gone) : behind, fog);
    }

    fragColor = vec4(color, 1.0);
#ifdef CLEAR_WATER
    // The bed has been drawn before.
    fragColor.a = opaque;
#endif
}
