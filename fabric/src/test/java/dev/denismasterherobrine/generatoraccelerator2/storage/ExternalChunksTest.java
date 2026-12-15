package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A region file deletes a chunk's external file only when the folder holds one ({@link ExternalChunks}): after an oversized write
 * of the chunk, and for a file an earlier run left. Writes of chunks without such a file leave the delete out. The chunks read
 * back as written.
 */
public class ExternalChunksTest {
    @Test
    void deletesOnlyFilesTheFolderHolds(@TempDir Path dir) throws IOException {
        RegionStorageInfo info = new RegionStorageInfo("test", ResourceKey.create(Registries.DIMENSION, ResourceLocation.withDefaultNamespace("overworld")), "chunk");
        Path folder = dir.resolve("region");
        Files.createDirectories(folder);
        // a file an earlier run left for chunk (2, 0)
        Files.write(folder.resolve("c.2.0.mcc"), new byte[] { 1, 2, 3 });
        byte[] small = bytes(5_000, 1);
        // past 256 sectors of 4 KB, so the chunk goes to its own file
        byte[] big = bytes(1_100_000, 2);
        try (RegionFile file = new RegionFile(info, folder.resolve("r.0.0.mca"), folder, RegionFileVersion.VERSION_NONE, false)) {
            assertTrue(ExternalChunks.on(), ExternalChunks.stats());
            long leftOut = ExternalChunks.LEFT_OUT.sum();
            long deleted = ExternalChunks.DELETED.sum();

            write(file, new ChunkPos(0, 0), small);
            assertEquals(leftOut + 1, ExternalChunks.LEFT_OUT.sum(), "no file of chunk (0, 0)");

            write(file, new ChunkPos(1, 0), big);
            assertTrue(Files.exists(folder.resolve("c.1.0.mcc")), "the oversized chunk is in its own file");
            assertArrayEquals(big, read(file, new ChunkPos(1, 0)));

            write(file, new ChunkPos(1, 0), small);
            assertFalse(Files.exists(folder.resolve("c.1.0.mcc")), "the external file goes with the next normal write");
            assertEquals(deleted + 1, ExternalChunks.DELETED.sum());

            write(file, new ChunkPos(2, 0), small);
            assertFalse(Files.exists(folder.resolve("c.2.0.mcc")), "the earlier run's file is in the folder's list and goes");
            assertEquals(deleted + 2, ExternalChunks.DELETED.sum());

            write(file, new ChunkPos(3, 0), small);
            file.clear(new ChunkPos(3, 0));
            assertEquals(leftOut + 3, ExternalChunks.LEFT_OUT.sum(), "chunk (3, 0) had no file to delete, at its write or its clear");

            assertArrayEquals(small, read(file, new ChunkPos(0, 0)));
            assertArrayEquals(small, read(file, new ChunkPos(1, 0)));
            assertArrayEquals(small, read(file, new ChunkPos(2, 0)));
            assertFalse(file.doesChunkExist(new ChunkPos(3, 0)));
        }
    }

    private static byte[] bytes(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    private static void write(RegionFile file, ChunkPos pos, byte[] data) throws IOException {
        try (DataOutputStream out = file.getChunkDataOutputStream(pos)) {
            out.write(data);
        }
    }

    private static byte[] read(RegionFile file, ChunkPos pos) throws IOException {
        try (DataInputStream in = file.getChunkDataInputStream(pos)) {
            return in.readAllBytes();
        }
    }
}
