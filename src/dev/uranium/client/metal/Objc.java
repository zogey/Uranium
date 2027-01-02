package dev.uranium.client.metal;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.Arrays;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * Calls Objective-C from Java. Only for Apple Silicon: there every argument Metal takes fits into a few kinds of registers. Whole numbers, pointers and
 * ranges are longs, a size or a color of a clear is two or four doubles, and a larger struct goes as a pointer to it. What a method returns without
 * being asked to is ignored, so one handle for each number of arguments is enough.
 * A wrong call here ends the game without a Java error. -Duranium.metal.debug=true switches on Metal's own checks.
 */
final class Objc {
   private static final Linker LINKER = Linker.nativeLinker();
   private static final SymbolLookup RUNTIME = SymbolLookup.libraryLookup("/usr/lib/libobjc.A.dylib", Arena.global());
   private static final SymbolLookup METAL = SymbolLookup.libraryLookup("/System/Library/Frameworks/Metal.framework/Metal", Arena.global());
   private static final SymbolLookup GRAPHICS = SymbolLookup.libraryLookup("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics", Arena.global());
   private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;
   private static final ValueLayout.OfDouble DOUBLE = ValueLayout.JAVA_DOUBLE;
   private static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT;
   private static final MemorySegment SEND = RUNTIME.find("objc_msgSend").orElseThrow();
   private static final MethodHandle GET_CLASS = plain(RUNTIME, "objc_getClass", LONG, LONG);
   private static final MethodHandle GET_SELECTOR = plain(RUNTIME, "sel_registerName", LONG, LONG);
   private static final MethodHandle PUSH = plain(RUNTIME, "objc_autoreleasePoolPush", LONG);
   private static final MethodHandle POP = plain(RUNTIME, "objc_autoreleasePoolPop", null, LONG);
   private static final MethodHandle RETAIN = plain(RUNTIME, "objc_retain", LONG, LONG);
   private static final MethodHandle RELEASE = plain(RUNTIME, "objc_release", null, LONG);
   private static final MethodHandle DEFAULT_DEVICE = plain(METAL, "MTLCreateSystemDefaultDevice", LONG);
   private static final MethodHandle COLOR_SPACE = plain(GRAPHICS, "CGColorSpaceCreateWithName", LONG, LONG);
   private static final MethodHandle RELEASE_COLOR_SPACE = plain(GRAPHICS, "CGColorSpaceRelease", null, LONG);
   private static final MethodHandle SEND_0 = longs(0);
   private static final MethodHandle SEND_1 = longs(1);
   private static final MethodHandle SEND_2 = longs(2);
   private static final MethodHandle SEND_3 = longs(3);
   private static final MethodHandle SEND_4 = longs(4);
   private static final MethodHandle SEND_5 = longs(5);
   private static final MethodHandle SEND_6 = longs(6);
   private static final MethodHandle SEND_9 = longs(9);
   // The same without telling the JVM that the thread is away. Only for short calls that never wait: those of an encoder.
   private static final MethodHandle QUICK_1 = longs(1, Linker.Option.critical(false));
   private static final MethodHandle QUICK_2 = longs(2, Linker.Option.critical(false));
   private static final MethodHandle QUICK_3 = longs(3, Linker.Option.critical(false));
   private static final MethodHandle QUICK_5 = longs(5, Linker.Option.critical(false));
   private static final MethodHandle QUICK_6 = longs(6, Linker.Option.critical(false));
   private static final MethodHandle QUICK_8 = longs(8, Linker.Option.critical(false));
   private static final MethodHandle SEND_DOUBLE = sending(LONG, DOUBLE);
   private static final MethodHandle SEND_2_DOUBLES = sending(LONG, DOUBLE, DOUBLE);
   private static final MethodHandle SEND_4_DOUBLES = sending(LONG, DOUBLE, DOUBLE, DOUBLE, DOUBLE);
   private static final MethodHandle SEND_FLOAT = sending(LONG, FLOAT);
   private static final MethodHandle SEND_3_FLOATS = sending(LONG, FLOAT, FLOAT, FLOAT);
   private static final MethodHandle GET_DOUBLE = sending(DOUBLE);
   private static final long NEW = selector("new");
   private static final long STRING = type("NSString");
   private static final long WITH_TEXT = selector("stringWithUTF8String:");
   private static final long TEXT = selector("UTF8String");
   private static final long RESPONDS = selector("respondsToSelector:");
   private static final long DESCRIPTION = selector("localizedDescription");
   private static final long SET_LABEL = selector("setLabel:");

