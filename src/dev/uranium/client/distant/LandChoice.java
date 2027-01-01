package dev.uranium.client.distant;

import dev.uranium.distant.ExactLists;
import dev.uranium.distant.LandPlants;
import dev.uranium.distant.LandPrograms;
import dev.uranium.distant.LandQuads;
import dev.uranium.distant.LandView;
import dev.uranium.distant.Shapes;
import dev.uranium.distant.Sight;
import dev.uranium.distant.Hangings;
import dev.uranium.distant.Sprouts;
import dev.uranium.mixin.UraniumMixinPlugin;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

final class LandChoice implements LandView.Visitor {
   static final int HILLS = 200;
   private static final long PLANTS_STAY = 10000L;
   private static final double SHAPES_STAY = 1.25;
   private static final float IN_SIGHT = 8.0F;
   private static final int MANY = 24;
   /** Wider pieces are never closer than Ultra Trees reaches, except for a moment. */
   static final int WIDEST_KEPT = 4;
   /** A piece that is kept for its trees may have columns so many times as large in the picture as usual. */
   private static final double COARSER = 3.0;
   private static final float OUT_OF_VIEW = 1.0E9F;
   private static final float BESIDE_THE_MIDDLE = 1.0E8F;
   /** In the order of what is missing: before everything else but the coarsest tiles. As the bits of a float. */
   private static final int AIMED = 0x7E000000;
   private static final double UNKNOWN = 48.0;
   /** So far away the trees of the real chunks come before guessed land in the picture is finished. Further away they come after it, as their time is missing for that land: with 384 it was guessed up to a quarter longer. */
   private static final float EXACT_FIRST = Integer.getInteger("uranium.distant.trees_first", 256);
   /** For tests: as before, all land ends at 200. */
   static volatile boolean flatView = Boolean.getBoolean("uranium.distant.flatView");
   static final boolean FLAT = UraniumMixinPlugin.states().isOn("distant.flat_land");
   private static final double FLATTEST = 8.0;
   /** How high a tile may be in the picture, in pixels. More saves more, but then hills against the sky get steps. */
   private static final double HEIGHT = Math.clamp(Double.parseDouble(System.getProperty("uranium.distant.flat", "1")), 0.1, 16.0);
   private final Long2ObjectOpenHashMap<LandPiece> pieces;
   private final RealChunks real;
   private final Vec3 camera;
   private final Sight sight;
   /** What the player zooms in on. */
   private final Sight middle;
   final LandView view;
   private final double finer;
   private final double aside;
   final int turn;
   private final int coarsest;
   private final LongArrayList missing = new LongArrayList();
   private final LongArrayList missingOrder = new LongArrayList();
   /** In a zoom, what is missing outside of the picture. */
   private final LongArrayList asideOrder = new LongArrayList();
   private final LongArrayList simplePieces = new LongArrayList();
   private final LongOpenHashSet simpleKeys = new LongOpenHashSet();
   private final LongArrayList simpleOrder = new LongArrayList();
   private final LongOpenHashSet later = new LongOpenHashSet();
   private final LongOpenHashSet old = new LongOpenHashSet();
   private final LongArrayList alone = new LongArrayList();
   private final LongArrayList aloneOrder = new LongArrayList();
   /** Those of them in the picture that only wait for the exact building. */
   private final LongArrayList unbuilt = new LongArrayList();
   private final LongArrayList unbuiltOrder = new LongArrayList();
   /** Those of them in the picture whose crowns can be cut. */
   private final LongArrayList lonely = new LongArrayList();
   private final LongArrayList lonelyOrder = new LongArrayList();
   /** Only with fixed trees: which lists are exact now, and the stage that is on its way. After make: the ones that hold from now on. */
   @Nullable ExactLists lists;
   TreeStages.@Nullable Stage stage;
   /** What did not come in time for its stage. */
   LongOpenHashSet late = new LongOpenHashSet();
   /** With Ultra Trees every stage waits for all its pieces, but not for these: they were late twice. */
   LongOpenHashSet hopeless = new LongOpenHashSet();
   int mostLists = TreeStages.MOST;
   /** The one after it, whose pieces are made already while the last ones of that stage are on their way. Null most of the time. */
   TreeStages.@Nullable Stage nextStage;
   boolean mayOverlap;
   /** Pieces of the stage still arrive. If not, nothing else waits for it. */
   boolean isStageMoving = true;
   /** Those pieces of the stage that are still shown. */
   final LongOpenHashSet alive = new LongOpenHashSet();
   /** With Ultra Trees: new pieces that belong to the running stage. */
   final LongArrayList joining = new LongArrayList();
   /** Pieces that aren't drawn yet and that the running stage reaches. They are made for it, but it doesn't wait for them. */
   final LongArrayList expected = new LongArrayList();
   /** With Ultra Trees: pieces that wait to be drawn until they have the same trees as those beside them. */
   private final LongLinkedOpenHashSet outOfStep = new LongLinkedOpenHashSet();
   private final List<LandPiece> fine = new ArrayList<>();
   /** Finished or guessed pieces that don't have the trees of the real chunks yet, although this world has them. */
   final LongArrayList inexact = new LongArrayList();
   private final LongArrayList inexactOrder = new LongArrayList();
   /** Null without Ultra Trees, and in all worlds where they do nothing. */
   /** Null without Ultra Trees, and while they rest, see UltraPause. */
   UltraTrees.@Nullable Near near;
   /** With Ultra Trees, while the player moves: where they will be soon, seen from the camera. */
   double aheadX;
   double aheadZ;
   /** Where trees have been shown. It goes on from look to look. */
   SeenTrees seen = new SeenTrees();
   /** Whether this is the first look after a teleport. */
   boolean hasJumped;
   /** Whether alive is filled. Without it nobody knows if the stage is complete. */
   boolean knowsStage;
   int closeInView;
   /** Nothing is missing in the picture and nothing in it is only guessed. */
   boolean hasView;
   /** Finished pieces in the picture whose crowns can be cut, the closest first. They are at the end of the keys as well. Empty until there is a view: before that they would only be made alone again. */
   long[] trees = new long[0];
   /** All finished pieces that may be made once more now, for their trees or buildings. What is begun and not among them any more is dropped. */
   final LongOpenHashSet repairs = new LongOpenHashSet();
   /** Which of the keys have a finished piece whose crowns aren't cut. Whatever they are made anew for, it must not come back with cut ones. */
   final LongOpenHashSet whole = new LongOpenHashSet();
   /** Which of the repairs are pieces in the picture that stand there without their exact building. They don't wait for land that nobody sees, and are begun only now that there is time for a building. */
   final LongOpenHashSet building = new LongOpenHashSet();
   /** Which of the keys get the trees of the real chunks at once, before anything further away is finished: with fixed trees one sees how they change. Empty in all other worlds. */
   final LongOpenHashSet exact = new LongOpenHashSet();
   final List<LandPiece> chosen;
   final LandOrder order;
   long[] keys = new long[0];
   /** So many of them, from the first on, are missing in the picture, or coarse land in it waits for them. */
   int first;
   /** In a zoom: the places somebody looks at, see LandAim. Null for none. */
   double @Nullable [] aims;
   /** So many of them, from the first on, are missing there. */
   int aimed;
   /** Finer pieces come with their real trees at once, and the coarser one stays until then. */
   static final boolean ONCE = UraniumMixinPlugin.states().isOn("distant.trees_at_once");
   final BitSet quick = new BitSet();
   /** Which of the keys get their small plants in their real shape. */
   final BitSet planted = new BitSet();
   /** Which of them get their vines, moss and hanging roots: in a zoom, in view and as near as the small plants. */
   final BitSet hung = new BitSet();
   private final LongArrayList bare = new LongArrayList();
   private final LongArrayList bareOrder = new LongArrayList();
   private final LongArrayList overgrown = new LongArrayList();
   private final double plants;
   private final long now;
   /** When to look again, because plants that nobody is close to any more can go then. 0 for never. */
   long again;
   int missingInView;
   /** Guessed pieces in the picture. */
   int simpleInView;
   int simple;
   boolean complete = true;
   boolean finished;
   /** All land is there and nothing is guessed any more. */
   boolean isCalm;
   /** Hardly anything is there, as after joining or a teleport. A flight never leaves so much open. */
   boolean isFresh;

