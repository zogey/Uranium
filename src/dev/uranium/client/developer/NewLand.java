package dev.uranium.client.developer;
import java.util.List;

/** What the player chose for the test into new land. Kept until the game closes. 
 * default is 30 seconds. Max is 60 since above 60 the performance is not likely going to change 
 * 
*/
public final class NewLand {
   private static int seconds = 30;
   private static int speed = 128;
   private static final List<Integer> SPEEDS = List.of(32, 48, 64, 80, 96, 128, 160, 200, 250);

   private NewLand() {
   }

   public static int seconds() {
      return seconds;
   }

   public static int speed() {
      return speed;
   }

   public static double speedFraction() {
      return SPEEDS.indexOf(speed) / (double)(SPEEDS.size() - 1);
   }

   public static void setSeconds(int value) {
      seconds = Math.clamp(value, 15, 60);
   }

   public static void setSpeed(int index) {
      speed = Math.clamp(SPEEDS.get(index), 30, 250);
   }
}
