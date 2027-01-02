package dev.uranium.client.metal;

import org.joml.Vector4fc;

/** What a render pass draws into, and what happens to it before and after. */
final class MetalPassDescriptor implements AutoCloseable {
   private static final long TYPE = Objc.type("MTLRenderPassDescriptor");
   private static final long COLORS = Objc.selector("colorAttachments");
   private static final long AT = Objc.selector("objectAtIndexedSubscript:");
   private static final long DEPTH = Objc.selector("depthAttachment");
   private static final long STENCIL = Objc.selector("stencilAttachment");
   private static final long SET_TEXTURE = Objc.selector("setTexture:");
   private static final long SET_LEVEL = Objc.selector("setLevel:");
   private static final long SET_LOAD = Objc.selector("setLoadAction:");
   private static final long SET_STORE = Objc.selector("setStoreAction:");
   private static final long SET_CLEAR_COLOR = Objc.selector("setClearColor:");
   private static final long SET_CLEAR_DEPTH = Objc.selector("setClearDepth:");
   private static final long SET_CLEAR_STENCIL = Objc.selector("setClearStencil:");
   private final long pool = Objc.openPool();
   private final long handle = Objc.create(TYPE);

   long handle() {
      return this.handle;
   }

   private long color(int index) {
      return Objc.send(Objc.send(this.handle, COLORS), AT, index);
   }

   private static void set(long attachment, long texture, int level, int load, int store) {
      Objc.send(attachment, SET_TEXTURE, texture);
      Objc.send(attachment, SET_LEVEL, level);
      Objc.send(attachment, SET_LOAD, load);
      Objc.send(attachment, SET_STORE, store);
   }

   void color(int index, long texture, int level, int load, int store) {
      set(this.color(index), texture, level, load, store);
   }

   void clearColor(int index, Vector4fc color) {
      Objc.sendDoubles(this.color(index), SET_CLEAR_COLOR, color.x(), color.y(), color.z(), color.w());
   }

   void depth(long texture, int level, int load, int store) {
      set(Objc.send(this.handle, DEPTH), texture, level, load, store);
   }

   void clearDepth(double depth) {
      Objc.sendDouble(Objc.send(this.handle, DEPTH), SET_CLEAR_DEPTH, depth);
   }

   void stencil(long texture, int level, int load, int store) {
      set(Objc.send(this.handle, STENCIL), texture, level, load, store);
   }

   void clearStencil(int stencil) {
      Objc.send(Objc.send(this.handle, STENCIL), SET_CLEAR_STENCIL, stencil);
   }

   /** Close it in the method that made it, there is a pool inside. */
   @Override
   public void close() {
      Objc.release(this.handle);
      Objc.closePool(this.pool);
   }
}