   LandChoice(Long2ObjectOpenHashMap<LandPiece> pieces, RealChunks real, Vec3 camera, Sight sight, Sight middle, LandView view, double finer, double aside, int turn, LandOrder order, double plants, long now) {
      this.pieces = pieces;
      this.real = real;
      this.camera = camera;
      this.sight = sight;
      this.middle = middle;
      this.view = view;
      this.finer = finer;
      this.aside = aside;
      this.turn = turn;
      this.order = order;
      this.plants = plants;
      this.now = now;
      this.near = UltraTrees.works() ? new UltraTrees.Near(camera.x, camera.z, view, new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet(), new LongOpenHashSet()) : null;
      this.coarsest = view.coarsest();
      this.chosen = new ArrayList<>(pieces.size());
   }

   void make() {
      if (this.near == null || this.hasJumped) {
         this.seen.clear();
      } else {
         // A piece can have got its trees since the last look, or Ultra Trees were just switched on: what is in the picture already shows them.
         List<LandPiece> drawn = new ArrayList<>();

         for (LandPiece piece : this.pieces.values()) {
            if (piece.drawnAt > 0 && piece.drawnAt >= this.turn - 1) {
               drawn.add(piece);
            }
         }

         if (this.seen.wasWhole) {
            this.seen.look(drawn, this.near, this);
         } else {
            this.seen.note(drawn, this.near, this);
         }
      }

      this.view.visit(this);
      this.seen.wasWhole = this.near == null && this.missingInView == 0;
      if (this.near != null) {
         this.seen.look(this.chosen, this.near, this);
      }

      this.sort();
      this.collect();
   }

   /** In a zoom the middle of the picture comes first, because there may be more in it than fits. */
   private boolean isAside(long key) {
      return this.finer > 1.0 && !canBeSeen(this.camera, this.middle, this.place(key));
   }

   private boolean isInView(long key) {
      return canBeSeen(this.camera, this.sight, flatView ? LandPiece.box(key, 200.0) : this.place(key));
   }

   /**
    * Where the land of a tile is, also of one that isn't there yet: between the lowest and the highest place of the closest coarser tile that is. Land doesn't
    * end at any fixed height, and what counts as out of view stays coarse in a zoom.
    */
   private AABB place(long key) {
      LandPiece piece = this.known(key);
      if (piece == null) {
         return LandPiece.box(key, LandQuads.TALLEST).setMinY(-64.0);
      }

      // Finer land has trees and peaks that the coarser one doesn't know.
      double more = piece.key == key ? 0.0 : UNKNOWN;
      return LandPiece.box(key, Math.max(200.0, piece.shape.top() + more)).setMinY(Math.min(0.0, piece.shape.bottom() - more));
   }

   /** This tile, or else the closest coarser one that is there. */
   private @Nullable LandPiece known(long key) {
      int x = LandView.tileX(key);
      int z = LandView.tileZ(key);
      int level = LandView.level(key);

      for (int up = 0; level + up <= this.coarsest; up++) {
         LandPiece piece = (LandPiece)this.pieces.get(LandView.key(level + up, x >> up, z >> up));
         if (piece != null && piece.shape.count() > 0) {
            return piece;
         }
      }

      return null;
   }

   /** From above, mountains are closer than the ground at 200 that the height is counted from. */
   @Override
   public double above(long key, double height) {
      if (height == 0.0 || flatView) {
         return height;
      }

      LandPiece piece = this.known(key);
      return piece == null ? height : Math.clamp(this.camera.y - piece.shape.top(), 0.0, height);
   }

   private float away(long key) {
      double size = 32 << LandView.level(key);
      return (float)Math.hypot((LandView.tileX(key) + 0.5) * size - this.camera.x, (LandView.tileZ(key) + 0.5) * size - this.camera.z);
   }

   static boolean canBeSeen(Vec3 camera, Sight sight, AABB box) {
      return sight.canSee(box.minX - camera.x, box.minY - camera.y, box.minZ - camera.z, box.maxX - camera.x, box.maxY - camera.y, box.maxZ - camera.z);
   }

