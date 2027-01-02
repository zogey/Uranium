#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:globals.glsl>
#include <minecraft:projection.glsl>
#include <minecraft:sample_lightmap.glsl>
#include <uranium:land_info.glsl>

// Unpacks the rectangles that dev.uranium.distant.LandQuads has packed. Nothing else is sent to the graphics card for each corner.
uniform usamplerBuffer LandQuads;
uniform isamplerBuffer LandPlaces;
uniform usamplerBuffer LandPaints;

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
#ifndef HOLE
vec3 section;
#endif
#endif
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
ivec2 landPaint;
#endif
// 1. The color from far away (15 bits), then that of the earth below grass or what is under water, then 1 for earth and 2 for water.
// 2. The page where the picture of Distant Shading ends (21), 1 for water, how the face is shaded (2), the light (8).
#ifdef FAR_LAND
// 3. The tile, counted from the one of the camera, x and z. 4. How high a wall is (10), and the size of the columns.
// Where in the tile, in columns, and how high above the camera. The way from the camera follows from that.
layout(location = 0) out vec3 cornerOne;
layout(location = 1) flat out uvec4 rectangle;
#else
// 3. The paint and 2 (16), how high a wall is (10), the size of the columns or 24 and the side (5). 4. landPaint.y.
layout(location = 0) out vec4 cornerOne;
#ifdef FAR_LAND
layout(location = 1) out float cornerTwo;
#else
layout(location = 1) out vec4 cornerTwo;
#endif
layout(location = 2) flat out uvec4 rectangle;
#endif
#ifdef HOLE
layout(location = 3) out vec3 section;
layout(location = 4) flat out int landCode;
#endif
#else
layout(location = 0) out vec3 fromCamera;
layout(location = 1) flat out float landShade;
// FAR_LAND is for land where a block is about as large as a pixel. There nobody sees textures or corners, so all of that is left out.
#ifndef FAR_LAND
// Counted from the chunk of the camera, and from the bottom of the world.
layout(location = 2) out vec3 section;
#endif
// The color from far away.
layout(location = 3) flat out vec3 landColor;
#ifndef FAR_LAND
// Where on the face, in blocks. The last number says how high above the ground at the foot of a wall.
layout(location = 4) out vec3 face;
#endif
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
// The number of the paint, -1 for none or -2 for the surface of water, and what is around: see dev.uranium.distant.LandMesher. Then whether it is water, colored by the biome, or leaves, and how many of 255 blocks have grass on them. For the surface of water also how deep it is and how bright its ground. Bit 30: lava.
layout(location = 5) flat out ivec2 landPaint;
#endif

#ifdef HOLE
// When this piece began to come or to go: see dev.uranium.client.distant.SoftChanges.code. 0 for one that just stays.
layout(location = 8) flat out int landCode;
#endif
// Distant Shading, see dev.uranium.distant.Shading: the end of the picture of this tile among the rectangles or 0 for none, negative for water. Then which corners it has, for walls of
// single blocks: 0 north, 1 south, 2 west, 3 east. Everything else has -1 minus its level. And where in the tile, in columns.
layout(location = 6) flat out ivec2 landShape;
layout(location = 7) out vec2 shapePlace;
#endif

const int SIZE = 32;
const int LOWEST = -2048;
const int NORTH = 0;
const int WEST = 1;
const int UP = 2;
const int EAST = 3;
const int SOUTH = 4;
const int WATER = 5;
const int DOWN = 6;
const int GLOWS = 9;
const int STILL_WATER = -2;
// Light from the sky and from blocks, both from 0 to 15, for each of the 32 numbers of dev.uranium.distant.LandLight.
const int LIGHTS[32] = int[](
    0xF0, 0xE0, 0xD0, 0xC0, 0xB0, 0xA0, 0x90, 0x80, 0x00, 0xFF, 0x0F, 0xF3, 0xF5, 0x60, 0xF7, 0xF8,
    0xF9, 0x40, 0xFB, 0xFC, 0xC4, 0xC7, 0xBD, 0xAB, 0x93, 0x96, 0x9A, 0x20, 0x02, 0x05, 0x08, 0x0D);

