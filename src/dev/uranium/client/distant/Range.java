package dev.uranium.client.distant;

import dev.uranium.Uranium;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Choices;
import java.io.IOException;

public final class Range {
   public static final int WORLD_BORDER = 30000000;
   public static final int USUAL = 4096;
   private static final int[] STEPS = new int[]{512, 768, 1024, 1536, 2048, 3072, 4096, 6144, 8192, 12288, 16384, 24576, 32768, 49152, 65536, 100000, 30000000};
   private static final String NAME = "distant.range";
   private static final Choices CHOICES = UraniumMixinPlugin.states().choices();
   private static int blocks = Math.clamp(CHOICES.number("distant.range", Integer.getInteger("uranium.distant.range", 4096)), 512, 30000000);

   private Range() {
   }

   public static int blocks() {
      return blocks;
   }

   public static int steps() {
      return STEPS.length;
   }

   public static int step() {
      int best = 0;

      for (int i = 1; i < STEPS.length; i++) {
         if (Math.abs((long)STEPS[i] - blocks) < Math.abs((long)STEPS[best] - blocks)) {
            best = i;
         }
      }

      return best;
   }

   public static void use(int blocks) {
      if (Range.blocks != blocks) {
         Range.blocks = blocks;
         DistantLand.rangeChanged();
      }
   }

   public static void choose(int step) {
      if (blocks != STEPS[step]) {
         use(STEPS[step]);

         try {
            CHOICES.setNumber("distant.range", blocks);
         } catch (IOException e) {
            Uranium.LOGGER.error("Could not save the range of distant land", e);
         }
      }
   }
}