   @Override
   public boolean isReady(long key) {
      LandPiece piece = (LandPiece)this.pieces.get(key);
      if (this.near != null && piece != null && !piece.withoutTrees) {
         this.near.wide().add(key);
      }

      if (this.near != null && this.near.isNear(key) && (piece != null && showsGuessed(piece) || this.seen.isGuessed(key))) {
         // Whatever is made here has trees everywhere: the real ones of the lists that are in the picture, and guessed ones for the rest. It doesn't matter which piece showed them, or whether this one is drawn.
         this.near.guessed().add(key);
      }

      // Finer land is drawn in its place, and that is right. Nothing is asked for that nobody needs.
      boolean isBehind = this.near != null && this.arePartsDrawn(key) && this.view.isCloseEnough(this, key);

      if (this.isLeftBare(piece) && this.arePartsDrawn(key)) {
         piece.used = this.turn;
         this.old.add(key);
         return true;
      }

      if (this.near == null && piece != null && piece.withoutTrees && !this.isDrawn(key) && this.real.covers(key, false, 0) != 2 && this.hasTreesAbove(key)) {
         // Ultra Trees were switched off, and this one was made without trees for them. What is drawn there has some, so it stays until this one is made again. Then it gets trees as everywhere else.
         piece.used = this.turn;
         return false;
      }

      if ((piece == null || this.lacksTrees(piece)) && this.keepsParts(key)) {
         // The finer ones are drawn in its place. If they aren't needed any more it is made with trees, and then it takes over.
         if (this.hasSeenTrees(key) && !this.seen.isArriving()) {
            this.near.wide().add(key);
         }

         if (piece == null) {
            this.later.add(key);
         } else {
            piece.used = this.turn;
            if (!this.view.isCloseEnough(this, key)) {
               if (this.cutsCrowns(piece)) {
                  // It is made with the lists of the picture, and then it shows these crowns as well.
                  this.outOfStep.add(key);
               } else {
                  this.old.add(key);
               }
            }
         }

         this.askForTrees(key);
         return true;
      }

      if (piece != null && !isBehind && this.isOutOfStep(piece) && (this.isStoodIn(key) || this.arePartsDrawn(key))) {
         piece.used = this.turn;
         this.outOfStep.add(key);
         // With finer ones in its place those are drawn, see keepsParts.
         return this.arePartsDrawn(key);
      } else if (piece != null && !isBehind && this.lacksTrees(piece) && this.takesTreesAway(key)) {
         piece.used = this.turn;
         return false;
      } else if (piece != null) {
         piece.used = this.turn;
         // Asked for more than once: for itself, and before the coarser one above it goes.
         if (piece.quick && this.simpleKeys.add(key)) {
            float distance = this.away(key);
            this.simpleOrder.add((long)Float.floatToIntBits(distance + (!this.isInView(key) ? OUT_OF_VIEW : this.isAside(key) ? BESIDE_THE_MIDDLE : 0.0F)) << 32 | this.simplePieces.size());
            this.simplePieces.add(key);
            if (this.near != null && showsGuessed(piece) && this.near.isNear(key)) {
               // Also while it isn't drawn because the ones beside it are missing.
               this.near.guessed().add(key);
            }
         } else if (piece.old && !piece.quick) {
            this.old.add(key);
         }

         return true;
      } else {
         if (!this.real.isBuilt(key) || this.real.covers(key, false, 0) != 2 && this.isInView(key)) {
            return false;
         }

         this.later.add(key);
         return true;
      }
   }

   @Override
   public double times(long key) {
      if (this.finer <= 1.0 && this.aside == 1.0) {
         return 1.0;
      }

      return this.isInView(key) ? Math.max(1.0, this.finer) : 1.0 / this.aside;
   }

   /**
    * If all of a tile, from its lowest to its highest place, is half as high as a pixel, nobody sees columns that are twice as wide: they only have one color
    * together. A hill is higher and keeps its columns, so the line against the sky is off by less than a pixel.
    */
   @Override
   public double flatter(long key, double distance) {
      LandPiece piece = FLAT ? (LandPiece)this.pieces.get(key) : null;
      return piece == null || piece.shape.count() == 0 ? 1.0 : flatter((piece.shape.top() - piece.shape.bottom()) / HEIGHT, distance, this.view.detail() * this.times(key));
   }

   static double flatter(double tall, double distance, double detail) {
      return Math.clamp(distance / (Math.max(1.0 / HEIGHT, tall) * detail), 1.0, FLATTEST);
   }

   /**
    * Whether this piece should have its plants in their real shape: close, and not where real chunks are drawn anyway. Only a zoom reaches so far that it matters
    * which of them are in view. Without one the choice isn't made again when you turn, so all around you get them.
    */
   private boolean isPlanted(long key, @Nullable LandPiece piece) {
      if (!Sprouts.ON || LandView.level(key) != 0) {
         return false;
      }

      if (this.isClose(key, piece) && (this.finer <= 1.0 || this.isInView(key))) {
         if (piece != null) {
            piece.plantedUntil = this.now + PLANTS_STAY;
         }

         return true;
      }

      // Looking around, or zooming again soon, must not make them all once more.
      return piece != null && piece.planted && this.now < piece.plantedUntil;
   }

   /** Whether the trees of this piece should have their vines. Never without a zoom, so nothing costs more there. */
   private boolean isHung(long key, @Nullable LandPiece piece) {
      if (!Hangings.isShown() || LandView.level(key) != 0) {
         return false;
      }

      if (this.finer > 1.0 && this.isClose(key, piece) && this.isInView(key)) {
         if (piece != null) {
            piece.hungUntil = this.now + PLANTS_STAY;
         }

         return true;
      }

      return piece != null && piece.hung && this.now < piece.hungUntil;
   }

   /** Real shapes come where a block is large enough to see them, in a zoom only in the picture, and stay a while like plants. */
   private void shape(long key, LandPiece piece) {
      int x = LandView.tileX(key) * 32;
      int z = LandView.tileZ(key) * 32;
      if (piece.shape.isPlain()) {
         if (Shapes.isClose(x, z, 1.0) && (this.finer <= 1.0 || this.isInView(key)) && !this.bare.contains(key)) {
            this.bareOrder.add((long)Float.floatToIntBits((float)this.view.distance(0, LandView.tileX(key), LandView.tileZ(key))) << 32 | this.bare.size());
            this.bare.add(key);
         }
      } else if (Shapes.isClose(x, z, SHAPES_STAY)) {
         piece.shapedUntil = this.now + PLANTS_STAY;
      } else if (this.now >= piece.shapedUntil) {
         if (!this.overgrown.contains(key)) {
            this.overgrown.add(key);
         }
      } else {
         this.again = this.again == 0L ? piece.shapedUntil : Math.min(this.again, piece.shapedUntil);
      }
   }

