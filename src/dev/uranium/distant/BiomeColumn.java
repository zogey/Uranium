package dev.uranium.distant;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.NoiseBiomeResolver;

/** Biome corners for the ground under trees. Going down one cell, the four lower corners become the upper ones. */
final class BiomeColumn {
   private final NoiseBiomeResolver source;
   private final long seed;
   private final double[] squareX = new double[8];
   private final double[] offsetY = new double[8];
   private final double[] squareZ = new double[8];
   private int x;
   private int z;
   private int bottom = Integer.MIN_VALUE;

   BiomeColumn(NoiseBiomeResolver source, long seed) {
      this.source = source;
      this.seed = seed;
   }

   Holder<Biome> at(int blockX, int blockY, int blockZ) {
      // Biome samples are two blocks in from the corner of each 4 x 4 x 4 cell.
      if (this.x != blockX - 2 || this.z != blockZ - 2) {
         this.x = blockX - 2;
         this.z = blockZ - 2;
         this.bottom = Integer.MIN_VALUE;
      }

      int y = (blockY - 2) >> 2;
      if (this.bottom != y) {
         // A cave or water can skip several cells.
         if (this.bottom != y + 1) {
            this.plane(y + 1);
         }

         this.plane(y);
         this.bottom = y;
      }

      // Visit the corners in the game's order even when the planes trade places. Add Z, Y, X in that order too: ties can change a biome.
      double height = ((blockY - 2) & 3) * 0.25;
      double best = Double.POSITIVE_INFINITY;
      int nearest = 0;
      for (int corner = 0; corner < 8; corner++) {
         int slot = corner ^ ((y & 1) << 1);
         double dy = height - (corner >> 1 & 1) + this.offsetY[slot];
         double distance = this.squareZ[slot] + dy * dy + this.squareX[slot];
         if (distance < best) {
            best = distance;
            nearest = corner;
         }
      }

      return this.source.getNoiseBiome((this.x >> 2) + (nearest >> 2), y + (nearest >> 1 & 1), (this.z >> 2) + (nearest & 1));
   }

   /** Even and odd heights have their own slots, so the shared plane stays where it is. */
   private void plane(int y) {
      for (int i = 0; i < 4; i++) {
         int dx = i >> 1;
         int dz = i & 1;
         int slot = dx * 4 + (y & 1) * 2 + dz;
         long random = BiomeManager.prepareFiddleSeed(this.seed, (this.x >> 2) + dx, y, (this.z >> 2) + dz);
         double x = (this.x & 3) * 0.25 - dx + BiomeManager.getFiddle(random);
         random = BiomeManager.nextFiddleSeed(this.seed, random);
         this.offsetY[slot] = BiomeManager.getFiddle(random);
         random = BiomeManager.nextFiddleSeed(this.seed, random);
         double z = (this.z & 3) * 0.25 - dz + BiomeManager.getFiddle(random);
         this.squareX[slot] = x * x;
         this.squareZ[slot] = z * z;
      }
   }
}
