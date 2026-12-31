package dev.uranium.client.distant;

import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandView;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

final class LandPiece {
   final long key;
   final LandQuads shape;
   final int first;
   final AABB box;
   final long version;
   final boolean quick;
   final boolean byCard;
   /** Its trees don't know those of the pieces beside it. When nothing else is left to do, it is made once more. */
   final boolean isAlone;
   /** Its trees don't know those of the pieces around it, so crowns can be cut at its border. */
   boolean isLonely;
   /** With fixed trees: which of its lists are the exact ones, see ExactLists. 0: guessed, or grown alone. */
   int exactMask;
   /** One of its buildings wasn't worked out yet, so it isn't there or not exact. */
   boolean lacksBuilding;
   /** With Ultra Trees: the trees of the real chunks aren't there yet, and it shows none. */
   boolean withoutTrees;
   /** Not a single tree is shown. One that only waits for the rest of its lists has some already. */
   boolean isBareOfTrees() {
      return this.withoutTrees && this.exactMask == 0;
   }

   /** Whether trees would vanish if that one took the place of this one. */
   boolean losesTreesTo(LandPiece next) {
      return next.withoutTrees && this.shape.count() > 0 && (!this.withoutTrees || (this.exactMask & ~next.exactMask) != 0);
   }

   /** Its trees are guessed, or grew from lists that aren't those of the real chunks. Explored land is never guessed. */
   boolean isGuessed;
   /** With trees: how often one without any wanted its place. Without: how often it was made so although trees are shown there. After the second time guessed ones do. */
   volatile int refused;
   /** With Ultra Trees: in which look it was drawn last, and since when it waits to be drawn, in milliseconds, see LandChoice.isOutOfStep. Only the thread that chooses writes them once it is there. */
   volatile int drawnAt;
   volatile long waitsSince;
   volatile int waitedAt;
   volatile boolean old;
   /** What it was made with, see CalmColors and BlendedColors. */
   boolean calm;
   int blend;
   boolean lit;
   /** Its small plants have their real shape, see Sprouts. */
   boolean planted;
   /** When it was last close enough for them. */
   volatile long plantedUntil;
   /** Its trees have their vines, see Hangings, or they would have some if it were made with them. */
   boolean hung;
   boolean isBare;
   /** When the real shapes of its stairs and fences could last be seen, see Shapes. */
   volatile long shapedUntil;
   volatile long hungUntil;
   /** See SoftChanges: whether it comes or goes just now, since when, and whether its memory is given back afterwards. */
   boolean isChanging;
   long changedAt;
   boolean isLeft;
   int mark;
   /** Where it stands in DistantLand.chosen, if it is in there. Only the render thread reads and writes it. */
   int place;
   /** It was made with Distant Shading. */
   boolean shaded;
   int used;
   boolean gone;
   /** What the card said last, and in which frame it was asked, see HiddenLand. */
   boolean hidden;
   int checkedAt;
   @Nullable LandPiece next;

   LandPiece(long key, LandQuads shape, int first, long version, boolean quick, boolean byCard) {
      this(key, shape, first, version, quick, byCard, false);
   }

   LandPiece(long key, LandQuads shape, int first, long version, boolean quick, boolean byCard, boolean isAlone) {
      this.key = key;
      this.shape = shape.withoutQuads();
      this.first = first;
      this.version = version;
      this.quick = quick;
      this.byCard = byCard;
      this.isAlone = isAlone;
      this.box = box(key, shape.top()).setMinY(shape.bottom());
   }

   static AABB box(long key, double top) {
      double size = 32 << LandView.level(key);
      double x = LandView.tileX(key) * size;
      double z = LandView.tileZ(key) * size;
      return new AABB(x, 0.0, z, x + size, top, z + size);
   }
}