   private boolean isClose(long key, @Nullable LandPiece piece) {
      double above = piece == null || piece.shape.count() == 0 ? 0.0 : Math.max(0.0, this.camera.y - piece.shape.top());
      return Math.hypot(this.view.distance(0, LandView.tileX(key), LandView.tileZ(key)), above) < this.plants && this.real.covers(key, false, 0) != 2;
   }

   @Override
   public void draw(long key) {
      LandPiece piece = (LandPiece)this.pieces.get(key);
      if (piece != null) {
         this.chosen.add(piece);
         piece.drawnAt = this.turn;
         piece.waitsSince = 0L;
         if ((Sprouts.ON || Hangings.ON) && !piece.quick && !piece.old && LandView.level(key) == 0) {
            boolean isPlanted = this.isPlanted(key, piece);
            boolean isHung = this.isHung(key, piece);
            if (isPlanted && !piece.planted || isHung && piece.isBare) {
               this.bareOrder.add((long)Float.floatToIntBits((float)this.view.distance(0, LandView.tileX(key), LandView.tileZ(key))) << 32 | this.bare.size());
               this.bare.add(key);
            } else if (!isPlanted && piece.planted || !isHung && piece.hung) {
               this.overgrown.add(key);
            } else {
               if (isPlanted) {
                  this.again = this.again == 0L ? piece.plantedUntil : Math.min(this.again, piece.plantedUntil);
               }

               if (isHung && piece.hung) {
                  this.again = this.again == 0L ? piece.hungUntil : Math.min(this.again, piece.hungUntil);
               }
            }
         }

         if (Shapes.DRAWN && (piece.shape.isPlain() || piece.shape.hasShapes()) && !piece.quick && !piece.old && !piece.isAlone) {
            this.shape(key, piece);
         }

         boolean isForBuilding = piece.lacksBuilding || piece.isAlone && !piece.isLonely;
         if (piece.withoutTrees && !piece.old && !piece.quick && !this.waitsForTrees(key)) {
            // Switched off, or the player has gone away: it gets trees as everywhere else.
            if (this.near != null) {
               this.near.wide().add(key);
            }

            this.old.add(key);
         }

         boolean isStaged = this.lists != null && LandPlants.hasExact(LandView.level(key));
         if (isStaged) {
            this.fine.add(piece);
            if (this.near != null && (showsGuessed(piece) || !piece.withoutTrees && piece.refused > 0) && this.near.isNear(key)) {
               this.near.guessed().add(key);
            }

            // Also one that waits for its building: its trees come first, then the building. And one that is outdated: beside the real chunks these stayed guessed until all other land was there.
            if (piece.quick || piece.isLonely || piece.withoutTrees || this.near != null && piece.isGuessed) {
               float away = this.away(key);
               boolean isInView = this.isInView(key);
               long tier = away < EXACT_FIRST ? (isInView ? 0L : 2L) : isInView ? 1L : 3L;
               if (this.near != null && !piece.quick && !piece.isLonely && !piece.withoutTrees) {
                  // Nothing guessed can be seen in it, as on the sea. It has time.
                  tier = 3L;
               } else if (this.near != null) {
                  // Those nearby come before all others, whether they are in view or not. In a flight those along the way come next, or the trees would always be worked out where the player is already.
                  // But first the closest ones, as without Ultra Trees: the way is long, and with few threads the player flew over guessed trees while real ones were made far ahead.
                  boolean isOnTheWay = this.isMoving() && away >= EXACT_FIRST;
                  away = isOnTheWay ? (float)this.awayFromPath(key) : away;
                  tier = away < UltraTrees.DISTANCE ? (isInView ? 0L : 1L) : isInView ? 2L : 3L;
                  away += isOnTheWay ? EXACT_FIRST : 0.0F;
               }

               this.inexactOrder.add(tier << 60 | (long)Float.floatToIntBits(away + (this.isAside(key) ? BESIDE_THE_MIDDLE : 0.0F)) << 28 | this.inexact.size());
               this.inexact.add(key);
            }
         }

         if (isStaged && piece.isLonely) {
            // It comes with its stage.
         } else if (piece.isLonely && !isForBuilding && !piece.old && this.isInView(key)) {
            this.lonelyOrder.add((long)Float.floatToIntBits(this.away(key) + (this.isAside(key) ? BESIDE_THE_MIDDLE : 0.0F)) << 32 | this.lonely.size());
            this.lonely.add(key);
         } else if (piece.isAlone && !piece.old && this.isInView(key)) {
            this.unbuiltOrder.add((long)Float.floatToIntBits(this.away(key) + (this.isAside(key) ? BESIDE_THE_MIDDLE : 0.0F)) << 32 | this.unbuilt.size());
            this.unbuilt.add(key);
         } else if (piece.isAlone && !piece.old) {
            this.aloneOrder.add((long)Float.floatToIntBits((float)this.view.distance(LandView.level(key), LandView.tileX(key), LandView.tileZ(key))) << 32 | this.alone.size());
            this.alone.add(key);
         }
      }
   }

   /** Also the first quick version of a piece has guessed trees, unless it says that it has none. */
   private static boolean showsGuessed(LandPiece piece) {
      return !piece.withoutTrees && (piece.isGuessed || piece.quick);
   }

   /**
    * The one rule with Ultra Trees: where trees are shown, whether real or guessed, no piece without any takes their place, neither a finer nor a wider one. It counts as missing, so the others stay
    * until it has trees. Below real chunks nobody sees it.
    */
   private boolean takesTreesAway(long key) {
      return this.hasSeenTrees(key) && this.real.covers(key, false, 0) != 2 && this.hasTreesAbove(key);
   }

   /** This piece is made next and must have trees. The real ones only if it is sure that they can come. */
   private void askForTrees(long key) {
      if (!this.near.isNear(key) || !this.hasSeenTrees(key)) {
         return;
      }

      LandPiece bare = (LandPiece)this.pieces.get(key);
      if (bare != null) {
         bare.refused = Math.max(1, bare.refused);
      }

      int level = LandView.level(key);
      boolean isReal = this.lists != null && (bare == null || bare.refused <= 1) && TreeStages.mask(this.stage == null ? this.lists : this.stage.before, key) == ExactLists.all(level);
      (isReal ? this.near.real() : this.near.guessed()).add(key);
   }

