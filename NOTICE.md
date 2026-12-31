# License and what comes from others

Uranium is free software under the GNU Lesser General Public License, version 3 only (LGPL-3.0-only). The text is in [LICENSE](LICENSE). It builds on the GNU General Public License, version 3, in [LICENSES/GPL-3.0.txt](LICENSES/GPL-3.0.txt). Both are in the jar, too, under `META-INF/uranium/`, where they are called `COPYING.LESSER` and `COPYING`.

**In the jar** there is no library and no other mod. Uranium runs with Minecraft and its libraries, and with Fabric Loader, Mixin and MixinExtras. None of them is part of this repository or of the jar.

**From another version of Uranium:** [sheeno123](https://github.com/sheeno123/Uranium) changed Uranium under the same license (commit 18045e37, LGPL-3.0). From there come three parts: the loading screen that waits for distant land (`distant.loading`), trees that are the real ones at once (`distant.trees_at_once`), and distant land behind hills that OpenGL doesn't draw (`distant.hidden_land`). Thank you!

**In `stubs/`, only for compiling and never in the jar:** a few interfaces with the names that they have in Fabric API (Apache License 2.0, text in [stubs/LICENSE-Apache-2.0.txt](stubs/LICENSE-Apache-2.0.txt), as it is in Fabric API's own jar) and in Mod Menu (MIT License, text in [stubs/LICENSE-MIT-ModMenu.txt](stubs/LICENSE-MIT-ModMenu.txt), as it is in Mod Menu's own repository).

**Methods** that are published, written here: TAA (Brian Karis, 2014, and Marco Salvi, 2016) in Smooth Edges, drawing first what was seen in the last frame (Ulrich Haar and Sebastian Aaltonen, 2015), several sizes of a picture in one step (the idea of AMD's Single Pass Downsampler, without its code), leaving out triangles without a pixel (Graham Wihlidal, 2016), portals (David Luebke and Chris Georges, 1995).

**Pieces after other people's code**, both in `resources/assets/uranium/shaders/core/steady_edges.fsh` and both under the MIT License. The texts are in the jar, too, under `META-INF/uranium/`:
- Reading a picture with a Catmull-Rom filter, after [SampleTextureCatmullRom](https://gist.github.com/TheRealMJP/c83b8c0f46b63f3a88a5986f4fa982b1) by Matt Pettineo, Copyright (c) 2019 MJP: [LICENSE-MIT-CatmullRom.txt](resources/META-INF/uranium/LICENSE-MIT-CatmullRom.txt)
- Cutting off old colors toward the middle, after `clip_aabb` in [temporal](https://github.com/playdeadgames/temporal) by Lasse Jon Fuglsang Pedersen, Copyright (c) 2015 Playdead: [LICENSE-MIT-Playdead.txt](resources/META-INF/uranium/LICENSE-MIT-Playdead.txt)

**The list of official capes** was put together from the Minecraft Wiki. The pictures of these capes aren't in here, the game fetches them from Mojang.

**The sounds, the letters of the menus, the logo and the other pictures** are those of Uranium 0.1.2. The pictures in `resources/assets/uranium/previews/` are newer. They were taken in the game with Uranium.

Minecraft is a trademark of Mojang Synergies AB. This is no official Minecraft product, and it isn't approved by or associated with Mojang or Microsoft.
