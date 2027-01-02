package dev.uranium.client.developer;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** What the player chose for the test into new land. Kept until the game closes. 
 * default is 30 seconds. Max is 60 since above 60 the performance is not likely going to change 
 * 
*/
public final class NewLand {
   private static int seconds = 30;
   private static int speed = 128;
   private static final List<Integer> SPEEDS = List.of(32, 48, 64, 80, 96, 128, 160, 200, 250);
   private static final int WIDEST = 8;   // most chunks checked to each side of the flight
   private static int side;
   private static int column;
   private static int seen;
   private static int there;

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

   static void resetCount() {
      // column starts at player render distance, so we don't count chunks that are already loaded when the test starts
      int distance = Minecraft.getInstance().options.getEffectiveRenderDistance();
      column = distance;
      // the server sends nothing far outside the render distance, so don't look there
      side = Math.min(WIDEST, distance);
      seen = 0;
      there = 0;
   }

   //this method is called once per frame during the test!
   static void count(ClientLevel level, double x) {
      int now = Mth.floor(x) >> 4;   // we get the current chunk (divide by 16, rounding down)
      while (column < now) {         // while instead of if because a slow frame may jump over a column
         column++;
         for (int z = -side; z <= side; z++) {
            seen++;
            if (level.getChunkSource().getChunk(column, z, ChunkStatus.FULL, false) != null) {
               there++;
            }
         }
      }
   }

   static Director.Extra result() {
      // no column was counted if the flight never got past the render distance, so there is no percentage to tell
      String percent = seen == 0 ? "?" : String.format(Locale.ROOT, "%.0f", there * 100.0 / seen);
      String tick = String.format(Locale.ROOT, "%.1f", Minecraft.getInstance().getSingleplayerServer().getAverageTickTimeNanos() / 1_000_000.0);
      return new Director.Extra(
         I18n.get("uranium.tests.newland.result", speed, seconds, percent, tick),
         I18n.get("uranium.tests.newland.chunks"),
         I18n.get("uranium.tests.newland.short", percent, tick)
      );
   }
}