   private boolean hasSeenTrees(long key) {
      return this.near != null && LandView.level(key) <= WIDEST_KEPT && this.near.away(key) < UltraTrees.DISTANCE + UltraTrees.AHEAD && this.seen.isIn(key);
   }

   /** Finer land with trees stays until the wider piece has some, too, but only if it is there in the whole place: otherwise there would be a hole. */
   @Override
   public boolean keepsParts(long key) {
      if (this.isLeftBare((LandPiece)this.pieces.get(key)) && this.arePartsDrawn(key)) {
         return true;
      }

      if (this.near == null || LandView.level(key) == 0 || LandView.level(key) > WIDEST_KEPT || this.near.away(key) >= UltraTrees.DISTANCE + UltraTrees.AHEAD) {
         return false;
      }

      LandPiece piece = (LandPiece)this.pieces.get(key);
      if (piece != null && this.arePartsDrawn(key) && (this.view.isCloseEnough(this, key) || this.isOutOfStep(piece))) {
         return true;
      }

      return (piece == null || this.lacksTrees(piece) && this.hasSeenTrees(key) || this.cutsCrowns(piece)) && this.arePartsThere(key);
   }

   /**
    * Whether finer land in its place shows crowns that this one would show, too, if it were made with the lists of the picture. SeenTrees doesn't count a place that only shows crowns reaching into it
    * from the next one, or guessed trees would come there, but those crowns are cut off as well if a piece without any tree takes over.
    */
   private boolean cutsCrowns(LandPiece piece) {
      return piece.isBareOfTrees() && this.lists != null && LandPlants.hasExact(LandView.level(piece.key)) && this.maskNow(piece.key) != 0 && this.showsCrowns(piece.key);
   }

   private boolean showsCrowns(long key) {
      for (int i = 0; i < 4 && LandView.level(key) > 0; i++) {
         long part = part(key, i);
         if (this.isDrawn(part) ? ((LandPiece)this.pieces.get(part)).exactMask != 0 : this.showsCrowns(part)) {
            return true;
         }
      }

      return false;
   }

   /**
    * The rule against cut crowns: while a stage is on its way, no piece that its new lists reach comes into the picture, and afterwards only with the same lists as the ones beside it. So what is drawn
    * when the stage is over is what it was made for. What was drawn in this place stays, but not for longer than a stage waits.
    */
   private boolean isOutOfStep(LandPiece piece) {
      if (this.near == null || this.lists == null || this.hasJumped || piece.drawnAt > 0 && piece.drawnAt >= this.turn - 1 || !LandPlants.hasExact(LandView.level(piece.key))) {
         return false;
      }

      if (piece.exactMask == this.maskNow(piece.key) && !this.isReached(piece.key)) {
         return false;
      }

      long now = System.nanoTime() / 1000000L;
      if (piece.waitsSince == 0L || piece.waitedAt < this.turn - 1) {
         piece.waitsSince = now;
      }

      piece.waitedAt = this.turn;

      long left = TreeStages.LONGEST_ULTRA - (now - piece.waitsSince);
      if (left > 0L) {
         // If nothing arrives and the player stands still, nobody would look again. By the clock of the game, which begins elsewhere.
         this.again = this.again == 0L ? this.now + left : Math.min(this.again, this.now + left);
      }

      return left > 0L;
   }

   /** Which of its lists are in the picture. */
   private int maskNow(long key) {
      return TreeStages.mask(this.stage == null ? this.lists : this.stage.before, key);
   }

   /** Whether the running stage brings new lists for this piece. */
   private boolean isReached(long key) {
      return this.stage != null && TreeStages.mask(this.stage.before, key) != TreeStages.mask(this.stage.lists, key);
   }

   /** It isn't drawn in this look, because a wider one stays in its place. */
   private boolean waits(long key, LandPiece piece) {
      return !this.arePartsDrawn(key) && this.isStoodIn(key) && this.isOutOfStep(piece);
   }

   /** It only shows crowns that reach into it from outside. One that is drawn already stays. */
   private boolean lacksOwnTrees(LandPiece piece) {
      int own = LandView.level(piece.key) == 0 ? 1 << 4 : 1 << 5 | 1 << 6 | 1 << 9 | 1 << 10;
      return piece.withoutTrees && LandPlants.hasExact(LandView.level(piece.key)) && !(piece.drawnAt > 0 && piece.drawnAt >= this.turn - 1) && (piece.exactMask & own) != own;
   }

   /** Trees would vanish if this one took the place of what is drawn there: it has none, or only those of some lists while the others show guessed ones. */
   private boolean lacksTrees(LandPiece piece) {
      return piece.isBareOfTrees() || this.lacksOwnTrees(piece) || piece.withoutTrees && !this.isDrawn(piece.key) && this.seen.isGuessed(piece.key);
   }

   private boolean isDrawn(long key) {
      LandPiece piece = (LandPiece)this.pieces.get(key);
      return piece != null && piece.drawnAt > 0 && piece.drawnAt >= this.turn - 1;
   }

   /** Whether a wider piece was drawn in this place at the last look. */
   private boolean isStoodIn(long key) {
      for (int up = 1; up <= WIDEST_KEPT && LandView.level(key) + up <= this.coarsest; up++) {
         long above = LandView.key(LandView.level(key) + up, LandView.tileX(key) >> up, LandView.tileZ(key) >> up);
         if (this.isDrawn(above)) {
            return this.isFineEnough(above);
         }
      }

      return false;
   }

   /** Ultra Trees were switched off, and this one still has none. Finer ones with trees stay in its place until it is made again. */
   private boolean isLeftBare(@Nullable LandPiece piece) {
      return this.near == null && piece != null && piece.withoutTrees && !(piece.drawnAt > 0 && piece.drawnAt >= this.turn - 1);
   }

   private boolean arePartsDrawn(long key) {
      return LandView.level(key) > 0 && this.isDrawn(part(key, 0)) && this.isDrawn(part(key, 1)) && this.isDrawn(part(key, 2)) && this.isDrawn(part(key, 3));
   }

   private boolean hasTreesAbove(long key) {
      int level = LandView.level(key);

      for (int up = 1; up <= WIDEST_KEPT && level + up <= this.coarsest; up++) {
         LandPiece piece = (LandPiece)this.pieces.get(LandView.key(level + up, LandView.tileX(key) >> up, LandView.tileZ(key) >> up));
         if (piece != null && !piece.isBareOfTrees()) {
            return this.isFineEnough(piece.key);
         }
      }

      return false;
   }

