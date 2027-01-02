# Uranium: known faults

State: 0.1.2+test19.hotfix1, 2 January 2027. Uranium is a test version. If a world is important to you, make a copy first, as with every mod.

**In the picture**
- After a teleport, in fast flight and in worlds made without Fixed Trees, land shows guessed trees until finer land comes with the real ones. You can see them change.
- On an older processor the change to real trees can take minutes, and until then a crown can be cut off where guessed and real trees meet.
- The crowns of spruces on land you have already seen are worked out, not remembered: their lowest rings can be missing, a few leaves can be where the real tree has none, and further away they are somewhat too full.
- A tree far away can be cut off flat for a moment while the land around it is still being made.
- After joining or changing the render distance, houses you have already seen can be missing far away for some seconds, on a busy computer for a minute.
- Villages you have visited keep their stairs, fences and windows only close to you and in a zoom. Further away these are whole blocks.
- With data packs such as Terralith, boulders, cliffs and ponds are missing on distant land. Two switches bring them (`distant.boulders`, `distant.cliffs`), but the cliffs make distant land take clearly longer after joining.
- On servers, barriers you saw with an older version stay red walls in the distance until you visit them again.
- Builds with several gaps above each other, such as cranes or statues, that you saw with an older version stay filled in the distance until you visit them again. Very far away only the largest gap of each column is open.
- In snowy forests you haven't visited, a few leaves have snow on top where the real ones are green.
- The color of mangrove roots is a single one far away.
- Full powder snow that you saw with an older version shows the ground below it until you visit it again.
- Short grass and leaves on the ground can be missing in the distance.
- A fence gate far away is a full block.
- Flowing water far away is a full block high, with dark sides.
- Caves and holes below an overhang are black in the distance where they should be dark gray. Once you have been near, a straight bright wall can close a part of them.
- With a low render distance you can see the sky at the bottom of a deep ravine right below you. Minecraft does that too, and distant land hides only a part of it.
- In a frozen lake a pale strip can show where the loaded chunks end, and on open water a black line, thinner than a pixel, in some views.
- Rooms below a flat roof are open from afar, with their windows. If very much is built in one chunk, its rooms look solid.
- Glass is see-through, but grainier from afar than the real one.
- A stored piece of explored land that is damaged stays as it is and is not remembered anew, so in your own world you see land worked out from the seed there, and on a server none.
- If a mod is missing when you start the game, explored land with its blocks can be lost, also when the mod is back.
- At night a small corner can be missing in the light of a lamp on a post when you look at it slightly from the side.
- Floating islands that a data pack such as Terralith puts into the sky are missing until you have visited them.

**Saved Land**
- Only what was finished is saved. If you leave before that, the rest is made when you join again.
- Stairs and fences of distant land (Ultra) aren't saved.
- At Ultra with a large range, saved land can need more than 512 MB once you travel far. Then the oldest is made again when you come back. You can set Saved Land higher.
- After an update of Uranium or another mod, saved land is made again once. Land you have explored stays.

**In the Nether**
- There is no distant land. On the roof with the fog switched off you see it end at the render distance.

**In the End**
- Chorus plants of distant land are a full block thick, so they look sturdier than the real ones.
- On servers, an island that is thicker than 16 blocks and that you explored with an older version can look like a slab until you visit it again.

**Speed**
- In a very fast flight the world can still fall behind, on 2 cores by more than half a minute. Chunks around you then come late.
- During such a flight more of distant land is missing or simple than before, on 2 cores much more.
- Joining a world of your own takes longer: the loading screen stays until distant land is there, a minute at most. A portal or a death doesn't wait. When the minute is over, the bar is full, but land can still be rough and gets finer while you play.
- After a teleport or a flight, land can stay rough for longer than in test17e, because finer land only comes together with its real trees. With 4 threads all of it in view was finished after about 84 seconds. Once it is, turning and zooming show finished land.
- On a processor with 4 threads, single frames while standing and after a flight can be longer than in test17e, about 40 instead of 28 milliseconds.
- While distant land is still being made, some frames can take up to twice as long. That ends when it is finished.
- On AMD cards a view from very high up was a few percent slower than in an older test version, measured on one card and not again since.

**In the game**
- A horse, boat or anything else you ride can vanish under you in very fast flight.

**Doesn't work together**
- Beside Sodium or Iris, distant land stays off.
- With OpenGL there is no distant land. It needs Vulkan.
- On Radeon RX 400 and 500 cards the processor chooses the land to draw, because the game crashed there otherwise. Distant land is slower on them than it could be.

**On unless you switch it off:** Fixed Trees. It only works in worlds you make with this version or later, or made with it switched on in an earlier version, and it needs no restart for that. New chunks take 10 to 14 percent longer in them, and distant land about one and a half times as long. In fast flight the slowest frames were up to a quarter slower on a laptop, and no slower on a faster PC. Leave it on for such a world: with it off, new land there grows as in Minecraft, and distant land can show trees that aren't there.

If something else goes wrong, press H in the game: it saves a report into the folder `uranium-reports`. Nothing is sent; you decide who gets it.
