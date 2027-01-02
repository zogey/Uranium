package dev.uranium.module;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class Modules {
   private static final List<Module> ALL = new ArrayList<>();
   /**
    * Off until a line in uranium.properties switches them on. Despite the name, several have been measured: they gained too little or cost too much to be on for
    * all (real shapes, the dense list, threads.linux: +3 % in the slowest 1 % of frames on 30 threads; a player measured +9 % on 12 and +15 % on 8). Others wait for it.
    */
   private static final Set<String> UNMEASURED = Set.of(
      "distant.boulders", "distant.cliffs",
      "distant.dense_list", "distant.flat_land", "distant.hangings",
      "entities.kept_light", "entities.kept_states",
      "entities.names", "entities.resting", "terrain.one_filter", "view.clear_vignette",
      "distant.real_shapes", "entities.early_poses", "entities.section_clock", "generation.regions",
      "generation.steps", "terrain.narrow_sight",
      "threads.linux", "world.packing"
   );

   /** -Duranium.measure=a,b treats these like all others. So Uranium still looks whether another mod is in the way, which a line in uranium.properties overrules. */
   private static final List<String> MEASURED_NOW = List.of(System.getProperty("uranium.measure", "").split(","));

   /** -Duranium.turns=a,b+c:5 switches parts while the game runs, see Turns in the client. They have to be there from the start. Empty: nobody asked. */
   public static final String TURNS = System.getProperty("uranium.turns", "");
   private static final List<String> TAKING_TURNS = List.of(TURNS.split("[,:+]"));

   private Modules() {
   }

   private static void add(String id, String name, String what, String parity, String... handledBy) {
      ALL.add(new Module(id, name, what, parity, null, List.of(handledBy)));
   }

   private static void addFor(String onlyWith, String id, String name, String what, String parity, String... handledBy) {
      ALL.add(new Module(id, name, what, parity, onlyWith, List.of(handledBy)));
   }

   public static List<Module> all() {
      return List.copyOf(ALL);
   }

   public static boolean isUnmeasured(String id) {
      return UNMEASURED.contains(id) && !MEASURED_NOW.contains(id) && !TAKING_TURNS.contains(id);
   }

   public static String groupName(String group) {
      return switch (group) {
         case "terrain" -> "Drawing the world";
         case "chunks" -> "Building chunks";
         case "entities" -> "Mobs";
         case "sky" -> "Sky";
         case "particles" -> "Particles";
         case "world" -> "World and mobs";
         case "generation" -> "New land";
         case "threads" -> "Processor";
         case "distant" -> "Distant land";
         case "view" -> "View";
         case "menus" -> "Menus";
         default -> throw new IllegalArgumentException("Group " + group + " has no name");
      };
   }

   static {
      add(
         "terrain.draw_lists",
         "Terrain draw lists",
         "Remembers everything about the visible chunk sections and only looks again at the ones that changed, instead of at all of them in every frame.",
         "The GPU gets the same draw commands in the same order.",
         "sodium",
         "nvidium",
         "vulkanmod"
      );
      add(
         "terrain.back_faces",
         "Faces that look away",
         "Sorts the faces of a chunk section by direction and leaves out the ones that look away from you, up to half of them.",
         "The graphics card never showed these faces anyway. Where two faces share an edge, very rarely a single pixel shows the other one.",
         "sodium",
         "nvidium",
         "vulkanmod"
      );
      add(
         "terrain.buffer_views",
         "Views of chunk memory",
         "Keeps the handles through which the graphics card reads chunks, instead of making new ones for every draw in every frame.",
         "The graphics card reads exactly the same memory.",
         "vulkanmod",
         "polydium"
      );
      add(
         "terrain.section_search",
         "Finding visible chunks",
         "Works out which chunk sections can be seen without repeating every line of sight.",
         "The same sections are found, in the same order.",
         "sodium"
      );
      add(
         "terrain.whole_camera",
         "Search from one camera",
         "Gives the search for visible chunks a copy of the camera. Without it all land can vanish until you move, when the camera is not at the player's eyes.",
         "Fixes a gap in Minecraft itself."
      );
      add(
         "terrain.narrow_sight",
         "Straight lines of sight",
         "Leaves out chunk sections that no straight line from your eye can reach, for example the land under a large floor or caves behind a bend. The game only asks whether any way leads there. Works together with Terrain draw lists. Off, still being tested.",
         "Only what lies hidden behind solid blocks isn't drawn. Chunks are built and mobs are drawn as before.",
         "sodium",
         "nvidium",
         "vulkanmod"
      );
      add(
         "terrain.seen_boxes",
         "Hidden chunk sections",
         "Draws the chunk sections first that were in sight just now. Of all others the graphics card only looks at the box around them, and draws what is inside if a corner of it shows. Works together with Terrain draw lists.",
         "The box is asked in the same frame, so nothing appears late. Only what lies hidden behind other blocks isn't drawn.",
         "sodium",
         "nvidium",
         "vulkanmod"
      );
      add(
         "terrain.sign_sides",
         "Sides of signs",
         "Leaves out the text of a sign on a side that is empty or faces away from you.",
         "The graphics card shows none of it anyway. Nearly edge-on it is still asked. If another mod changes how signs are drawn, this does nothing."
      );
      add(
         "terrain.sign_letters",
         "Letters of signs",
         "Signs remember where their letters go. The game works out each letter of each sign anew in every frame.",
         "The same numbers end up in the same places. Another text, color, glow or font counts at once. If another mod changes how signs or letters are drawn, this does nothing."
      );
      add(
         "terrain.campfire_food",
         "Food on campfires",
         "Prepares only the food that lies on a campfire. The game prepares four items for each fire in every frame, also for empty places.",
         "For an empty place nothing was drawn before either. If another mod changes how campfires are drawn, this does nothing."
      );
      add(
         "terrain.next_chunk",
         "Into the next chunk",
         "When you enter another chunk, only the chunks that come into range on the other side are looked at, not all of them.",
         "The same sections change their place, in the same order.",
         "sodium"
      );
      add(
         "terrain.moving_textures",
         "Moving textures",
         "Tells the graphics card once where the pictures of water, lava, fire and other moving textures are, instead of again for each of them in every tick.",
         "The same shaders draw the same pictures at the same moment.",
         "sodium",
         "vulkanmod"
      );
      add(
         "terrain.depth_clears",
         "Empty depth",
         "Lets the graphics card empty the depth of the picture together with the next thing it draws, instead of on its own and waiting for it.",
         "The hand and the menus are drawn onto the same empty depth.",
         "iris",
         "vulkanmod"
      );
      add(
         "terrain.gathered_uploads",
         "Uploads side by side",
         "Copies new data to the graphics card side by side and waits once behind all of it, instead of after every piece.",
         "The same bytes are there before anything is drawn with them.",
         "vulkanmod"
      );
      add(
         "terrain.one_filter",
         "Shader for one filter",
         "The shader of the ground asks at every pixel which texture filter is set. Here there is one shader for each filter, and the graphics card doesn't have to be ready for the other one. Off, it brought too little.",
         "The same filter reads the same texture.",
         "sodium",
         "vulkanmod"
      );
      add(
         "terrain.needed_texels",
         "Texture filter RGSS",
         "With the texture filter RGSS, the graphics card doesn't read those texels of a block that count nothing for the pixel.",
         "The same numbers are mixed in the same way.",
         "sodium",
         "vulkanmod"
      );
      add(
         "terrain.textures_ahead",
         "Moving textures, prepared",
         "Writes the orders for the next step of moving textures in the frames before it, a part in each, so that the frame with a game tick only has to hand them in. Works together with Moving textures.",
         "The same draws at the same moment. If the game wants another step than expected, the orders are thrown away."
      );
      add(
         "terrain.textures_later",
         "Moving textures, counted later",
         "In a frame with a game tick the prepared orders for the moving textures are only handed in. The game's counting for them follows in the next frame. Needs Moving textures, prepared.",
         "The same draws at the same moment. Nothing looks at the numbers in between, and if anything else changes them, the game's way is taken."
      );
      add(
         "entities.player_room",
         "Room for the player",
         "The game searches four times in every tick whether the player has room to stand, crouch or swim. Where there is room to stand, two searches are enough.",
         "What has room to stand also has room to crouch and to swim. Where it doesn't, the game asks as always."
      );
      add(
         "world.chest_state",
         "Blocks of chests",
         "The game looks up in the world which block a chest is before it moves the lid, for every chest around the player in every tick. Here the chest is asked, it knows.",
         "The chunk tells a chest about every change of its block. The lids move as before."
      );
      add(
         "world.one_biome",
         "Biome around the camera",
         "For the colors of sky and fog the game looks up the biome at 216 places around the camera in every tick. If they all lie in one biome, a look at the few sections there is enough.",
         "One biome alone gives its own colors, however its places are counted. At a border the game asks for each place."
      );
      add(
         "entities.bubble_search",
         "Search for bubbles",
         "Looks with a plain loop whether the player is in a column of bubbles. The game builds a stream of blocks for that in every tick.",
         "The same blocks are asked. If there is a column, the game goes on as always."
      );
      add(
         "world.still_chests",
         "Closed chests",
         "Skips the lids of chests that are closed and stay closed. The game moves all lids around the player in every tick, also those that don't move.",
         "A lid that moves or is told to does it at the same moment as before."
      );
      add(
         "terrain.known_changes",
         "Sections that are changed already",
         "New chunks mark the sections around them as changed again and again. Only the first time is written down now, so that Uranium can go on with its lists and doesn't have to make them anew.",
         "The same sections are built.",
         "sodium"
      );
      add(
         "chunks.task_queue",
         "Chunk build queue",
         "Finds the nearest chunk section to build without scanning the whole queue.",
         "Sections are still built nearest first, with vanilla's balance between new and changed ones.",
         "sodium"
      );
      add(
         "chunks.meshing",
         "Chunk building",
         "Reads the blocks and the light around a section once instead of tens of thousands of times.",
         "The finished mesh is byte for byte the same.",
         "sodium"
      );
      add(
         "chunks.buried_blocks",
         "Buried blocks",
         "Skips blocks with solid blocks on all six sides, which is most of the ground.",
         "None of their faces can be seen.",
         "sodium"
      );
      add(
         "chunks.smooth_light",
         "Smooth lighting",
         "Remembers the light and shade around a section while it is built, and measures every model face only once.",
         "Every corner of every face gets the same light.",
         "sodium"
      );
      addFor(
         "fabric-renderer-indigo",
         "chunks.fabric_blocks",
         "Blocks with Fabric API",
         "Fabric API draws all blocks in its own way, which takes longer. Ordinary blocks now skip the parts they don't need.",
         "Every face is the same as from Fabric API. Blocks of mods that use its special abilities still go through it.",
         "sodium"
      );
      add(
         "chunks.biome_colors",
         "Biome colours",
         "Blends grass, leaf and water colours for a whole layer of a chunk at once instead of 25 blocks for every block.",
         "Every colour is the same number.",
         "sodium"
      );
      add(
         "chunks.quad_lookup",
         "Model face lookup",
         "Recognises a model face by its object before comparing all of its values.",
         "Faces get the same numbers in the same order.",
         "sodium"
      );
      add(
         "chunks.visibility",
         "Section visibility",
         "Works out which sides of a section see each other a row at a time instead of a block at a time.",
         "The answer is the same for every section.",
         "sodium"
      );
      add(
         "chunks.unpacking",
         "Unpacking new chunks",
         "The thread that receives chunks from the server also unpacks them, so the picture doesn't have to wait for that.",
         "The game still puts them into the world at the same moment as before."
      );
      add(
         "chunks.arriving",
         "New chunks one after the other",
         "In your own world the game puts a whole row of new chunks into one frame. This spreads them and their light over the next few milliseconds, so that no single frame has to do all of it.",
         "All of them are there before the next tick, in the same order, at most 8 milliseconds later. Below 250 frames per second nothing changes."
      );
      add(
         "chunks.block_entities",
         "Chunk copy",
         "Copies only the chests, signs and other block entities inside the section being built, not the whole chunk's.",
         "The builder only ever looks inside that section.",
         "sodium"
      );
      add(
         "chunks.section_copies",
         "Copies of new sections",
         "Before a section is built, the game copies it and all its neighbours. When many new ones become ready together, the copies are now spread over a few frames.",
         "Sections in the picture and those you change are built at once, as before. New ones wait at most 8 milliseconds, and only above 250 frames per second.",
         "sodium"
      );
      add(
         "chunks.upload_copies",
         "Finished chunks to the graphics card",
         "Chunk workers copy a finished section straight into memory that the graphics card can read, side by side. Until now they did it one after the other, the picture had to wait for them, and then copied everything once more.",
         "The graphics card gets the same bytes.",
         "sodium",
         "nvidium",
         "vulkanmod"
      );
      add(
         "chunks.upload_wait",
         "Chunk upload waiting",
         "Chunk workers sleep briefly when the upload buffer is full instead of spinning at full CPU.",
         "Only the waiting changes.",
         "sodium"
      );
      add(
         "entities.model_vertices",
         "Mob models",
         "Moves the 8 corners of each model box into place instead of all 24 vertices, and writes them together.",
         "The vertices are the same numbers.",
         "acceleratedrendering"
      );
      add(
         "entities.late_models",
         "Mob models on several cores",
         "Collects all model boxes of a frame and lets up to four threads write them straight into graphics memory.",
         "The same numbers end up in the same places.",
         "acceleratedrendering"
      );
      add(
         "entities.late_poses",
         "Mob poses on several cores",
         "Leaves the maths for where each part of a mob is to the same threads. Until now all of it was done before they started.",
         "The same maths in the same order gives the same numbers.",
         "acceleratedrendering"
      );
      add(
         "entities.card_corners",
         "Mob corners on the graphics card",
         "Sends only the shape and place of a mob's boxes, and the graphics card works out their corners. Needs Mob poses on several cores and Vulkan.",
         "The card writes the same bytes to the same place, everything behind that is still the game's."
      );
      add(
         "entities.single_corners",
         "Mob corners, all at once",
         "The graphics card works out every corner of the mobs by itself, instead of the 24 corners of a box one after the other. Needs Mob corners on the graphics card.",
         "The same bytes at the same place."
      );
      add(
         "entities.early_poses",
         "Mob poses, ahead of time",
         "Two other cores work out where each part of a mob is while the game still goes through the other mobs, instead of everything at the end. Needs Mob poses on several cores. Off, it brought too little.",
         "The same maths in the same order gives the same numbers."
      );
      add(
         "entities.kept_turns",
         "Mob turns, kept",
         "Remembers for each part of a mob how it was turned in the last frame and only does the sines and cosines again when that has changed. Needs Mob poses on several cores.",
         "The same angles give the same numbers."
      );
      add(
         "entities.flat_poses",
         "Mob poses, kept",
         "Keeps the finished poses of the last frame and only works out again what has moved. Needs Mob poses on several cores and Mob corners on the graphics card, and takes the place of Mob poses, early.",
         "The same maths in the same order gives the same numbers, and a pose is only kept while everything it comes from has the same bits."
      );
      add(
         "entities.whole_models",
         "Mobs in one piece",
         "Keeps a flat list of all parts and boxes of each mob model, so a mob is one entry for the graphics card and not one for each box. Needs Mob poses on several cores.",
         "The list is compared with the model in every frame. The same boxes with the same poses are drawn in the same order."
      );
      add(
         "entities.own_body",
         "Your own body in new land",
         "In third person you, and what you ride, stay visible when you fly faster than chunks arrive. The game hides everything that stands in a chunk that isn't there yet, you as well.",
         "Only for your own body seen from outside. Other players and mobs are hidden as before. Off gives the game's behavior."
      );
      add(
         "entities.section_clock",
         "Mobs in new land",
         "The game looks at the clock for every mob, to know whether the land around it has faded in yet. If it had at the last look, it has now.",
         "Land only gets more visible with time, so the answer is the same."
      );
      add(
         "entities.render_prep",
         "Mob drawing prep",
         "Caches mob renderers and villager textures, skips duplicate layer animations, resets model poses directly, and writes flames and shadows straight to vertex memory.",
         "Every mob, flame and shadow produces the exact same vertices and textures."
      );
      add(
         "entities.kept_light",
         "Light on mobs",
         "Remembers how bright it is where a mob stands and which ground its shadow falls on, until something in the world can have changed. The game looks that up for every mob in every frame.",
         "Blocks and light are the same until then, so light and shadows are the same numbers."
      );
      add(
         "entities.names",
         "Names of mobs",
         "Asks first whether a mob shows a name at all, before working out from how far away it could be read.",
         "The same names are shown."
      );
      add(
         "entities.kept_states",
         "Animals between ticks",
         "Reads cows, pigs, sheep, chickens and rabbits once after each tick or packet, not in every frame. The frames in between only work out where they are right now.",
         "Nothing else about them can change in between, so every frame shows the same."
      );
      add(
         "entities.resting",
         "Resting animals",
         "The game works through everything an animal could do in each tick. For cows, pigs, sheep, chickens and rabbits that stand still, only what can change is done.",
         "Animals that move, swim, are hurt, burn, ride or have an effect still go the game's way."
      );
      add(
         "entities.items",
         "Items",
         "Works out the faces of an item's model once and writes them together, for dropped, held and framed items and for falling blocks. With \"Mob models on several cores\" up to four threads do it.",
         "The same numbers end up in the same places.",
         "sodium",
         "acceleratedrendering"
      );
      add(
         "entities.out_of_sight",
         "Mobs out of sight",
         "Skips mobs where no line of sight can reach them, like the ones in the caves below you.",
         "Players and glowing, named or leashed mobs are never skipped.",
         "sodium",
         "entityculling"
      );
      add(
         "sky.behind_land",
         "Sky behind the ground",
         "Paints the sky after the ground and only where you can see it, instead of the whole sky first.",
         "Every pixel gets the same colour.",
         "sodium",
         "iris",
         "vulkanmod"
      );
      add(
         "sky.small_veil",
         "Veil below the horizon",
         "Below the horizon the game covers the sky with the color of the fog, although it has just painted everything in that color. By day only the sun and the moon need it, so only their places are covered, not the whole screen.",
         "Everywhere else the same color would lie on the same color.",
         "sodium",
         "iris",
         "vulkanmod"
      );
      add(
         "sky.clouds",
         "Clouds",
         "The shapes of all clouds are listed again each time you or the wind reach the next piece of cloud. That now takes a fraction of the time, so it no longer holds up a frame.",
         "The same list, byte by byte.",
         "sodium"
      );
      add(
         "particles.vertices",
         "Particle corners",
         "Writes the four corners of a particle together.",
         "The vertices are the same numbers.",
         "sodium",
         "asyncparticles"
      );
      add(
         "particles.removal",
         "Particles that disappear",
         "Takes finished particles out of the list in one pass. The game moves up to thousands of others for each of them.",
         "The others stay in the same order."
      );
      add(
         "particles.several_cores",
         "Particles on several cores",
         "Lets up to four threads collect the particles of a frame when there are more than a thousand.",
         "They are put together in the same order. Particles of other mods stay on the render thread.",
         "sodium",
         "asyncparticles"
      );
      add(
         "particles.open_air",
         "Particles in open air",
         "Smoke and other particles that only have air around them move without a search for blocks in their way.",
         "They move just as far. Next to any block the game searches as before.",
         "asyncparticles"
      );
      add(
         "particles.moving",
         "Moving particles on several cores",
         "Lets up to four threads move the particles when there are more than a thousand.",
         "Each only changes itself and has random numbers of its own. Particles that do more, and those of other mods, stay on the render thread.",
         "asyncparticles"
      );
      add(
         "particles.light",
         "Particle light",
         "Looks up the light in each block once per frame instead of once per particle.",
         "Light cannot change in the middle of a frame.",
         "asyncparticles"
      );
      add(
         "particles.kept_light",
         "Light of smoke",
         "Smoke and other particles look up their light once per tick, not in every frame.",
         "It is looked up again as soon as the particle is in another block or a tick, a packet or a light update may have changed something.",
         "asyncparticles"
      );
      add(
         "particles.places",
         "Places for particles",
         "In every tick the game looks at 1,334 random blocks around you for smoke, drips and falling leaves. Those that can't have any are now passed over quickly.",
         "The same places in the same order with the same random numbers."
      );
      add(
         "threads.order",
         "The game goes first",
         "On Windows, background work like generating and building chunks waits a moment when the threads that draw and run the game need the processor. On Linux and macOS this changes nothing.",
         "Everything still gets done the same way. Only who goes first changes.",
         "smoothboot",
         "threadtweak"
      );
      add(
         "threads.linux",
         "The game goes first on Linux",
         "On Linux, three of four threads that generate and build chunks make room at once when the threads that draw and run the game need the processor. Without it a frame can wait some milliseconds, mostly while you fly into new land.",
         "Everything still gets done the same way. Only who goes first changes. Does nothing with fewer than 8 processor threads. When other programs use the whole processor, new chunks can come later.",
         "smoothboot",
         "threadtweak"
      );
      add(
         "threads.startup",
         "Faster startup",
         "Preloads crash report tools and builds the world upgrader on background threads while blocks and items are being set up.",
         "Everything is ready before the game opens its window, and nothing of the game itself changes.",
         "modernfix",
         "lazydfu"
      );
      add(
         "world.block_shapes",
         "Block shapes",
         "Remembers face and support checks for shapes that many blocks share, and builds wall, fence and pane shapes once instead of for every colour and stone.",
         "Every block state ends up with the exact same collision, occlusion and support shapes."
      );
      add(
         "world.block_collisions",
         "Block collisions",
         "Reads blocks straight from the chunk and skips the blocks around a mob when none of them can reach it.",
         "The same blocks are found in the same order.",
         "lithium",
         "moonrise"
      );
      add(
         "world.entity_lookup",
         "Nearby mobs",
         "Goes straight to the parts of the world a mob touches instead of walking through every loaded one beside it.",
         "The same mobs are found in the same order.",
         "lithium",
         "moonrise"
      );
      add(
         "world.solid_mobs",
         "Mobs in the way",
         "A moving mob only asks boats, shulkers and the like whether they block it, not every cow around.",
         "The same ones get in the way, in the same order.",
         "lithium",
         "moonrise"
      );
      add(
         "world.pushing",
         "Mobs pushing each other",
         "Every mob looks for others to push away in every tick. Asks the same questions about them in one go.",
         "The same mobs are pushed, in the same order.",
         "lithium",
         "moonrise"
      );
      add(
         "world.touched_blocks",
         "Blocks in passing",
         "Skips following a mob's way block by block when nothing on it does anything, like air and grass.",
         "Lava, cobwebs, pressure plates and the like still work in the same order.",
         "lithium"
      );
      add(
         "world.chunk_search",
         "Finding chunks",
         "The server remembers all chunks it needed in this tick, not just the last four.",
         "The same chunks are found, and they stay loaded for just as long.",
         "lithium",
         "moonrise"
      );
      add(
         "world.chunk_tickets",
         "Chunk tickets",
         "When a chunk is no longer needed by one thing but still by another, nothing has to be worked out again.",
         "The same chunks stay loaded.",
         "moonrise"
      );
      add(
         "world.chunk_heights",
         "Chunk heights",
         "Chunks remember how low and high the world goes. The game asks the world's settings for every single block it reads.",
         "It is the same number.",
         "lithium",
         "moonrise"
      );
      add(
         "world.random_ticks",
         "Things that grow",
         "Remembers which parts of a chunk have something that grows, melts or spreads, instead of asking all 24 of them in every tick.",
         "The same blocks get their turn, in the same order.",
         "moonrise"
      );
      add(
         "world.planned_ticks",
         "Planned block updates",
         "Water waiting in chunks that are too far away to run no longer costs time in every tick.",
         "The same updates run at the same time, in the same order.",
         "moonrise"
      );
      add(
         "world.redstone_wire",
         "Redstone wire",
         "Whenever something beside it changes, a redstone wire works out its strength from some thirty blocks. Now each of them is read only once, straight from its chunk, and a wire that is asked again in the same tick, while no block has changed, still knows the answer.",
         "The strengths, the order of all updates and their number are the same.",
         "lithium",
         "moonrise"
      );
      add(
         "world.explosions",
         "Explosions",
         "An explosion sends 1,352 rays through the land around it. Each block is asked only once how much it withstands, and what a mob or an item can see of the explosion is worked out without looking for the shape of air.",
         "The same blocks break in the same order, with the same drops, damage and random numbers.",
         "lithium",
         "moonrise"
      );
      add(
         "world.path_finding",
         "Ways of mobs",
         "A mob that looks for its way asks the same place up to nine times how high its floor is. Now it remembers that until the way is found, and what the tags say about a block is asked once.",
         "Every mob finds the same way.",
         "lithium",
         "moonrise"
      );
      add(
         "world.saved_items",
         "Saving full containers",
         "While chunks with full chests, barrels and hoppers are saved, every stack goes through many steps on the server's thread. Now a stack without anything special on it takes one.",
         "What is saved is the same."
      );
      add(
         "world.point_search",
         "Beds and workplaces",
         "Villagers looking for a bed or a workplace skip the parts of the world that have none.",
         "The same places are found in the same order.",
         "lithium",
         "moonrise"
      );
      add(
         "world.nearest_first",
         "Who is closest",
         "Mobs that sort others by distance measure each distance once instead of again for every comparison.",
         "The order is the same, also for those that are equally far away.",
         "moonrise"
      );
      add(
         "world.brains",
         "Villager brains",
         "Keeps the things villagers and other smart mobs may do in one list instead of sets inside maps inside maps.",
         "The same things are tried in the same order.",
         "lithium"
      );
      add(
         "world.sky_sources",
         "Where the sky ends",
         "Finds out how far the sky light reaches into a new chunk for all columns at once instead of one after the other.",
         "The same heights are found.",
         "scalablelux",
         "moonrise"
      );
      add(
         "world.light_copies",
         "Light copies",
         "Copies only the light that changed. The game copies the light of the whole loaded world after every change.",
         "Every copy holds the same light.",
         "scalablelux",
         "moonrise"
      );
      add(
         "generation.noise",
         "Terrain noise",
         "Works out the noise that shapes the land for whole blocks of the map at once instead of place by place.",
         "Every number is the same to the last bit, so the same seed gives the same world.",
         "c2me"
      );
      add(
         "generation.biome_search",
         "Finding biomes",
         "Keeps the list of climates in one array, so finding the best fitting biome doesn't jump all over the memory.",
         "The search goes in the same order, so it finds the same biome, also when two fit equally well.",
         "c2me"
      );
      add(
         "generation.biome_borders",
         "Biome borders",
         "Blends biomes into each other only where two of them meet, and does shared sums once.",
         "Every block gets the same biome.",
         "c2me"
      );
      add(
         "generation.aquifers",
         "Underground water",
         "Goes through caves column by column, so the twelve closest pools are looked up once and not for every block.",
         "The same pools win in the same order, so water, lava and the walls between them are where they always were.",
         "c2me"
      );
      add(
         "generation.surface",
         "Layers of the ground",
         "Decides what the ground is made of for whole stretches of a column, instead of asking every rule for every block.",
         "The same rules decide, so every block is the same. Rules from other mods are still asked for each block.",
         "reterraforged"
      );
      add(
         "generation.block_columns",
         "Filling columns",
         "Puts a stretch of the same block into a new chunk in one go.",
         "The chunk ends up the same, down to the order of its block list.",
         "moonrise"
      );
      add(
         "generation.fixed_trees",
         "Trees in fixed places",
         "In worlds that are made with it on, trees, plants and ores don't depend on the way you come from, so the same seed always grows the same forest, and distant land knows it ahead.",
         "Chunks get their plants in a fixed order, one that the game itself could have taken. New chunks take 10 to 14 percent longer, and distant land takes about one and a half times as long to finish. Worlds and chunks that are there already stay as they are.",
         "c2me",
         "moonrise"
      );
      add(
         "generation.regions",
         "Neighbors of new chunks",
         "Looks up the chunks around a new one when a plant or a building asks for them, instead of all 289 for each step.",
         "Every question gets the same answer, so every block is the same.",
         "c2me",
         "moonrise"
      );
      add(
         "generation.steps",
         "Steps of new chunks",
         "Each chunk in the making keeps the last step it has finished in one number. Every new chunk asks over a thousand times for that, and the game goes through several objects each time.",
         "The answer is the same, so the same steps are done in the same order.",
         "c2me",
         "moonrise"
      );
      add(
         "generation.open_sky",
         "Open sky",
         "Doesn't work out the shape of the air high above new land block by block.",
         "It first makes sure that nothing solid can be up there. The land below is worked out as always, so every block is the same. Worlds that are built differently go the game's way.",
         "c2me"
      );
      add(
         "generation.beards",
         "Ground beside buildings",
         "Raises and lowers new land around a village or another building only where it reaches, instead of asking each of its pieces for every block around.",
         "The same numbers are added in the same order, so the ground is the same.",
         "c2me"
      );
      add(
         "generation.templates",
         "Loading of buildings",
         "Fixes a fault of the game: with data packs or mods that add many buildings, making a new world could stop with an error or hang for good.",
         "Every building is the same. Only how threads wait for each other while they load one is different."
      );
      add(
         "world.packing",
         "Saving empty sections",
         "Packs a piece of the world with only one block or one biome, like the air high above, at once instead of looking at all 4,096 places. Off, still being tested.",
         "The saved world is the same to the last byte.",
         "lithium",
         "c2me"
      );
      add(
         "world.closing",
         "Closing a world",
         "Fixes a fault of the game: with very much left to load, after a very fast flight, closing a world could stop with an error before the last save.",
         "The same things are done in the same order, only not inside each other."
      );
      add(
         "distant.land",
         "Distant land",
         "Lets you switch on land far beyond the loaded chunks, under Quality in the video settings.",
         "While it is switched off, nothing looks different and nothing is slower. Real chunks always stay as they are.",
         "sodium",
         "nvidium",
         "vulkanmod",
         "iris",
         "distanthorizons",
         "voxy"
      );
      add(
         "distant.dense_list",
         "Distant land, only what is seen",
         "The graphics card first leaves out every rectangle of distant land that lies between the middles of the pixels or behind something else, and draws one short list of the rest. Only works while much land is shown (15,000 pieces). Off: it can save time from high up, but on the ground a frame took much longer, up to more than three times.",
         "What is left out would not have colored a single pixel."
      );
      add(
         "distant.flat_land",
         "Distant land, coarser where it is flat",
         "Tiles of distant land that are less than a pixel high in the picture are made of up to eight times wider columns. Off, still being tested.",
         "Far away, neighboring colors are mixed. The line of hills against the sky stays."
      );
      add(
         "distant.end_islands",
         "Distant land, islands of the End",
         "Looks for the outer islands of the End once for many places of distant land. The game looks at 625 chunks for every 8 x 8 blocks.",
         "The same formula in the same order, every number is the same to the last bit. Where a data pack or a mod has other islands, they are asked for as before."
      );
      add(
         "distant.end_plants",
         "Distant land, plants of the End",
         "Lets chorus plants and gateways grow on the distant islands of the End, the same way as trees elsewhere.",
         "In nearly the same places as in real chunks. The Overworld and the Nether stay as they are."
      );
      add(
         "distant.island_undersides",
         "Distant land, undersides of islands",
         "Finds out where each island of the End ends and what lies below it, so that distant islands have undersides and no pillars hang from them. Needs the part for the islands of the End. Where a data pack or a mod builds the End from something else, distant land stays as it was.",
         "Distant islands look like the real ones. Real chunks, the Overworld and the Nether stay as they are."
      );
      add(
         "distant.packed_corners",
         "Distant land, less for each corner",
         "Hands the same values from the corners of distant land to its pixels in fewer places: two instead of five far away, three instead of eight close by. From high up there are tens of millions of corners.",
         "No value is rounded, so every pixel gets the same color."
      );
      add(
         "distant.hide_edge",
         "Distant land, hidden at the edge too",
         "Pieces of distant land that lie across the edge of the picture are also left out while something is in front of them. Until now they were always drawn. On the ground a picture took 8 % less time in a Terralith world.",
         "Each piece left out is looked at once more in the same frame, and drawn if any of it can be seen."
      );
      add(
         "distant.hide_finer",
         "Distant land, hidden more exactly",
         "Whether a piece of distant land is behind something is looked up in finer depths, so more flat pieces behind hills are left out. In a Terralith world a picture took 15 % less time on the ground and 13 % less 60 blocks above it.",
         "More depths are read for each piece. It is only left out if all of it is behind something, so the picture stays the same."
      );
      add(
         "distant.hide_sooner",
         "Distant land, hidden again sooner",
         "Where hardly any distant land is behind something else, looking for it rests for up to 300 frames. Now turning the view ends the rest, and a jump or the dense list no longer begin one by mistake. While walking, the slowest pictures took 3.4 instead of 6.0 ms in one world.",
         "What is drawn needlessly during a rest is behind something else and can't be seen."
      );
      add(
         "distant.shared_trees",
         "Distant land, whole trees",
         "Lets each tree of distant land grow only once. Every tile that it reaches shows the same one, close by and far away, so crowns are no longer cut where two tiles meet and trees no longer jump when you come closer. After joining, the land comes first and these trees a little later.",
         "The trees are other ones than before, as far away from the real ones as those. Real chunks stay as they are."
      );
      add(
         "distant.tree_biomes",
         "uranium.optimizations.tree_biomes",
         "uranium.optimizations.tree_biomes.tip",
         "Only the offsets of the same corners are reused. Each block still chooses its own nearest biome sample, in the same order."
      );
      add(
         "distant.trees_at_once",
         "Distant land, trees right from the start",
         "Finer pieces of distant land come with their real trees at once. Without this many show guessed trees first, and those change into others while you look. Right after a flight 1 % of the picture was still wrong instead of 11 %.",
         "Until a finer piece is finished, the coarser one stays in its place. In a very fast flight more of them are still missing than without this."
      );
      add(
         "distant.loading",
         "Distant land, there when you join",
         "The loading screen of a single player world stays until distant land is finished all around you, and the world is paused for so long. Nobody has to watch it appear.",
         "Joining a world takes longer, by a minute at most. What isn't there by then comes while you play."
      );
      add(
         "distant.server_first",
         "Distant land, the world first",
         "In a fast flight or after a far jump, while the chunks around you are late, distant land makes room for them. They come sooner, and frames are smoother. Measured on one laptop with 4 cores, at ten times the usual flying speed: the world stood still for up to about 2.5 seconds, without this for up to 13.",
         "Distant land is the same, but during such a flight more of it is missing or still simple. With 2 cores that is much more, and after landing it was finished in 90 seconds instead of 64. Nothing changes while you walk or stand still."
      );
      add(
         "distant.hangings",
         "Distant land, vines and moss",
         "In a zoom, trees of distant land keep their vines, hanging moss and roots where a block is large enough in the picture to see them. Off: in a jungle a zoomed picture takes about 6 % longer.",
         "As the game's own trees have them. Further away and without a zoom nothing is drawn."
      );
      add(
         "distant.exact_buildings",
         "Distant land, exact buildings",
         "Works out each building of distant land once and as a whole, on the exact ground below it. So jungle temples and stranded ships stand at their real height, and ships, ruins and temples in the sea and high towers in the End are no longer left out.",
         "Buildings look more like the real ones. Real chunks and what the game makes later stay as they are."
      );
      add(
         "distant.building_ground",
         "uranium.optimizations.building_ground",
         "uranium.optimizations.building_ground.tip",
         "Each block gets the same adjustments in the same order. Only the ground for exact distant buildings is asked for a cell at a time.",
         "c2me"
      );
      add(
         "distant.end_cities",
         "Distant land, cities of the End",
         "Cities of the End can be seen one level further away, for example from the main island, and they come together with the land around them.",
         "Only the End. Its far cities are rougher than the real ones. Real chunks stay as they are."
      );
      add(
         "distant.real_shapes",
         "Distant land, stairs and fences",
         "Stairs, slabs, fences, walls, windows, doors, torches and carpets of close distant buildings have their real shape. Off: they are whole blocks or left out, and beside a mansion a picture takes about 4 % less time. Needs exact buildings and the real plants of distant land.",
         "As real chunks have them. Further away they stay whole blocks."
      );
      add(
         "distant.visited_shapes",
         "Distant land you have seen, stairs and fences",
         "Stairs, slabs, trapdoors, walls, fences, windows, bars, beds, bells and chests on land you have already explored keep their real shape in the distance, close to you and in a zoom, instead of turning into whole blocks. Lamp posts, cages and what stands below a stair keep what is between them and the ground, instead of a pillar of their top block. Also on servers and in flat worlds, and without exact buildings; needs the real plants of distant land.",
         "As real chunks have them, also on land explored before. What is below the top of a block only on land seen again with this on. Further away they stay whole blocks."
      );
      add(
         "distant.seen_crowns",
         "Distant land you have seen, whole spruces",
         "Spruces on land you have already explored keep a closed crown in the distance, instead of a bare trunk with a few flat rings. Also on land explored before and on servers.",
         "The crown is about as wide as the real one, its lowest rings can be missing. Leaves that players have placed and trees without such rings stay as they are."
      );
      add(
         "distant.boulders",
         "Distant land, boulders",
         "Data packs such as Terralith lay boulders on the ground before trees grow. Distant land shows them, and no trees where they lie. Changes nothing in worlds without such a data pack.",
         "As real chunks have them, up to the distance at which each tree is shown. Further away the ground stays without them."
      );
      add(
         "distant.cliffs",
         "Distant land, cliffs and ponds",
         "Data packs such as Terralith lay cliffs and ponds on the ground before trees grow. Distant land shows them, and no trees where they lie. After joining such a world, distant land takes clearly longer to finish. Changes nothing in worlds without such a data pack.",
         "As real chunks have them, up to the distance at which each tree is shown. Further away the ground stays without them."
      );
      add(
         "distant.closed_caves",
         "Distant land, closed caves",
         "Where a cave of real chunks runs into distant land, a dark wall closes it. Before, one looked below the crust of distant land at other land far behind.",
         "Real chunks have the rest of the cave there. Distant land above the ground stays as it is."
      );
      add(
         "distant.plants",
         "Distant land, real plants",
         "Grass, ferns, flowers and dead bushes of distant land stand upright in their real shape, and bamboo is thin and has leaves. Only close to you and in the middle of a zoom.",
         "Most of them stand where the game puts them, too. Further away everything stays as it is."
      );
      add(
         "view.window",
         "Pictures for the window",
         "Windows takes over a millisecond to put a finished picture into the window. The game no longer waits for that, and already works on the next one.",
         "The same pictures arrive in the same order. With V-Sync, or when the graphics card is the slow part, the game waits as before, so the mouse stays quick.",
         "polydium"
      );
      add(
         "view.clear_vignette",
         "Vignette that shows nothing",
         "In bright places the game lays a vignette over the whole picture that is so weak that it changes nothing. That step is left out there. Off, it brought too little.",
         "Only left out where its color is pure black, which takes nothing away from any pixel."
      );
      add(
         "view.joined_passes",
         "Hand without a break",
         "Between the world and the hand the graphics card finishes everything and waits. Both draw onto the same picture, so the hand goes on where the world stopped. Works together with \"Empty depth\" and \"Small uploads\".",
         "The same draws in the same order onto the same picture, the depth is emptied in between as before.",
         "vulkanmod"
      );
      add(
         "view.small_uploads",
         "Small uploads",
         "The corners of the hand and the menus on screen are so few that the graphics card reads them where the game wrote them, instead of copying them first and waiting for that.",
         "The card reads the same bytes.",
         "vulkanmod"
      );
      add(
         "view.joined_menus",
         "Menus without a break",
         "What lies on the screen is drawn in one go with the world and the hand, so the graphics card doesn't finish everything and wait in between. Needs \"Hand without a break\".",
         "The same draws in the same order onto the same picture. They don't look at the depth and don't change it.",
         "vulkanmod"
      );
      add(
         "view.water_mask",
         "Mask without a boat",
         "The game empties a picture as large as the window in every frame, which keeps water out of boats. Without a boat in view nobody reads it, then it stays as it is.",
         "The ground reads it only in frames in which a boat drew into it, and then it is emptied as before.",
         "vulkanmod"
      );
      add(
         "view.frame_data",
         "Numbers of the frame",
         "Camera, time and the places of the sections are written where the graphics card reads them, instead of being copied there first, which it has to wait for.",
         "The card reads the same numbers.",
         "vulkanmod"
      );
      add(
         "view.zoom",
         "Zoom",
         "Hold C to look closer. The wheel goes further. The key can be changed under Key Binds.",
         "Nothing changes until the key is held. Only the view gets closer, not how far you can reach.",
         "zoomify",
         "ok_zoomer",
         "okzoomer",
         "logical_zoom",
         "justzoom",
         "wi_zoom"
      );
      add(
         "view.fullbright",
         "Fullbright",
         "Lets you switch on full light everywhere, next to Brightness in the video settings.",
         "While it is switched off, nothing looks different. Mobs still spawn where it is really dark."
      );
      add(
         "view.preview",
         "Pictures of settings",
         "Shows a picture of before and after for a setting under the mouse or chosen with the keyboard, in the video settings of both looks.",
         "Only Uranium's own settings have pictures. They are read when one is shown and thrown away with the page."
      );
      add(
         "view.water_edge",
         "Edge of water",
         "With your eyes just above water, Minecraft leaves out the water at the bottom of the picture. Now it is there.",
         "Everything else is drawn as before."
      );
      add(
         "view.developer",
         "Developer menu",
         "Ctrl + Alt + U opens a menu with test scenes, showcases and numbers. Adds the command /flyspeed.",
         "Nothing changes until it is opened. Everything is tried out in a world of its own."
      );
      add(
         "view.debug_text",
         "Kept lines of F3",
         "Measures, orders and draws a line of the debug screen anew only when its text, its style, its place, the font or the language changes. Version, computer and the names of the keys are asked once.",
         "Every line is still asked in every frame, only those that can't change aren't. If another mod changes fonts or replaces the screen, it does nothing."
      );
      add(
         "view.debug_rate",
         "F3 30 times a second",
         "Asks the lines of the debug screen at most 30 times a second and shows them unchanged in between.",
         "Charts, crosshair, maps of chunks and the pie stay in every frame. Opening, closing, other entries, another window or GUI size count at once."
      );
      add(
         "view.java_check",
         "Look at Java's settings",
         "Says once on the title screen if Java's settings are really wrong for the game: too little memory, more than the computer can give, a slow garbage collector, or the limit given twice.",
         "Nothing is sent and nothing is changed by itself.",
         "evenflowoptimizations"
      );
      add(
         "view.report_key",
         "Report key",
         "H saves a picture and a text about what you see into the folder uranium-reports, for looking for bugs. Nothing is sent. The text says where you are and, in a world of your own, its seed. The key can be changed under Key Binds.",
         "Nothing changes until the key is pressed."
      );
      add(
         "menus.replace_vanilla_screens",
         "Uranium menus",
         "Opens Uranium's own menus instead of Minecraft's.",
         "Only the menus change, and everything that can be set in Minecraft's can still be reached."
      );
      add(
         "menus.settings_button",
         "Settings button",
         "Adds a button for Uranium's settings to Minecraft's own video settings.",
         "Everything else in Minecraft's menus stays as it is."
      );
      add(
         "menus.gui_size",
         "GUI size",
         "Adds sizes between Minecraft's whole GUI scales, in the video settings.",
         "With a whole size everything is drawn as before."
      );
      add(
         "menus.hidden_world",
         "Hidden world",
         "Hardly draws the world while Uranium's pause menu covers all of it.",
         "The dark picture behind the menu is finished by then. Changed settings and new chunks are still noticed.",
         "iris"
      );
   }
}