   /** Whether this wide piece may stay a while longer than usual. Trees that vanish are better than land out of slabs in front of the player. */
   private boolean isFineEnough(long key) {
      int level = LandView.level(key);
      double away = Math.hypot(this.view.distance(level, LandView.tileX(key), LandView.tileZ(key)), this.view.height());
      return level <= 1 || away * COARSER >= (double)this.view.detail() * (1 << level);
   }

   private boolean arePartsThere(long key) {
      for (int i = 0; i < 4; i++) {
         long part = part(key, i);
         LandPiece piece = (LandPiece)this.pieces.get(part);
         // Below real chunks nothing is drawn, so there none has to be, as in isReady.
         boolean isThere = piece == null ? this.real.isBuilt(part) && (this.real.covers(part, false, 0) == 2 || !this.isInView(part)) : !(this.lacksTrees(piece) && this.hasSeenTrees(part)) && !this.waits(part, piece);
         if (!isThere && !this.keepsParts(part)) {
            return false;
         }
      }

      return true;
   }

   private static long part(long key, int i) {
      return LandView.key(LandView.level(key) - 1, LandView.tileX(key) * 2 + (i & 1), LandView.tileZ(key) * 2 + (i >> 1));
   }

   /** Also those that aren't drawn just now. Otherwise their lists would no longer count as real, and they would be made again with fewer. */
   private List<LandPiece> withRealTrees() {
      List<LandPiece> all = new ArrayList<>();

      for (LandPiece piece : this.pieces.values()) {
         if (piece.exactMask != 0) {
            all.add(piece);
         }
      }

      return all;
   }

   boolean isMoving() {
      return this.aheadX != 0.0 || this.aheadZ != 0.0;
   }

   /** Blocks from the middle of this tile to the way that the player will soon have gone. */
   private double awayFromPath(long key) {
      double size = 32 << LandView.level(key);
      double x = (LandView.tileX(key) + 0.5) * size - this.camera.x;
      double z = (LandView.tileZ(key) + 0.5) * size - this.camera.z;
      double on = Math.clamp((x * this.aheadX + z * this.aheadZ) / (this.aheadX * this.aheadX + this.aheadZ * this.aheadZ), 0.0, 1.0);
      return Math.hypot(x - on * this.aheadX, z - on * this.aheadZ);
   }

   /** Whether a piece without trees may stay so for now: close by until the real ones are there, and a wide one until finer land comes. */
   private boolean waitsForTrees(long key) {
      if (this.near == null) {
         return false;
      }

      double away = this.near.away(key);
      return LandPlants.hasExact(LandView.level(key)) ? away < UltraTrees.DISTANCE + UltraTrees.AHEAD : away < UltraTrees.DISTANCE && (this.keepsParts(key) || this.view.getsParts(this, key));
   }

   @Override
   public void missing(long key, double distance) {
      int level = LandView.level(key);
      if (this.outOfStep.contains(key)) {
         // It is there, see exactKeys.
         return;
      }

      boolean hasTreesNow = this.hasSeenTrees(key);
      boolean isRefused = hasTreesNow && this.pieces.containsKey(key);
      if (this.near != null && (!hasTreesNow || this.seen.isArriving()) && !LandPlants.hasExact(level) && distance < UltraTrees.DISTANCE && (this.view.mayGetParts(key) || this.view.hasParts(this, key))) {
         this.near.coarse().add(key);
      } else if (hasTreesNow && !this.seen.isArriving()) {
         this.near.wide().add(key);
      }

      if (hasTreesNow) {
         this.askForTrees(key);
      }

      boolean first = level == this.coarsest;
      this.complete &= !first;
      // A coarser tile stays until all four of its parts are there, so in the picture it needs those as well that are out of it.
      boolean inView = this.isInView(key) || !first && this.isInView(LandView.key(level + 1, LandView.tileX(key) >> 1, LandView.tileZ(key) >> 1));
      // One that only lacks its trees leaves no gap, so the stages of real trees go on.
      this.missingInView += inView && !isRefused ? 1 : 0;
      this.closeInView = this.closeInView + (inView && !isRefused && !LandPrograms.isFar(level) ? 1 : 0);
      float urgency = first
         ? Float.MAX_VALUE
         : (float)((1 << level) / Math.max(1.0, Math.hypot(distance, this.view.height()))) * (inView ? (this.isAside(key) ? 1.0F : 8.0F) * (float)Math.max(1.0, this.finer) : 1.0F);
      // The coarser tile only goes when all four parts are there, so all of them count as looked at. At each place the coarser land comes first, because it is there sooner.
      int aim = this.aims == null || first || !inView ? -1 : LandAim.first(this.aims, level + 1, LandView.tileX(key) >> 1, LandView.tileZ(key) >> 1);
      this.aimed += aim < 0 ? 0 : 1;
      int bits = aim < 0 ? Float.floatToIntBits(urgency) : AIMED - 32 * aim + level;
      (first || inView ? this.missingOrder : this.asideOrder).add((long)bits << 32 | this.missing.size());
      this.missing.add(key);
   }

   int mostQuads;

   private void sort() {
      this.order.clear(this.chosen.size(), this.camera.x, this.camera.z);

      for (LandPiece piece : this.chosen) {
         AABB box = piece.box;
         this.order.add(box.minX, box.minZ, box.maxX, box.maxZ, box.minY, box.maxY, piece.shape.floor());
      }

      this.order.sort();
      this.order.write(this.chosen);

      for (LandPiece piece : this.chosen) {
         this.mostQuads = Math.max(this.mostQuads, piece.shape.count());
      }
   }

