# Turn on ZGC

Java cleans up its memory while you play. With the usual way (G1) the game stops for a moment each time and you can feel that as small stutters, mostly in fast flight with Distant Land on. ZGC does nearly all of that work while the game keeps running.

It makes the game smoother, not faster. Your average FPS stays about the same.

**Use it if**

- you play Minecraft 26.4.1 and your game gets 4 GB of memory or more
- you don't use the official Minecraft Launcher, because that one already turns ZGC on for 26.4.1

With less than 4 GB it can also make things worse, so leave it off then.

## What to add

```
-XX:+UseZGC
```

**Look for an old one first.** If your Java arguments already have `-XX:+UseG1GC`, `-XX:+UseShenandoahGC`, `-XX:+UseParallelGC` or `-XX:+UseSerialGC` then replace it. Java only takes one of them and the game won't start with two.

## Where to add it

Close the game first. Launchers move their settings around sometimes, so if something looks different please tell us in an issue.

| Launcher | Steps |
|---|---|
| **ATLauncher** | One instance: Instances > your pack > Settings > Java/Minecraft > Java Parameters. All instances: Settings > Java/Minecraft > Java Parameters. Then save |
| **Prism Launcher** | Right click your instance, Edit, then Settings, then the Java tab. Tick Java Arguments and put it into the box |
| **Modrinth App** | Open your instance, then its settings, then Java and memory. Put it into Java arguments and save |
| **CurseForge** | Settings, then Minecraft, then Java Settings. Put it into Additional Arguments. For a single modpack use its Profile Options |
| **Minecraft Launcher** | Nothing to do. If you wrote your own arguments under Installations, Edit, More Options, JVM Arguments then add it there |

If there are other arguments in the box already, put a space between them.

## Did it work?

Start the game and open Uranium's LOD Settings with Distant Land on. From the next version on there is a small hint when ZGC is off. If you don't see the hint then you're done.

## The game doesn't start anymore

Take `-XX:+UseZGC` out again and the game starts like before. Your worlds are not touched by this. Most of the time there is a second `-XX:+Use...GC` in the arguments. ZGC also needs Windows 10 version 1803 or newer.
