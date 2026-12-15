package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.config.ConfigSpec;

/**
 * Config for saving and loading chunks ({@code config/generatoraccelerator2/storage.toml}). Saved chunks hold vanilla's tags in
 * vanilla's format (their deflate stream is vanilla's bytes at {@code compressionLevel} 6), and loaded chunks are the same
 * objects vanilla builds, with every setting.
 */
public final class StorageConfig {
    private StorageConfig() {}

    public static final ConfigSpec SPEC;
    public static final ConfigSpec.BooleanValue FAST_PACK;
    public static final ConfigSpec.BooleanValue FAST_REGION_WRITE;
    public static final ConfigSpec.BooleanValue REGION_SCAN;
    public static final ConfigSpec.BooleanValue PRECOMPRESS;
    public static final ConfigSpec.BooleanValue SECTION_CODEC;
    public static final ConfigSpec.BooleanValue SAVE_PREP;
    public static final ConfigSpec.IntValue SYNC_DELAY_MS;
    public static final ConfigSpec.BooleanValue WRITE_BATCHES;
    public static final ConfigSpec.IntValue COMPRESSION_LEVEL;
    public static final ConfigSpec.BooleanValue PARALLEL_READ;
    public static final ConfigSpec.BooleanValue LOAD_PREP;
    public static final ConfigSpec.BooleanValue CLEAN_LOADS;

    static {
        ConfigSpec.Builder b = new ConfigSpec.Builder();
        b.push("storage");
        FAST_PACK = b.comment("Re-pack block and biome palettes for saving in one pass over each section, with vanilla's palette order",
            "and bit widths, instead of through a hash palette per entry.").define("fastPack", true);
        FAST_REGION_WRITE = b.comment("Write a chunk's NBT into a plain buffer and compress it with a reused compressor at compressionLevel (at 6 the same bytes as vanilla's)",
            "instead of through locked streams and a new compressor per chunk. Only for deflate region files (the default).").define("fastRegionWrite", true);
        REGION_SCAN = b.comment("Check a region for chunks saved by older versions (blending) in one task on the IO thread instead of 1024 round trips,",
            "each of which waits behind a chunk write. Matters on slow disks, where it holds up chunk generation.").define("regionScan", true);
        PRECOMPRESS = b.comment("Compress saved chunks on the worker pool as soon as they are handed to the region file's IO thread (the bytes the IO thread would write),",
            "so the one IO thread per storage only writes. Needs fastRegionWrite.").define("precompress", true);
        SECTION_CODEC = b.comment("Build the block state and biome tags of saved sections directly (same tags) instead of through the generic codecs.")
            .define("sectionCodec", true);
        SAVE_PREP = b.comment("Encode an unloading chunk's sections on the worker pool before the server thread saves it; the save takes each tag",
            "when its section is unchanged since (same tags), so the server thread mostly assembles the chunk's tag. An unload waits",
            "at most ten ticks for its sections. Needs fastPack and sectionCodec.").define("savePrep", true);
        COMPRESSION_LEVEL = b.comment("zlib level of saved chunks in deflate region files (the default format). The format stays vanilla's, so every",
            "Minecraft version and every world tool reads the chunks at any level, with or without GA2. 1 compresses about three times",
            "as fast as vanilla's 6 (1.7 to 2.6 ms of CPU per chunk at 6 in measured worlds) and the files come out about a fifth larger.",
            "6 writes vanilla's exact bytes. Needs fastRegionWrite.").defineInRange("compressionLevel", 1, 1, 9);
        SYNC_DELAY_MS = b.comment("Region files that vanilla would sync on every chunk write (singleplayer, and servers with sync-chunk-writes=true) are",
            "synced once per batch of writes instead, at most this many milliseconds after the batch's first write. The bytes on disk are the",
            "same. A crash loses at most the last batch, as vanilla's sync-chunk-writes=false loses its last writes. On a hard disk a synced",
            "write is a head move and a flush, twice per chunk, which held saving to about 50 chunks a second. 0 = vanilla's write-through.")
            .defineInRange("syncDelayMs", 200, 0, 60000);
        WRITE_BATCHES = b.comment("Chunk saves that wait for the region file's IO thread at the same time are written together: their bytes first, then",
            "each region file's header once, instead of a header write after every chunk. Same chunks, same file format, and the header",
            "still follows the bytes it names. A save that waits alone is written as before. Needs fastRegionWrite.").define("writeBatches", true);
        b.pop();
        b.push("loading");
        PARALLEL_READ = b.comment("Loading saved chunks: the region file's IO thread only reads a chunk's bytes, and the chunk is decompressed and",
            "parsed on the worker pool (same tag), so loads are not queued behind one thread. Chunk and entity storage.").define("parallelRead", true);
        LOAD_PREP = b.comment("Loading saved chunks: decode the sections' block and biome palettes, build the sections (block counts) and read the",
            "scheduled tick lists on the worker pool before the server thread reads the chunk; the server thread takes the results",
            "(the same objects it would build) when the tags are unchanged.").define("loadPrep", true);
        CLEAN_LOADS = b.comment("A full chunk read from disk is saved again only when something changed it. Vanilla writes every loaded chunk back at",
            "its unload, also one that was only looked at. Chunks that start ticking, get a new scheduled tick, have mod data attachments,",
            "or were upgraded from an older version are saved as vanilla saves them.").define("skipUnchangedSaves", true);
        b.pop();
        SPEC = b.build();
    }

    public static int syncDelayMs() {
        try {
            return !SPEC.isLoaded() ? 200 : SYNC_DELAY_MS.get();
        } catch (RuntimeException e) {
            return 200;
        }
    }

    public static boolean writeBatches() {
        try {
            return !SPEC.isLoaded() || WRITE_BATCHES.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static int compressionLevel() {
        try {
            return !SPEC.isLoaded() ? 1 : COMPRESSION_LEVEL.get();
        } catch (RuntimeException e) {
            return 1;
        }
    }

    public static boolean fastRegionWrite() {
        try {
            return !SPEC.isLoaded() || FAST_REGION_WRITE.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean regionScan() {
        try {
            return !SPEC.isLoaded() || REGION_SCAN.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean precompress() {
        try {
            return !SPEC.isLoaded() || PRECOMPRESS.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean savePrep() {
        try {
            return !SPEC.isLoaded() || SAVE_PREP.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean sectionCodec() {
        try {
            return !SPEC.isLoaded() || SECTION_CODEC.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean parallelRead() {
        try {
            return !SPEC.isLoaded() || PARALLEL_READ.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean loadPrep() {
        try {
            return !SPEC.isLoaded() || LOAD_PREP.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean cleanLoads() {
        try {
            return !SPEC.isLoaded() || CLEAN_LOADS.get();
        } catch (RuntimeException e) {
            return true;
        }
    }

    public static boolean fastPack() {
        try {
            return !SPEC.isLoaded() || FAST_PACK.get();
        } catch (RuntimeException e) {
            return true;
        }
    }
}