   /** The pieces of the stage that are to be made. If there is none, the next one begins, as soon as what is more urgent is done. */
   private long[] exactKeys() {
      // Not while something is missing in the picture: their lists would hold it up. In a flight something always is, so there with Ultra Trees they only come behind it, see collect. What is missing
      // out of the picture doesn't count: with much land behind the player no stage went on for the first 12 seconds of a flight.
      boolean isAhead = this.near != null && this.isMoving() && this.missingInView <= this.chosen.size() / 4;
      if (this.lists == null || this.missingInView > 0 && !isAhead) {
         return new long[0];
      }

      if (this.near != null) {
         // Switched on while there were two.
         this.nextStage = null;
      }

      long[] codes = this.inexactCodes();
      // Somebody moved or turned: what is close now doesn't wait for a large stage far away.
      if (this.stage != null && codes.length > 0 && codes[0] >> 60 == 0L && this.stage.tier > 0) {
         this.stage = this.nextStage = null;
         codes = this.inexactCodes();
      }

      if (this.stage == null) {
         this.stage = this.nextStage(codes);
         this.lists = this.stage == null ? this.lists : this.stage.lists;
      } else if (this.nextStage == null && this.mayOverlap && this.near == null) {
         // Not with Ultra Trees: pieces can still join the running one, and those of the next wouldn't know it.
         this.nextStage = this.nextStage(codes);
      }

      LongArrayList keys = new LongArrayList();

      if (this.near != null) {
         // All that is drawn has the lists that are in the picture, and gets those of the running stage together with it. It comes first of all, because crowns are cut there.
         LongArrayList order = new LongArrayList();
         LongArrayList late = new LongArrayList();

         for (LandPiece piece : this.fine) {
            int wanted = TreeStages.mask(this.lists, piece.key);
            if ((wanted & ~piece.exactMask) != 0 && (this.stage == null || !this.stage.redraw.contains(piece.key) || this.stage.expected.contains(piece.key)) && !this.hopeless.contains(piece.key)) {
               order.add((long)Float.floatToIntBits(this.away(piece.key)) << 32 | late.size());
               late.add(piece.key);
            }
         }

         long[] sorted = order.toLongArray();
         Arrays.sort(sorted);

         for (long code : sorted) {
            long key = late.getLong((int)code);
            if (this.isReached(key)) {
               this.joining.add(key);
               this.alive.add(key);
               keys.add(key);
            } else if ((this.maskNow(key) & ~((LandPiece)this.pieces.get(key)).exactMask) != 0) {
               keys.add(key);
            }
         }
      }

      for (long key : this.outOfStep) {
         int mask = ((LandPiece)this.pieces.get(key)).exactMask;
         if ((TreeStages.mask(this.lists, key) & ~mask) != 0) {
            if (this.isReached(key)) {
               // Nobody waits for it, but it comes with the stage if it is there in time. In a flight it is made after all pieces of the stage: before them they took most of its time.
               this.expected.add(key);
               if (!this.isMoving()) {
                  keys.add(key);
               }
            } else {
               keys.add(key);
            }
         }
      }

      if (this.stage == null) {
         return keys.toLongArray();
      }

      this.knowsStage = true;
      this.stage.patience = this.near != null && !this.isMoving() ? TreeStages.LONGEST_ULTRA : TreeStages.LONGEST;
      LongOpenHashSet shown = new LongOpenHashSet();

      for (LandPiece piece : this.fine) {
         // One that was shown before its stage has what it needs already, see DistantLand.showForgotten.
         if (piece.quick || !this.stage.redraw.contains(piece.key) || piece.exactMask != TreeStages.mask(this.stage.lists, piece.key)) {
            shown.add(piece.key);
         }
      }

      for (long key : this.stage.keys) {
         if (shown.contains(key)) {
            this.alive.add(key);
            keys.add(key);
         }
      }

      if (this.isMoving()) {
         keys.addAll(this.expected);
      }

      if (this.nextStage != null) {
         for (long key : this.nextStage.keys) {
            if (shown.contains(key)) {
               this.alive.add(key);
               // One that both have comes for the second one when the first is shown.
               if (!this.stage.redraw.contains(key)) {
                  keys.add(key);
               }
            }
         }
      }

      return keys.toLongArray();
   }

   /** What will still lack exact trees when the running stage is over, the most urgent first. */
   private long[] inexactCodes() {
      LongArrayList all = new LongArrayList();
      LongArrayList order = new LongArrayList();

      for (long code : this.inexactOrder) {
         long key = this.inexact.getLong((int)(code & (1L << 28) - 1L));
         if (this.stage == null || !this.stage.redraw.contains(key) || TreeStages.mask(this.stage.lists, key) != ExactLists.all(LandView.level(key))) {
            all.add(code);
            if (!this.late.contains(key) && !(this.near != null && this.hopeless.contains(key))) {
               order.add(code);
            }
         }
      }

      // What was late once begins a stage only if nothing else is left. It comes along with others all the same.
      long[] codes = (order.isEmpty() ? all : order).toLongArray();
      Arrays.sort(codes);
      return codes;
   }

   /** With Ultra Trees: whether real trees are missing within their distance, or along the way. Not those that never came. */
   boolean lacksCloseTrees() {
      for (long code : this.inexactOrder) {
         if (code >> 60 <= 1L && !this.hopeless.contains(this.inexact.getLong((int)(code & (1L << 28) - 1L)))) {
            return true;
         }
      }

      return false;
   }

   private TreeStages.@Nullable Stage nextStage(long[] codes) {
      int tier = codes.length == 0 ? 0 : (int)(codes[0] >> 60);
      if (codes.length == 0 || !(tier == 0 || tier == 1 && this.near != null && this.isMoving() || tier < 3 && this.hasView || this.isCalm)) {
         return null;
      }

      LongArrayList wanted = new LongArrayList();

      for (int i = 0; i < codes.length && codes[i] >> 60 == tier; i++) {
         wanted.add(this.inexact.getLong((int)(codes[i] & (1L << 28) - 1L)));
      }

      return TreeStages.next(wanted, this.fine, this.near == null ? this.fine : this.withRealTrees(), tier, this.near == null ? this.late : this.hopeless, this.near != null && this.isMoving() ? Math.min(this.mostLists, TreeStages.IN_FLIGHT) : this.mostLists, this.stage);
   }

   private int addExact(long[] keys, int at) {
      for (long key : keys) {
         this.keys[at++] = key;
         this.exact.add(key);
         if (!this.simpleKeys.contains(key)) {
            this.repairs.add(key);
         }
      }

      return at;
   }

