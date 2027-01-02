package dev.uranium.client.developer;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;

interface Step {
   boolean frame(double var1);

   static Step run(Runnable action) {
      return seconds -> {
         action.run();
         return true;
      };
   }

   static Step until(double longest, BooleanSupplier condition) {
      return until(null, longest, condition);
   }

   /** As above, but a wait that runs out is remembered for a saved Benchmark run. Timing is unchanged. */
   static Step until(String wait, double longest, BooleanSupplier condition) {
      return seconds -> {
         if (seconds >= longest) {
            if (wait != null && !condition.getAsBoolean()) {
               Director.waitExpired(wait, longest);
            }

            return true;
         }

         return condition.getAsBoolean();
      };
   }

   static Step require(double longest, BooleanSupplier condition) {
      return require(null, longest, condition);
   }

   static Step require(String wait, double longest, BooleanSupplier condition) {
      return seconds -> {
         if (condition.getAsBoolean()) {
            return true;
         }

         if (seconds >= longest) {
            if (wait != null) {
               Director.waitExpired(wait, longest);
            }

            Director.stop();
         }

         return false;
      };
   }

   static Step pause(double length) {
      return seconds -> seconds >= length;
   }

   static Step move(double length, DoubleConsumer path) {
      return seconds -> {
         path.accept(Math.min(seconds, length));
         return seconds >= length;
      };
   }

   static Step commands(final List<String> commands) {
      return new Step() {
         private CompletableFuture<Void> done;

         @Override
         public boolean frame(double seconds) {
            if (this.done == null) {
               this.done = Step.command(commands);
            }

            return this.done.isDone();
         }
      };
   }

   static Step commands(String... commands) {
      return commands(List.of(commands));
   }

   static CompletableFuture<Void> command(List<String> commands) {
      IntegratedServer server = Minecraft.getInstance().getSingleplayerServer();
      return server == null || !TestWorld.isOwn(server) ? CompletableFuture.completedFuture(null) : server.submit(() -> {
         for (String command : commands) {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
         }
      });
   }
}
