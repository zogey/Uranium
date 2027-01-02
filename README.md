# Uranium

[![Nightly](https://github.com/zogey/Uranium/actions/workflows/nightly.yml/badge.svg?branch=nightly)](https://github.com/zogey/Uranium/actions/workflows/nightly.yml)

One mod for performance on Minecraft 26.4.1 Fabric. You usually need like ten different mods to get good FPS because each one only fixes its own part, so we are putting all of that in Uranium and it should still feel like vanilla when you play.

There is more than FPS in it though. Distant Land shows terrain way past your render distance, there are new menus and you can zoom too.

**Distant Land is off when you start for the first time.** Turn it on in Options, Video Settings, Uranium Settings, LOD Settings, Distant Land. With Uranium's own menus it's Options, Video Settings, LOD Settings, Distant Land.

**Its still in testing** so expect some bugs and please backup your world first.

## Install

You can get Uranium from the [releases](https://github.com/zogey/Uranium/releases) or on [our Discord](https://discord.gg/jj3KMftYkF). There are two downloads:

- **The jar**, for an instance you already have. Get Fabric Loader 0.20 or newer for 26.4.1 (with Java 25) and put the jar in your mods folder, but remove the old Uranium jar if you had one before.
- **Uranium.mrpack**, which makes a new instance for you. Import it in your launcher, for example Prism, ATLauncher or the Modrinth App.

Fabric API isnt needed for Uranium itself. Sodium and Lithium can stay because Uranium just turns off its own parts that would do the same thing twice. But Distant Land doesnt work next to Sodium, and Iris isnt supported. Distant Land also needs Vulkan, so look at the Graphics API in your Video Settings.

## Found a bug?

Press H in the game when you see it. It saves a picture and a text into the folder `uranium-reports`, so put both into your issue. Nothing is sent by itself, but look into it first because it shows where you are and the seed of your own world.

Tell us in the issues with the Bug form, and a `latest.log` plus a screenshot helps us a lot. In [CONTRIBUTING.md](CONTRIBUTING.md) we wrote how you can find which part is causing it.

If its something dangerous like stealing a login then dont post it in the issues, use [SECURITY.md](SECURITY.md) for that.

## Building

Run `python3 build.py`, everything you need before that is in [BUILDING.md](BUILDING.md).

## Where things go

| Path | Contents |
|---|---|
| `src/` | The code of the mod |
| `resources/` | Texts, pictures, sounds and shader files that go into the jar |
| `stubs/` | A few interfaces of other mods, only for compiling |
| `libraries/` | The small Gradle project that fetches Minecraft |
| `docs/` | [How a change reaches a release](docs/release-flow.md), the [known faults](docs/release/known-faults.md) and [how to turn on ZGC](docs/zgc.md) |
| `.github/` | Issue forms, CI, the merge bot and the release workflows |

Jars stay out of the repository, and CI rejects them.

## Branches

| Branch | What it holds |
|---|---|
| `nightly` | The latest merged work. Pull requests go here. |
| `main` | The last `nightly` commit that passed CI. Release candidates are made from it. |

## Forked ports

| Contributor | Version/Loader | Link |
| --- | --- | ---|
| `sheeno123` | 1.20.1 (Fabric/Forge-47), 1.21.1 (Neoforge 21.1/Fabric) | [Repository](https://github.com/sheeno123/Uranium/tree/backports) |
| `Moulak` | 26.4.1 (NeoForge 26.4.1.3-beta or newer) | [Repository](https://github.com/Filpitimoulak/Uranium_Forked_Neoforge) |

*These are unofficial and not made by us, so please report bugs with them in their own repository.*

## Contributing

Pick an issue with the label `approved`, fork the repository and open a pull request into `nightly`. [CONTRIBUTING.md](CONTRIBUTING.md) has the details.

## License

Uranium is under the [GNU LGPL, version 3 only](LICENSE). The LGPL builds on the [GNU GPL, version 3](LICENSES/GPL-3.0.txt). Things that come from other people are listed in [NOTICE.md](NOTICE.md).

Uranium is not an official Minecraft product and Mojang and Microsoft have nothing to do with it.
