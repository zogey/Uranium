package dev.uranium.client.distant;

/** How long the loading screen of one's own world stays for distant land: once after joining, not again at a portal or after a death, and never longer than a minute. */
final class LandWait {
   static final long LONGEST = 60000L;
   private long since = -1L;
   private boolean isOver;
   private double shown;

   /** Whether to wait on. coming: whether land is still on its way. */
   boolean goesOn(boolean coming, long now) {
      this.since = this.since < 0L ? now : this.since;
      this.isOver |= !coming || now - this.since >= LONGEST;
      return !this.isOver;
   }

   /** How far the bar is, from 0 to 1: the land that is done or the time that is over, whichever is more, because both end the screen. It never goes back. */
   double share(double done, long now) {
      double time = this.since < 0L ? 0.0 : (double)(now - this.since) / LONGEST;
      this.shown = this.isOver ? 1.0 : Math.clamp(Math.max(done, time), this.shown, 1.0);
      return this.shown;
   }

   /** The world was left. */
   void reset() {
      this.since = -1L;
      this.isOver = false;
      this.shown = 0.0;
   }
}
