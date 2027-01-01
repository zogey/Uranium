package dev.uranium.client.distant;

/** Every LevelChunk. Another number after each change of its blocks, and no two chunks of a client have the same. 0: nobody knows, for example in a chunk that another mod made. */
public interface ChunkStamp {
   long uranium$stamp();
}