#ifdef PLANTS
// The number that the game moves a plant in this column with, see BlockState.getOffset. Only its lowest 32 bits are needed.
uint plant_number(ivec2 column) {
    uint number = uint(column.x) * 3129871u ^ uint(column.y) * 116129781u;
    return (number * number * 42317861u + number * 11u) >> 16;
}

// 0 where plants are too far away to have their real shape, 1 where they are as tall as they should be.
float plant_grown(vec3 pos, float later) {
    // LandWater.w is the tenth part of a pixel, one block away. 0.01305 is a tenth of SHAPES times PLAIN in DistantLand, so 1 is the distance of plants() there.
    return 1.0 - smoothstep(0.65, 0.85, length(pos) * LandWater.w / 0.01305 - 0.15 * later);
}
#endif

void main() {
    int quad = gl_VertexIndex >> 2;
    int corner = gl_VertexIndex & 3;
    ivec2 bits = ivec2(texelFetch(LandQuads, quad).xy);
    ivec2 place = texelFetch(LandPlaces, int(uint(quad) / uint(PAGE))).xy;
#ifdef HOLE
    landCode = place.x >> 26 & 63;
    landCode = landCode == 63 ? 0 : landCode;
#endif
    place.x = place.x << 6 >> 6;
    uint picture = uint(place.y) >> 21;
    place.y = place.y << 11 >> 11;
    int kind = bits.y & 7;
    bool second = corner >= 2;
    bool low = corner == 1 || corner == 2;
    int level = place.x & 31;

    ivec2 column = ivec2(bits.x & 31, (bits.x >> 5) & 31);
    ivec2 size = ivec2((bits.x >> 10) & 31, (bits.x >> 15) & 31) + 1;
    int y = ((bits.x >> 20) & 4095) + LOWEST;
    vec2 outwards = vec2(second ? 1.0 : -1.0, low ? 1.0 : -1.0);
    vec2 normal = vec2(0.0);
    float shade = 1.0;
    int light = bits.y < 0 ? 16 : 0;
    vec2 inwards = vec2(0.0);
    int around = 0;
    float foot = 1000.0;
    // Mostly leaves, mixed into one color without a texture, see dev.uranium.distant.LandQuads.LEAFY.
    bool isLeafy = false;
    // Of a wall: its height and its upper end. 0 for everything else.
    int tall = 0;
    int upper = y;
    if (kind == UP || kind == WATER || kind == DOWN) {
        // Seen from below, the corners go around the other way.
        outwards.y *= kind == DOWN ? -1.0 : 1.0;
        column += ivec2(second ? size.x : 0, low != (kind == DOWN) ? size.y : 0);
        around = (bits.y >> 3) & 255;
        isLeafy = kind == UP && level > 0 && around == 1;
        around = isLeafy ? 0 : around;
        shade = kind == DOWN ? 0.5 : 1.0;
        light |= (bits.y >> 11) & 15;
    } else {
        // Seen from outside, every wall starts at its upper left corner.
        bool end = kind == SOUTH || kind == WEST ? second : !second;
        if (kind == NORTH || kind == SOUTH) {
            column += ivec2(end ? size.x : 0, kind == SOUTH ? 1 : 0);
            normal.y = kind == SOUTH ? 1.0 : -1.0;
            shade = 0.8;
        } else {
            column += ivec2(kind == EAST ? 1 : 0, end ? size.x : 0);
            normal.x = kind == EAST ? 1.0 : -1.0;
            shade = 0.6;
        }

        outwards = abs(normal.yx) * (end ? 1.0 : -1.0);
        // How dark it is, and whether it is a trunk or stands on something.
        int look = size.y - 1;
        light |= look >> 2 | (bits.y >> 10 & 8);
        if ((look & 3) == 1) {
            // A trunk, one block wide.
            inwards = (normal + outwards) * 0.5 * float((1 << level) - 1);
        }

        // With the bit of water it is lava.
        isLeafy = (look & 3) == 3 && (bits.y & 0x4000) == 0;
        tall = (bits.y >> 3) & 1023;
        y -= low ? tall : 0;
        // The wall stands on something.
        foot = (look & 3) == 2 ? float(low ? 0 : tall) : foot;
    }

    ivec2 world = (ivec2(place.x >> 5, place.y) * SIZE + column) << level;
    ivec3 block = ivec3(world.x, y, world.y) - CameraBlockPos;
    vec3 pos = vec3(block) + CameraOffset;
    pos.xz -= inwards;
    int color = (bits.y >> 15) & 0x7FFF;
    int paintId = (bits.y & (1 << 30)) != 0 ? color : -1;
    // Vines, moss and roots, see dev.uranium.distant.Hangings.
    uint hanging = paintId >= 0 && level == 0 ? texelFetch(LandPaints, paintId * 3).x & 0x600000u : 0u;
#ifdef PLANTS
    // Alone, the second bit says that plants stand on this ground.
    hanging = hanging == 0x400000u ? 0u : hanging;
#endif
#ifdef SHAPES
    // One face of a block with a shape of its own, see dev.uranium.distant.Shapes. It is packed as a wall, but only its paint knows where it lies.
    uint part = hanging == 0x600000u ? texelFetch(LandPaints, paintId * 3).x >> 23 : 0u;
    part = (part & 256u) != 0u ? part : 0u;
    ivec3 cell = ivec3(ivec2(place.x >> 5, place.y) * SIZE + ivec2(bits.x & 31, (bits.x >> 5) & 31), upper - tall).xzy;
    if (part != 0u) {
        hanging = 0u;
        uvec2 box = texelFetch(LandPaints, paintId * 3 + 2).xy;
        vec3 from = (vec3(box.x & 255u, box.x >> 8 & 255u, box.x >> 16 & 255u) - 32.0) / 128.0;
        vec3 to = (vec3(box.y & 255u, box.y >> 8 & 255u, box.y >> 16 & 255u) - 32.0) / 128.0;
        int way = int(part & 7u);
        vec3 inside;
        if ((part & 64u) != 0u) {
            // It leans, like a torch on a wall. The box has its first corner and the third, the second is in the bytes that are left, and the fourth lies opposite.
            uint tint = texelFetch(LandPaints, paintId * 3).y;
            vec3 between = (vec3(box.x >> 24, box.y >> 24, tint >> 24) - 32.0) / 128.0;
            inside = second ? (low ? to : from + to - between) : (low ? between : from);
            shade = way == UP ? 1.0 : way == 5 ? 0.5 : way == NORTH || way == SOUTH ? 0.8 : 0.6;
        } else if (way == UP || way == 5) {
            // 5 looks down here, as in LandQuads.
            inside = vec3(second ? to.x : from.x, from.y, low != (way == 5) ? to.z : from.z);
            shade = way == UP ? 1.0 : 0.5;
        } else {
            bool end = way == SOUTH || way == WEST ? second : !second;
            bool alongX = way == NORTH || way == SOUTH;
            inside = vec3(alongX ? (end ? to.x : from.x) : from.x, low ? from.y : to.y, alongX ? from.z : (end ? to.z : from.z));
            shade = alongX ? 0.8 : 0.6;
        }

        // It stands on something: as dark at its foot as a wall of whole blocks, by its height inside the block.
        foot = foot < 1000.0 && way != UP && way != 5 ? inside.y : 1000.0;

        pos = vec3(cell - CameraBlockPos) + CameraOffset + inside;
        outwards = vec2(0.0);
        normal = vec2(0.0);
    }
#endif
    if (hanging != 0u) {
        bool end = kind == SOUTH || kind == WEST ? second : !second;
        if (hanging == 0x200000u) {
            // Flat, close to the block it hangs on. The face that looks away from it is the one of the other side of this block.
            pos.xz -= normal * ((bits.x >> 15 & 3) == 1 ? 0.95 : 0.05);
        } else if (kind == NORTH || kind == SOUTH) {
            pos.z += (end ? 1.0 : 0.0) - (kind == SOUTH ? 1.0 : 0.0);
        } else {
            pos.x += (end ? 0.0 : 1.0) - (kind == EAST ? 1.0 : 0.0);
        }

        shade = 1.0;
    }
#ifdef PLANTS
    // Small plants, see dev.uranium.distant.Sprouts. All four corners get the same height above the ground.
    uint sprout = hanging == 0x600000u ? texelFetch(LandPaints, paintId * 3).x >> 23 : 0u;
    bool isLost = false;
    if ((sprout & 3u) != 0u) {
        ivec2 cell = (ivec2(place.x >> 5, place.y) * SIZE + ivec2(bits.x & 31, (bits.x >> 5) & 31));
        uint number = plant_number(cell);
        vec3 middle = vec3(vec2(cell - CameraBlockPos.xz) + CameraOffset.xz + 0.5, float(upper - tall - CameraBlockPos.y) + CameraOffset.y).xzy;
        float grown = plant_grown(middle, float(number >> 10 & 15u) / 15.0);
        float along = (kind == SOUTH || kind == WEST ? second : !second) ? 0.5 : -0.5;
        bool alongX = kind == NORTH || kind == SOUTH;
        vec2 aside;
        if ((sprout & 3u) == 1u) {
            // From corner to corner. It comes out of the ground.
            aside = 0.9 * vec2(alongX ? along : -along, along);
            pos.y -= 2.0 * (1.0 - grown);
            isLost = grown == 0.0;
        } else if ((sprout & 3u) == 2u) {
            aside = ((sprout & 16u) != 0u ? 0.1875 : 0.125) * (alongX ? vec2(along, 0.5 * normal.y) : vec2(0.5 * normal.x, along));
            shade = alongX ? 0.8 : 0.6;
        } else if ((sprout & 32u) != 0u) {
            // The head of a sunflower leans back and looks to the east.
            aside = vec2(low ? 0.333 : -0.081, 0.875 * along);
            pos.y -= 0.021 + 2.0 * (1.0 - grown);
            isLost = grown == 0.0;
        } else {
            // Bare stalks look wrong, so leaves stay as long as pieces are drawn with holes: that is 1.15 times the distance of plants.
            grown = plant_grown(middle, 1.6);
            aside = 0.9 * grown * (alongX ? vec2(along, 0.0) : vec2(0.0, along));
            isLost = grown == 0.0;
        }

        uint moves = sprout >> 2 & 3u;
        aside += moves == 0u ? vec2(0.0) : clamp((vec2(number & 15u, number >> 8 & 15u) / 15.0 - 0.5) * 0.5, -0.25, 0.25);
        pos.y += moves == 2u ? 0.2 * (float(number >> 4 & 15u) / 15.0 - 1.0) : 0.0;
        pos.xz = middle.xz + aside;
    }
#endif
    // The same for all four corners, because the graphics card takes what is flat from only one of them.
    bool wet = kind != UP && kind != WATER && kind != DOWN && (bits.y & 0x4000) != 0;
    if (kind == WATER || wet && !low) {
        pos.y -= 1.0 / 9.0;
    }

#ifndef CLEAR_WATER
    // Where a long edge meets several short ones, rounding could leave single pixels open. This is the tenth part of a pixel.
    // Where water that you can look through overlaps, it would show as a line. A pixel without it only shows the bed.
    pos.xz += outwards * (length(pos) * LandWater.w);
#else
    // Where it hides its bed, or nearly so, a pixel without water would be a black dot: walls below the water are dark. The 64th part of a pixel is enough.
    if ((around & 15) > 8 || length(pos.xz) > 0.4 * LandWater.y) {
        pos.xz += outwards * (length(pos) * LandWater.w * 0.15625);
    }
#endif

    // LandMatrix holds pre-multiplied ProjMat * ModelView with the 0.9999 depth nudge baked into row 2.
    gl_Position = LandMatrix * vec4(pos, 1.0);
#ifndef HOLE
#ifdef PLANTS
    // Stalks have no holes.
    if (hanging != 0u && (sprout & 3u) != 2u) {
#else
    if (hanging != 0u) {
#endif
        // Its holes only stay open in pieces that are close. Here it has no size.
        gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
    }
#endif
#ifdef PLANTS
    if (isLost) {
        gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
    }
#endif
    if (wet) {
        // The upper edge of this wall lies in the surface of the water. The card rounds corners to a part of a pixel, and then the wall could win there as a
        // black dot. So it is further away by what the depth of the water changes on the 128th part of a pixel. LandMatrix[3].z is the depth at one block.
        gl_Position.z -= LandMatrix[3].z * min(0.078125 * LandWater.w * length(pos) / max(abs(pos.y), 1.0), 0.01);
    }

#ifdef HOLE
    if (LandChange.z > 0.0) {
        // Where new real chunks come softly, the land has to win against what they show in the same place.
        gl_Position.z *= 1.0004;
    }
#endif

    fromCamera = pos;
#ifndef FAR_LAND
    // Faces belong to the block behind them.
    float behind = kind == DOWN ? 0.01 : kind == UP || kind == WATER ? -0.01 : 0.0;
    section = vec3(vec2(block.xz + (CameraBlockPos.xz & 15)) - normal * 0.01, float(y - LandCamera.w * 16) + behind).xzy / 16.0;

    vec2 flatPlace = vec2(block.xz) - inwards;
#ifndef CLEAR_WATER
    // What is made wider lies on its neighbor, and either of them can win there. So the texture goes on, and both have the same color if they are the same block.
    // Not with dark corners or the ground below water: that belongs to this rectangle alone.
    if (kind != WATER && around == 0) {
        flatPlace += outwards * (length(pos) * LandWater.w);
    }
#endif
    if (kind == UP || kind == WATER || kind == DOWN) {
        face = vec3(flatPlace, foot);
    } else {
        // Textures on walls start at the upper left corner, too.
        float along = kind == NORTH || kind == SOUTH ? flatPlace.x : flatPlace.y;
        face = vec3(kind == NORTH || kind == EAST ? -along : along, -block.y, foot);
    }
#endif

#if defined(SHAPES) && !defined(FAR_LAND)
    if (part != 0u) {
        // Upper left corner first. A little inside, because the end of the picture is the start of the next one.
        vec2 uv = vec2(second ? 0.999 : 0.001, low ? 0.999 : 0.001);
        uv = (part & 8u) != 0u ? uv.yx : uv;
        uv.x = (part & 16u) != 0u ? 1.0 - uv.x : uv.x;
        uv.y = (part & 32u) != 0u ? 1.0 - uv.y : uv.y;
        face = vec3(uv, foot);
        section = (vec3(cell.x - CameraBlockPos.x + (CameraBlockPos.x & 15), cell.y - LandCamera.w * 16, cell.z - CameraBlockPos.z + (CameraBlockPos.z & 15)) + 0.5) / 16.0;
    }
#endif

    uint below = 0u;
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
    // Lava lies as low as water and is drawn as such, but it is none. Its light alone doesn't say so: water next to a lamp can have the same. See LandQuads.
    bool lava = light == GLOWS && (kind == WATER ? (around & 15) == 0 : wet && (bits.x >> 15 & 3) == 3);
    landPaint = ivec2(paintId, lava ? paintId < 0 ? 1 << 30 : 0 : kind == WATER ? 256 | around << 11 : wet ? 256 : isLeafy ? 1024 : around);
    if (paintId >= 0) {
        uvec2 paint = texelFetch(LandPaints, paintId * 3).xy;
        color = int(paint.x & 0x1FFFFFu);
        below = tall > 1 && hanging == 0u ? paint.x >> 23 : 0u;
        // Its paint says it, too, also on the sides further down.
        landPaint.y |= (color & 0x8000) != 0 ? 1 << 30 : 0;
        landPaint.y |= (color & 0x100000) != 0 ? 1024 : (color & 0x60000) != 0 ? 512 : 0;
#ifdef PLANTS
        // Where grass stands upright, none is painted on the ground.
        bool isPlanted = (paint.x & 0x600000u) == 0x400000u;
        float bare = isPlanted ? plant_grown(vec3((ivec2(place.x >> 5, place.y) * SIZE + ivec2(bits.x & 31, (bits.x >> 5) & 31) << level) - CameraBlockPos.xz, y - CameraBlockPos.y).xzy, 0.5) : 0.0;
        landPaint.y |= kind == UP ? int(float(paint.y >> 24) * (1.0 - bare)) << 11 : 0;
#else
        landPaint.y |= kind == UP ? int(paint.y >> 24) << 11 : 0;
#endif
        // How high the wall ends, so that only its first block gets the edge of grass. Closer than 32768 blocks, further away nobody sees it.
        landPaint.y |= below != 0u ? 1 << 28 | clamp(upper - CameraBlockPos.y + 32768, 1, 65535) << 11 : 0;
        landPaint.y |= hanging != 0u ? 1 << 27 : 0;
#ifdef SHAPES
        landPaint.y = part != 0u ? landPaint.y & 1024 | 1 << 27 | 1 << 29 : landPaint.y;
#endif
    } else if (kind == WATER && light != GLOWS) {
        // Lava is drawn as water, too, but it glows.
        landPaint.x = STILL_WATER;
    }
#else
    if (paintId >= 0) {
        uint paint = texelFetch(LandPaints, paintId * 3).x;
        color = int(paint & 0x1FFFFFu);
        below = tall > 1 && hanging == 0u ? paint >> 23 : 0u;
    }
#endif

    landColor = vec3((color >> 10) & 31, (color >> 5) & 31, color & 31) / 31.0;
#ifdef PACKED
    uint colors = uint(color & 0x7FFF);
#endif
    if (below != 0u) {
        // One block with the edge of grass, the rest is earth.
        int earth = int(texelFetch(LandPaints, int(below) * 3).x);
#ifdef PACKED
        colors |= uint(earth & 0x7FFF) << 15 | 1u << 30;
#endif
        landColor = mix(vec3((earth >> 10) & 31, (earth >> 5) & 31, earth & 31) / 31.0, landColor, 1.0 / float(tall));
    }

#ifndef CLEAR_WATER
    if (kind == WATER && light != GLOWS) {
#ifdef PACKED
        colors |= uint(around) << 15 | 2u << 30;
#endif
        landColor = landColor * LandWater.x + land_bed(around) * (1.0 - LandWater.x);
    }
#endif

    if (LandFog.w > 0.0) {
        // From red for single blocks through all colors, and again from the start after six sizes.
        landColor = 0.25 + 0.75 * clamp(abs(fract(float(level) / 6.0 + vec3(0.0, 2.0, 1.0) / 3.0) * 6.0 - 3.0) - 1.0, 0.0, 1.0);
#if !defined(FAR_LAND) || defined(CLEAR_WATER)
        landPaint.x = -1;
#endif
    }

    landShape = ivec2(picture == 0u || LandShape.x == 0.0 || light == GLOWS ? 0 : int((uint(quad) / uint(PAGE) + picture) * uint(PAGE)), -1 - level);
    landShape.x *= kind == WATER || wet ? -1 : 1;
#ifdef SHAPES
    hanging |= part;
#endif
    // Not for trunks. A face belongs to the column behind it.
    if (level == 0 && tall > 0 && hanging == 0u && (bits.x >> 15 & 3) != 1) {
        landShape.y = kind == NORTH ? 0 : kind == SOUTH ? 1 : kind == WEST ? 2 : 3;
    }

    shapePlace = vec2(column) - normal * 0.001;

    light = LIGHTS[light];
    // Defer the lightmap lookup to the fragment shader (far fewer visible pixels than vertices).
    landShade = float(light) + 0.5 * shade;

#ifdef PACKED
    uint page = uint(abs(landShape.x) / PAGE) | (landShape.x < 0 ? 1u << 21 : 0u) | uint(light) << 24;
    int side = landShape.y;
    page |= (shade == 1.0 ? 0u : shade == 0.8 ? 1u : shade == 0.6 ? 2u : 3u) << 22;
#ifdef FAR_LAND
    cornerOne = vec3(shapePlace, fromCamera.y);
    // Tiles of single blocks would have to be a million blocks away to need more than these 16 bits.
    ivec2 tile = clamp(ivec2(place.x >> 5, place.y) - (CameraBlockPos.xz >> 5 + level), ivec2(-32768), ivec2(32767));
    rectangle = uvec4(colors, page, uint(tile.x & 0xFFFF) | uint(tile.y & 0xFFFF) << 16, uint(tall | level << 10));
#else
    cornerOne = vec4(fromCamera, shapePlace.x);
#ifdef FAR_LAND
    cornerTwo = shapePlace.y;
#else
    cornerTwo = vec4(shapePlace.y, face);
#endif
    uint what = uint(landPaint.x + 2) | uint(tall) << 16 | uint(side < 0 ? -1 - side : 24 + side) << 26;
    rectangle = uvec4(colors, page, what, uint(landPaint.y));
#endif
#endif
}