   private void collect() {
      long[] codes = this.missingOrder.toLongArray();
      Arrays.sort(codes);
      long[] asideCodes = this.asideOrder.toLongArray();
      Arrays.sort(asideCodes);
      int missing = codes.length + asideCodes.length;
      this.isCalm = missing == 0 && this.simplePieces.isEmpty();
      long[] simpleCodes = this.simpleOrder.toLongArray();
      Arrays.sort(simpleCodes);
      // The first one is in the picture if any is.
      this.hasView = this.missingInView == 0 && (simpleCodes.length == 0 || Float.intBitsToFloat((int)(simpleCodes[0] >> 32)) >= OUT_OF_VIEW);
      this.isFresh = missing > this.chosen.size() / 4;
      long[] exactKeys = this.exactKeys();
      // Those of the next level need 36 lists each. Beside a stage in the picture they took its places and all threads, and the first one far away needed 19 seconds instead of 3.
      boolean isStage = this.isStageMoving && this.stage != null && this.stage.tier <= 1 && !this.late.containsAll(LongArrayList.wrap(this.stage.keys));
      long[] lonelyCodes = this.hasView && !isStage ? this.lonelyOrder.toLongArray() : new long[0];
      Arrays.sort(lonelyCodes);
      // In a zoom, repairs outside of it rest until those in it are done.
      long[] aloneCodes = this.isCalm && !isStage && (this.finer <= 1.0 || lonelyCodes.length == 0) ? this.aloneOrder.toLongArray() : new long[0];
      Arrays.sort(aloneCodes);
      // As soon as nothing in the picture is missing or guessed. Behind all land that nobody sees they came up to a minute later.
      long[] unbuiltCodes = this.hasView && !isStage ? this.unbuiltOrder.toLongArray() : new long[0];
      Arrays.sort(unbuiltCodes);
      this.trees = new long[lonelyCodes.length];

      for (int i = 0; i < lonelyCodes.length; i++) {
         this.trees[i] = this.lonely.getLong((int)lonelyCodes[i]);
      }

      this.later.removeAll(this.old);
      this.keys = new long[missing + exactKeys.length + this.simplePieces.size() + this.old.size() + this.later.size() + aloneCodes.length + unbuiltCodes.length + lonelyCodes.length + this.bare.size() + this.overgrown.size()];

      for (int i = 0; i < codes.length; i++) {
         this.keys[i] = this.missing.getLong((int)codes[codes.length - 1 - i]);
         // Its quick version would have no trees, and nobody may see that there.
         this.quick.set(i, !(this.near != null && this.near.real().contains(this.keys[i])) && !ONCE && this.closeInView > MANY && !LandPrograms.isFar(LandView.level(this.keys[i])));
      }

      this.first = codes.length;
      // The coarsest tiles come before them.
      for (int i = 0; this.aimed > 0 && i < codes.length && LandView.level(this.keys[i]) == this.coarsest; i++) {
         this.aimed++;
      }

      int at = codes.length;

      boolean isExactFirst = this.stage != null && this.stage.tier == 0;
      if (isExactFirst) {
         at = this.addExact(exactKeys, at);
      }

      int simpleAt = 0;

      // Guessed land in the picture is finished before anything is made that nobody looks at.
      while (simpleAt < simpleCodes.length && Float.intBitsToFloat((int)(simpleCodes[simpleAt] >> 32)) < OUT_OF_VIEW) {
         this.keys[at++] = this.simplePieces.getLong((int)simpleCodes[simpleAt++]);
      }

      this.simpleInView = simpleAt;
      long[] bareCodes = this.bareOrder.toLongArray();
      Arrays.sort(bareCodes);
      // In a zoom these are all in the picture. Land that was finished before it would else wait for its plants until everything behind the player is finished, too.
      boolean isBareFirst = this.finer > 1.0;

      for (int i = 0; isBareFirst && i < bareCodes.length; i++) {
         this.keys[at++] = this.bare.getLong((int)bareCodes[i]);
      }

      for (long code : unbuiltCodes) {
         long key = this.unbuilt.getLong((int)code);
         this.keys[at++] = key;
         this.repairs.add(key);
         this.building.add(key);
      }

      if (!isExactFirst) {
         at = this.addExact(exactKeys, at);
      }

      for (int i = asideCodes.length - 1; i >= 0; i--) {
         this.keys[at] = this.missing.getLong((int)asideCodes[i]);
         this.quick.set(at, !(this.near != null && this.near.real().contains(this.keys[at])) && !ONCE && this.closeInView > MANY && !LandPrograms.isFar(LandView.level(this.keys[at])));
         at++;
      }

      while (simpleAt < simpleCodes.length) {
         this.keys[at++] = this.simplePieces.getLong((int)simpleCodes[simpleAt++]);
      }

      for (int i = 0; !isBareFirst && i < bareCodes.length; i++) {
         this.keys[at++] = this.bare.getLong((int)bareCodes[i]);
      }

      // From close to far as the first time, because pieces beside each other share the trees between them.
      long[] oldKeys = this.old.toLongArray();
      long[] oldCodes = new long[oldKeys.length];

      for (int i = 0; i < oldKeys.length; i++) {
         long key = oldKeys[i];
         oldCodes[i] = (long)Float.floatToIntBits((float)this.view.distance(LandView.level(key), LandView.tileX(key), LandView.tileZ(key))) << 32 | i;
      }

      Arrays.sort(oldCodes);

      for (long code : oldCodes) {
         this.keys[at++] = oldKeys[(int)code];
      }

      LongIterator var10 = this.later.iterator();

      while (var10.hasNext()) {
         long key = (Long)var10.next();
         this.keys[at++] = key;
      }

      // Cut crowns in the picture. Some threads begin with them earlier, see LandWorkers, but nothing waits for them: whoever turns around sees guesses as long as before.
      for (long key : this.trees) {
         this.keys[at++] = key;
         this.repairs.add(key);
      }

      for (long code : aloneCodes) {
         long key = this.alone.getLong((int)code);
         this.keys[at++] = key;
         this.repairs.add(key);
      }

      for (int i = 0; i < this.overgrown.size(); i++) {
         this.keys[at++] = this.overgrown.getLong(i);
      }

      for (int i = this.first; i < this.keys.length; i++) {
         LandPiece piece = (LandPiece)this.pieces.get(this.keys[i]);
         if (piece != null && !piece.quick && !piece.isLonely && !piece.withoutTrees) {
            this.whole.add(this.keys[i]);
         }
      }

      for (int i = 0; (Sprouts.ON || Hangings.ON) && i < this.keys.length; i++) {
         LandPiece piece = (LandPiece)this.pieces.get(this.keys[i]);
         this.planted.set(i, this.isPlanted(this.keys[i], piece));
         this.hung.set(i, this.isHung(this.keys[i], piece));
      }

      this.simple = simpleCodes.length;
      this.finished = missing == 0;
   }
}
