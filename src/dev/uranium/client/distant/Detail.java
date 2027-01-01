package dev.uranium.client.distant;

import dev.uranium.Uranium;
import dev.uranium.distant.Shapes;
import dev.uranium.mixin.UraniumMixinPlugin;
import dev.uranium.module.Choices;
import java.io.IOException;

public final class Detail {
   public static final int USUAL = 2;
   private static final int[] STEPS = new int[]{8, 5, 3, 2, 1};
   private static final String NAME = "distant.pixels";
   private static final Choices CHOICES = UraniumMixinPlugin.states().choices();
   /** Every Pixel was the default up to test17, and going from there to Ultra wrote no line. So stairs without this line mean 1. */
   private static int pixels = Math.clamp(CHOICES.number(NAME, Integer.getInteger("uranium.distant.pixels", CHOICES.get(Shapes.NAME, false) ? 1 : USUAL)), 1, 32);

   private Detail() {
   }

   static double most() {
      return pixels * Math.sqrt(2.0);
   }

   public static int pixels() {
      return pixels;
   }

   public static int steps() {
      return STEPS.length;
   }

   public static int step() {
      return step(pixels);
   }

   public static int step(int pixels) {
      int best = 0;

      for (int i = 1; i < STEPS.length; i++) {
         if (Math.abs(STEPS[i] - pixels) < Math.abs(STEPS[best] - pixels)) {
            best = i;
         }
      }

      return best;
   }

   public static void choose(int step) {
      choosePixels(STEPS[step]);
   }

   /** Also what lies between the steps, as it can stand in uranium.properties. */
   public static void choosePixels(int pixels) {
      if (Detail.pixels != pixels) {
         Detail.pixels = pixels;
         DistantLand.detailChanged();
         save();
      }
   }

   /** Before Stairs and Fences are switched on: without the line, the next start would take them for an Ultra from before. */
   public static void save() {
      try {
         CHOICES.setNumber(NAME, pixels);
      } catch (IOException e) {
         Uranium.LOGGER.error("Could not save the detail of distant land", e);
      }
   }
}
