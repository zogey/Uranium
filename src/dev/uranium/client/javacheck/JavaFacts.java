package dev.uranium.client.javacheck;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** What Java was started with. limit and computer in bytes, 0 if this Java doesn't say. */
public record JavaFacts(long limit, long computer, JavaCheck.Collector collector, List<String> arguments) {
   /** The only arguments a report may hold: these names, and as a value nothing but a number. Everything else can hold folders, names or tokens. */
   private static final List<String> SIZES = List.of("-Xmx", "-Xms", "-Xmn", "-Xss");
   private static final List<String> NUMBERS = List.of(
      "MaxHeapSize", "InitialHeapSize", "SoftMaxHeapSize", "MaxRAM", "MaxRAMPercentage", "InitialRAMPercentage", "MinRAMPercentage", "MaxDirectMemorySize",
      "ConcGCThreads", "ParallelGCThreads", "MaxGCPauseMillis", "ActiveProcessorCount"
   );
   private static final List<String> SWITCHES = List.of(
      "UseSerialGC", "UseParallelGC", "UseG1GC", "UseZGC", "ZGenerational", "UseShenandoahGC", "UseCompactObjectHeaders", "AlwaysPreTouch",
      "UseStringDeduplication", "UseTransparentHugePages", "UseLargePages", "DisableExplicitGC"
   );
   private static final String NUMBER = "\\d{1,18}(?:\\.\\d{1,6})?[kKmMgGtT]?";
   private static final Pattern ALLOWED = Pattern.compile(
      "(?:" + String.join("|", SIZES) + ")" + NUMBER + "|-XX:(?:" + String.join("|", NUMBERS) + ")=" + NUMBER + "|-XX:[+-](?:" + String.join("|", SWITCHES) + ")"
   );

   /** Asks the running Java. */
   public static JavaFacts ask() {
      long limit = Runtime.getRuntime().maxMemory();
      long computer = 0L;
      List<String> names = new ArrayList<>();
      List<String> arguments = List.of();

      // a cut-down Java can lack each of these
      try {
         limit = Long.parseLong(ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).getVMOption("MaxHeapSize").getValue());
      } catch (RuntimeException | LinkageError e) {
         // the number of Runtime stays
      }

      try {
         // in a container this is the memory of the container
         computer = ((OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize();
      } catch (RuntimeException | LinkageError e) {
         computer = 0L;
      }

      try {
         for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            names.add(collector.getName());
         }

         arguments = ManagementFactory.getRuntimeMXBean().getInputArguments();
      } catch (RuntimeException | LinkageError e) {
         // then nothing is said about them
      }

      return new JavaFacts(limit, computer, JavaCheck.Collector.of(names), List.copyOf(arguments));
   }

   public List<JavaCheck.Problem> problems() {
      return JavaCheck.problems(this.limit, this.computer, this.collector, this.arguments);
   }

   /** See JavaCheck.insteadOfZgc. */
   public @Nullable String insteadOfZgc() {
      return JavaCheck.insteadOfZgc(this.limit, this.collector, this.arguments);
   }

   /** The arguments that are on the list, in their order. */
   static List<String> listed(List<String> arguments) {
      return arguments.stream().filter(argument -> ALLOWED.matcher(argument).matches()).toList();
   }

   /** For the report of the report key. */
   public String report() {
      String listed = listed(this.arguments).stream().collect(Collectors.joining(" "));
      return "Most memory for the game " + (this.limit >> 20) + " MB, the computer has " + (this.computer > 0L ? (this.computer >> 20) + " MB" : "an unknown amount")
         + "\nGarbage collector " + this.collector + "\nArguments that matter: " + (listed.isEmpty() ? "none" : listed) + "\n";
   }
}