   private Objc() {
   }

   private static MethodHandle plain(SymbolLookup library, String name, MemoryLayout result, MemoryLayout... arguments) {
      FunctionDescriptor descriptor = result == null ? FunctionDescriptor.ofVoid(arguments) : FunctionDescriptor.of(result, arguments);
      return LINKER.downcallHandle(library.find(name).orElseThrow(() -> new UnsatisfiedLinkError(name)), descriptor);
   }

   private static MethodHandle longs(int count, Linker.Option... options) {
      MemoryLayout[] arguments = new MemoryLayout[count + 2];
      Arrays.fill(arguments, LONG);
      return LINKER.downcallHandle(SEND, FunctionDescriptor.of(LONG, arguments), options);
   }

   private static MethodHandle sending(MemoryLayout result, MemoryLayout... arguments) {
      return LINKER.downcallHandle(SEND, FunctionDescriptor.of(result, arguments).insertArgumentLayouts(0, LONG, LONG));
   }

   private static RuntimeException failed(Throwable error) {
      return error instanceof RuntimeException known ? known : new IllegalStateException("A call into Metal failed", error);
   }

   static long type(String name) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         long result = (long)GET_CLASS.invokeExact(MemoryUtil.memAddress(stack.UTF8(name)));
         if (result == 0L) {
            throw new UnsatisfiedLinkError("macOS has no class " + name);
         }

