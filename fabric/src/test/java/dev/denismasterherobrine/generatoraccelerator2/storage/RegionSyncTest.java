package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.mixin.storage.RegionFileAccessor;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A region file opened for batched syncing ({@link RegionSync}) is forced once it went quiet or was written too long without a
 * pause (by a sync thread, not the writing one, through a channel of its own), not by its number of writes, is clean
 * after vanilla's own flush and close, and holds the same bytes as a file synced on every write.
 */
public class RegionSyncTest {
    @Test
    void batchedFileIsForcedByBatchSizeAndTime(@TempDir Path dir) throws IOException {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        // the timer thread must not force the file while this test counts its writes
        System.setProperty("generatoraccelerator2.syncQuietMs", "600000");
        try {
            run(dir);
        } finally {
            System.clearProperty("generatoraccelerator2.syncQuietMs");
        }
    }

    private static void run(Path dir) throws IOException {
        assertFalse(RegionSync.openUnsynced(false, null), "a storage that does not sync stays as it is");
        assertFalse(RegionSync.consumeClaim(), "no claim without a sync request");
        assertTrue(RegionSync.enabled(), "batched syncing off: " + RegionSync.stats());
        RegionStorageInfo info = new RegionStorageInfo("test", ResourceKey.create(Registries.DIMENSION, ResourceLocation.withDefaultNamespace("overworld")), "chunk");
        Path batched = dir.resolve("batched");
        Path synced = dir.resolve("synced");
        Files.createDirectories(batched);
        Files.createDirectories(synced);
        List<CompoundTag> tags = FastRegionWriteTest.synthetic();
        long quiet = 10_000_000L;
        RegionSync.Batched b;
        FileChannel own;
        try (RegionFile file = new RegionFile(info, batched.resolve("r.0.0.mca"), batched, RegionSync.openUnsynced(true, null));
             RegionFile reference = new RegionFile(info, synced.resolve("r.0.0.mca"), synced, true)) {
            b = (RegionSync.Batched) (Object) file;
            assertTrue(b.ga2$batched(), "the file took the claim");
            assertFalse(((RegionSync.Batched) (Object) reference).ga2$batched(), "a synced file is not batched");
            int written = 0;
            for (int i = 0; i < 3; i++) {
                write(file, reference, tags, written++);
            }
            assertEquals(3, b.ga2$dirtyWrites());
            long since = b.ga2$dirtySince();
            long last = b.ga2$lastWrite();
            assertTrue(since != 0L, "dirty since the first write");
            assertTrue(last - since >= 0L, "the last write is not before the first");
            long quietForces = RegionSync.FORCES_QUIET.sum();
            RegionSync.due(last + quiet - 1, quiet, false);
            assertEquals(3, b.ga2$dirtyWrites(), "not quiet long enough yet");
            RegionSync.due(last + quiet, quiet, false);
            assertEquals(0, b.ga2$dirtyWrites(), "forced once the file went quiet");
            assertEquals(0L, b.ga2$dirtySince());
            assertEquals(quietForces + 1, RegionSync.FORCES_QUIET.sum());
            own = b.ga2$syncChannel();
            assertNotNull(own, "forced through a channel of its own");
            assertNotSame(b.ga2$channel(), own, "not the channel the IO thread writes through");
            assertTrue(own.isOpen());

            // a file written without a pause is not forced by its number of writes, only by its age
            long inline = RegionSync.FORCES_INLINE.sum();
            for (int i = 0; i < 100; i++) {
                write(file, reference, tags, written++);
            }
            assertEquals(100, b.ga2$dirtyWrites(), "100 writes in a row are not forced");
            assertEquals(inline, RegionSync.FORCES_INLINE.sum(), "the writing thread did not force the file");
            since = b.ga2$dirtySince();
            long maxAge = RegionSync.MAX_AGE_FACTOR * quiet;
            b.ga2$setLastWrite(since + maxAge - 1); // still being written when its age is up
            RegionSync.due(since + maxAge - 1, quiet, false);
            assertEquals(100, b.ga2$dirtyWrites(), "written recently and not old enough");
            long dueForces = RegionSync.FORCES_DUE.sum();
            RegionSync.due(since + maxAge, quiet, false);
            assertEquals(0, b.ga2$dirtyWrites(), "forced once written too long without a pause");
            assertEquals(dueForces + 1, RegionSync.FORCES_DUE.sum());

            // the timer hands due files to the sync threads (its own period here is 300 s)
            write(file, reference, tags, written++);
            quietForces = RegionSync.FORCES_QUIET.sum();
            RegionSync.due(b.ga2$lastWrite() + quiet, quiet, true);
            long deadline = System.nanoTime() + 10_000_000_000L;
            while ((RegionSync.waitsForSync(b) || RegionSync.FORCES_QUIET.sum() == quietForces) && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertEquals(0, b.ga2$dirtyWrites(), "a sync thread forced the quiet file");
            assertFalse(RegionSync.waitsForSync(b));
            assertEquals(quietForces + 1, RegionSync.FORCES_QUIET.sum());
            write(file, reference, tags, written++);
            assertEquals(1, b.ga2$dirtyWrites());
            file.flush();
            assertEquals(0, b.ga2$dirtyWrites(), "vanilla's flush leaves the file clean");
            assertEquals(0L, b.ga2$dirtySince());
            write(file, reference, tags, written++);
            assertEquals(1, b.ga2$dirtyWrites());
        }
        assertTrue(b.ga2$closed());
        assertEquals(0, b.ga2$dirtyWrites(), "closing leaves the file clean");
        assertNull(b.ga2$syncChannel(), "the force channel is let go with the file");
        assertFalse(own.isOpen(), "the force channel is closed with the file");
        assertNull(RegionSync.syncChannel(b), "a closed file is not opened again");
        byte[] x = Files.readAllBytes(batched.resolve("r.0.0.mca"));
        byte[] y = Files.readAllBytes(synced.resolve("r.0.0.mca"));
        // timestamps (second 4 KiB) are the wall clock of each write
        Arrays.fill(x, 4096, 8192, (byte) 0);
        Arrays.fill(y, 4096, 8192, (byte) 0);
        assertArrayEquals(y, x, "region file bytes");
        System.out.println("RegionSyncTest: " + RegionSync.stats());
    }

    private static void write(RegionFile file, RegionFile reference, List<CompoundTag> tags, int n) throws IOException {
        ChunkPos pos = new ChunkPos(n % 32, (n / 32) % 32);
        CompoundTag tag = tags.get(n % tags.size());
        ((RegionFileAccessor) file).ga2$write(pos, FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId()));
        ((RegionFileAccessor) reference).ga2$write(pos, FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId()));
    }
}
