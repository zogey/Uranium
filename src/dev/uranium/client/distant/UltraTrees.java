package dev.uranium.client.distant;

import dev.uranium.distant.LandPlants;
import dev.uranium.distant.LandView;
import dev.uranium.generation.trees.FixedTrees;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

/**
 * Ultra Trees: close by, distant land never shows a guessed tree. It stands there without any until the trees of the real chunks are worked out, and those come before land that is further away.
 * Nobody can switch this on any more: since trees come at once it only leaves land bare. shortcut: the code is still here, it goes in test18.
 * Only in a world made with Fixed Trees, nowhere else can anybody know where its trees will stand. Everywhere else, and switched off, nothing is different.
 */
public final class UltraTrees {
   /** So many blocks around the player no tree is guessed. */
   public static final int DISTANCE = 1024;
   private static volatile boolean on;

   /** A piece without trees stays so for that many blocks more, or it would change to and fro at the border. */
   static final int AHEAD = 256;

   private UltraTrees() {
   }

   public static boolean isOn() {
      return on;
   }

   /** Only for the tests of this code. */
   public static void turn(boolean on) {
      UltraTrees.on = on;
   }

   /** Whether it changes anything in the world that is open. */
   public static boolean works() {
      return on && FixedTrees.isActive();
   }

   /** Where it works just now. coarse: wide pieces close by that only stand there until finer land comes. wide: other wide pieces close by, those may have guessed trees. guessed: pieces that came close with guessed trees. Those stay until the real ones are there, or they would vanish and come back. real: missing pieces in whose place a wider one shows real trees. It stays until they have theirs, so they wait. Nobody changes it afterwards. */
   record Near(double x, double z, LandView view, LongOpenHashSet coarse, LongOpenHashSet wide, LongOpenHashSet guessed, LongOpenHashSet real) {
      /** Blocks from the player to the closest place of this tile. */
      double away(long key) {
         double size = 32 << LandView.level(key);
         double fromX = LandView.tileX(key) * size;
         double fromZ = LandView.tileZ(key) * size;
         return Math.hypot(Math.max(0.0, Math.max(fromX - this.x, this.x - fromX - size)), Math.max(0.0, Math.max(fromZ - this.z, this.z - fromZ - size)));
      }

      /** Whether this wide piece shows no trees, as finer land comes in its place. */
      boolean isCoarse(long key) {
         return this.coarse.contains(key) || !LandPlants.hasExact(LandView.level(key)) && this.away(key) < DISTANCE && !this.wide.contains(key) && this.view.mayGetParts(key);
      }

      /** Whether this piece shows real trees or none. Wider ones never have the real ones. */
      boolean isNear(long key) {
         return LandPlants.hasExact(LandView.level(key)) && this.away(key) < DISTANCE;
      }
   }
}