         return result;
      } catch (Throwable error) {
         if (error instanceof Error fatal) {
            throw fatal;
         }

         throw failed(error);
      }
   }

   static long selector(String name) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         return (long)GET_SELECTOR.invokeExact(MemoryUtil.memAddress(stack.UTF8(name)));
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   /** What a method returns without "new" in its name lives until the pool around it is closed, unless it is retained. Close it in the same method. */
   static long openPool() {
      try {
         return (long)PUSH.invokeExact();
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void closePool(long pool) {
      try {
         POP.invokeExact(pool);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long retain(long object) {
      try {
         return (long)RETAIN.invokeExact(object);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void release(long object) {
      try {
         RELEASE.invokeExact(object);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long defaultDevice() {
      try {
         return (long)DEFAULT_DEVICE.invokeExact();
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long standardColors() {
      try {
         long name = MemoryUtil.memGetAddress(GRAPHICS.find("kCGColorSpaceSRGB").orElseThrow().address());
         return (long)COLOR_SPACE.invokeExact(name);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void releaseColors(long colors) {
      try {
         RELEASE_COLOR_SPACE.invokeExact(colors);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   /** Metal looks at these when the first device is made. */
   static void environment(String name, String value) {
      try (MemoryStack stack = MemoryStack.stackPush()) {
         MethodHandle set = LINKER.downcallHandle(
            LINKER.defaultLookup().find("setenv").orElseThrow(), FunctionDescriptor.of(ValueLayout.JAVA_INT, LONG, LONG, ValueLayout.JAVA_INT)
         );
         int ignored = (int)set.invokeExact(MemoryUtil.memAddress(stack.UTF8(name)), MemoryUtil.memAddress(stack.UTF8(value)), 1);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long create(long type) {
      return send(type, NEW);
   }

   /** Lives until the pool around it is closed. */
   static long string(String text) {
      java.nio.ByteBuffer bytes = MemoryUtil.memUTF8(text);

      try {
         return send(STRING, WITH_TEXT, MemoryUtil.memAddress(bytes));
      } finally {
         MemoryUtil.memFree(bytes);
      }
   }

   static String text(long string) {
      return string == 0L ? "" : MemoryUtil.memUTF8(send(string, TEXT));
   }

   static String describe(long error) {
      if (error == 0L) {
         return "no reason given";
      }

      long pool = openPool();

      try {
         return text(send(error, DESCRIPTION));
      } finally {
         closePool(pool);
      }
   }

   static void label(long object, String label) {
      long pool = openPool();

      try {
         send(object, SET_LABEL, string(label));
      } finally {
         closePool(pool);
      }
   }

   static boolean knows(long object, long selector) {
      return isTrue(send(object, RESPONDS, selector));
   }

   static boolean isTrue(long result) {
      return (result & 0xFFL) != 0L;
   }

   static long send(long object, long selector) {
      try {
         return (long)SEND_0.invokeExact(object, selector);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a) {
      try {
         return (long)SEND_1.invokeExact(object, selector, a);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a, long b) {
      try {
         return (long)SEND_2.invokeExact(object, selector, a, b);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a, long b, long c) {
      try {
         return (long)SEND_3.invokeExact(object, selector, a, b, c);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a, long b, long c, long d) {
      try {
         return (long)SEND_4.invokeExact(object, selector, a, b, c, d);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a, long b, long c, long d, long e) {
      try {
         return (long)SEND_5.invokeExact(object, selector, a, b, c, d, e);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   /** Two numbers and two ranges, each a start and a length. Ranges are small enough to go like two numbers. */
   static long sendRanges(long object, long selector, long a, long b, long start, long length, long start2, long length2) {
      try {
         return (long)SEND_6.invokeExact(object, selector, a, b, start, length, start2, length2);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static long send(long object, long selector, long a, long b, long c, long d, long e, long f, long g, long h, long i) {
      try {
         return (long)SEND_9.invokeExact(object, selector, a, b, c, d, e, f, g, h, i);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a) {
      try {
         long ignored = (long)QUICK_1.invokeExact(object, selector, a);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a, long b) {
      try {
         long ignored = (long)QUICK_2.invokeExact(object, selector, a, b);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a, long b, long c) {
      try {
         long ignored = (long)QUICK_3.invokeExact(object, selector, a, b, c);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a, long b, long c, long d, long e) {
      try {
         long ignored = (long)QUICK_5.invokeExact(object, selector, a, b, c, d, e);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a, long b, long c, long d, long e, long f) {
      try {
         long ignored = (long)QUICK_6.invokeExact(object, selector, a, b, c, d, e, f);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void quick(long object, long selector, long a, long b, long c, long d, long e, long f, long g, long h) {
      try {
         long ignored = (long)QUICK_8.invokeExact(object, selector, a, b, c, d, e, f, g, h);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void sendDouble(long object, long selector, double a) {
      try {
         long ignored = (long)SEND_DOUBLE.invokeExact(object, selector, a);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void sendDoubles(long object, long selector, double a, double b) {
      try {
         long ignored = (long)SEND_2_DOUBLES.invokeExact(object, selector, a, b);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void sendDoubles(long object, long selector, double a, double b, double c, double d) {
      try {
         long ignored = (long)SEND_4_DOUBLES.invokeExact(object, selector, a, b, c, d);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void sendFloat(long object, long selector, float a) {
      try {
         long ignored = (long)SEND_FLOAT.invokeExact(object, selector, a);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static void sendFloats(long object, long selector, float a, float b, float c) {
      try {
         long ignored = (long)SEND_3_FLOATS.invokeExact(object, selector, a, b, c);
      } catch (Throwable error) {
         throw failed(error);
      }
   }

   static double getDouble(long object, long selector) {
      try {
         return (double)GET_DOUBLE.invokeExact(object, selector);
      } catch (Throwable error) {
         throw failed(error);
      }
   }
}
