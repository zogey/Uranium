package dev.uranium.client.javacheck;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What is really wrong with the settings Java was started with. Only decides, from what it is given: nothing here asks the computer, so that every case can
 * be tried without a game.
 */
public final class JavaCheck {
   private static final long MB = 1L << 20;
   private static final long GB = 1L << 30;
   /** "Less than 4 GB": -Xmx4000M still counts as 4 GB. */
   static final long ENOUGH = 4000L * MB;
   /** What the system and Java itself need beside the game's memory. */
   static final long FOR_THE_REST = 3L * GB / 2L;
   private static final Pattern SIZE = Pattern.compile("(\\d{1,18})([kKmMgGtT]?)");
   private static final Pattern LIMIT = Pattern.compile("(?:-Xmx|-XX:MaxHeapSize=)(.*)");

   private JavaCheck() {
   }

   public enum Collector {
      SERIAL,
      PARALLEL,
      G1,
      ZGC,
      SHENANDOAH,
      OTHER;

      /** By the names of GarbageCollectorMXBean. */
      public static Collector of(List<String> names) {
         for (String name : names) {
            if (name.startsWith("G1")) {
               return G1;
            } else if (name.startsWith("ZGC")) {
               return ZGC;
            } else if (name.startsWith("Shenandoah")) {
               return SHENANDOAH;
            } else if (name.startsWith("PS ")) {
               return PARALLEL;
            } else if (name.equals("Copy") || name.equals("MarkSweepCompact")) {
               return SERIAL;
            }
         }

         return OTHER;
      }
   }

   public enum Kind {
      TWICE,
      TOO_MUCH,
      TOO_LITTLE,
      SLOW_COLLECTOR
   }

   /**
    * sizes, in bytes: TWICE the different limits in the order of the arguments, the last one counts; TOO_MUCH the limit, the computer's memory and the most
    * that is advised; TOO_LITTLE and SLOW_COLLECTOR the limit. flag: the argument that chose the slow collector, empty if Java chose it by itself.
    */
   public record Problem(Kind kind, List<Long> sizes, Collector collector, String flag) {
   }

   /**
    * limit: the most memory Java may take for the game (-Xmx or what Java worked out), 0 if not known. computer: the memory of the computer, in a
    * container that of the container, 0 if not known. arguments: those Java was started with.
    */
   public static List<Problem> problems(long limit, long computer, Collector collector, List<String> arguments) {
      List<Problem> found = new ArrayList<>();
      Set<Long> limits = limits(arguments);
      if (limits.size() > 1) {
         found.add(new Problem(Kind.TWICE, List.copyOf(limits), collector, ""));
      }

      long spare = computer - FOR_THE_REST;
      if (computer > 0L && limit > spare) {
         found.add(new Problem(Kind.TOO_MUCH, List.of(limit, computer, Math.max(1L, spare / GB) * GB), collector, ""));
      } else if (limit > 0L && limit < ENOUGH && (computer <= 0L || spare >= ENOUGH)) {
         // on a computer that can't give 4 GB nobody is told to
         found.add(new Problem(Kind.TOO_LITTLE, List.of(limit), collector, ""));
      }

      if (collector == Collector.SERIAL || collector == Collector.PARALLEL) {
         String flag = collector == Collector.SERIAL ? "-XX:+UseSerialGC" : "-XX:+UseParallelGC";
         found.add(new Problem(Kind.SLOW_COLLECTOR, List.of(limit), collector, arguments.contains(flag) ? flag : ""));
      }

      return found;
   }

   /** The argument for the collector that suits this much memory. ZGC needs some to spare, measured against G1 with 2 and 4 GB. */
   static String better(long limit) {
      return limit < ENOUGH ? "-XX:+UseG1GC" : "-XX:+UseZGC";
   }

   /**
    * Whether ZGC would make flight over distant land smoother: measured against G1 with 2 and 4 GB, and with 2 GB it isn't worth it. Null if there is nothing to
    * say, empty if the argument is only missing, otherwise the argument it has to replace: Java doesn't start with two collectors.
    */
   static @Nullable String insteadOfZgc(long limit, Collector collector, List<String> arguments) {
      if (collector != Collector.G1 || limit < ENOUGH) {
         return null;
      }

      return arguments.contains("-XX:+UseG1GC") ? "-XX:+UseG1GC" : "";
   }

   /** The different limits that are given, the one that counts last. */
   static Set<Long> limits(List<String> arguments) {
      LinkedHashSet<Long> limits = new LinkedHashSet<>();

      for (String argument : arguments) {
         Matcher limit = LIMIT.matcher(argument);
         if (limit.matches()) {
            long bytes = bytes(limit.group(1));
            if (bytes > 0L) {
               limits.remove(bytes);
               limits.add(bytes);
            }
         }
      }

      return limits;
   }

   /** As Java reads it: 4g, 4G, 4096m, 4194304k or plain bytes. -1 for anything else. */
   static long bytes(String size) {
      Matcher parts = SIZE.matcher(size);
      if (!parts.matches()) {
         return -1L;
      }

      int shift = switch (parts.group(2).toLowerCase(Locale.ROOT)) {
         case "k" -> 10;
         case "m" -> 20;
         case "g" -> 30;
         case "t" -> 40;
         default -> 0;
      };
      long number = Long.parseLong(parts.group(1));
      return number > Long.MAX_VALUE >> shift ? -1L : number << shift;
   }

   /** In GB with one place where needed, cut off, so that too little never reads as 4 GB. */
   public static String gigabytes(long bytes) {
      long tenths = (long)Math.floor(bytes * 10.0 / GB);
      return (tenths % 10L == 0L ? Long.toString(tenths / 10L) : tenths / 10L + "." + tenths % 10L) + " GB";
   }
}
