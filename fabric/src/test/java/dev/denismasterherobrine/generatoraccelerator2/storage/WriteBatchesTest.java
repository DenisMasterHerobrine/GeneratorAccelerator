package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.mixin.storage.RegionFileAccessor;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.InflaterInputStream;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.nbt.TagType;
import net.minecraft.nbt.visitors.SkipAll;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Saves written as a group ({@link WriteBatches}) give the region file a single write gives: nothing of a group is in the file's
 * header before its bytes are written, a fresh file holds the same bytes, chunks saved again read back as saved, a failed group
 * leaves the header as it was, and an IO worker with saves waiting writes them in groups.
 */
public class WriteBatchesTest {
    private static final Logger LOGGER = LoggerFactory.getLogger(WriteBatchesTest.class);

    private static RegionStorageInfo info() {
        return new RegionStorageInfo("test", ResourceKey.create(Registries.DIMENSION, Identifier.withDefaultNamespace("overworld")), "chunk");
    }

    @Test
    void groupWritesWhatSingleWritesWrite(@TempDir Path dir) throws IOException {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        assertTrue(WriteBatches.enabled(), WriteBatches.stats());
        Path grouped = Files.createDirectories(dir.resolve("grouped"));
        Path single = Files.createDirectories(dir.resolve("single"));
        List<CompoundTag> tags = FastRegionWriteTest.synthetic();
        List<CompoundTag> back = readBack(tags);
        int n = 40;
        long headers = WriteBatches.HEADER_WRITES.sum();
        long data = WriteBatches.DATA_WRITES.sum();
        try (RegionFile file = new RegionFile(info(), grouped.resolve("r.0.0.mca"), grouped, false);
             RegionFile reference = new RegionFile(info(), single.resolve("r.0.0.mca"), single, false)) {
            WriteBatches.Batch batch = new WriteBatches.Batch();
            List<CompletableFuture<Void>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                ChunkPos pos = pos(i);
                CompoundTag tag = tags.get(i % tags.size());
                CompletableFuture<Void> result = new CompletableFuture<>();
                results.add(result);
                batch.begin(pos, result);
                batch.defer((WriteBatches.File) file);
                ((RegionFileAccessor) file).ga2$write(pos, FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId()));
                batch.written(LOGGER);
                ((RegionFileAccessor) reference).ga2$write(pos, FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId()));
            }
            assertTrue(WriteBatches.ENABLED, "the group's writes reached WriteBatches");
            assertEquals(0L, Files.size(grouped.resolve("r.0.0.mca")), "nothing of the group is in the file before its end");
            assertFalse(results.get(0).isDone(), "a save is answered at the group's end");
            batch.end(LOGGER);
            for (CompletableFuture<Void> result : results) {
                assertTrue(result.isDone() && !result.isCompletedExceptionally());
            }
            assertEquals(headers + 1, WriteBatches.HEADER_WRITES.sum(), "one header write for the group");
            assertEquals(data + 1, WriteBatches.DATA_WRITES.sum(), "sectors that follow each other are one write");
            for (int i = 0; i < n; i++) {
                assertEquals(text(back.get(i % tags.size())), text(read(file, pos(i))), "chunk " + i);
            }

            // the same chunks again, each with another tag: old sectors are released at the group's end
            WriteBatches.Batch again = new WriteBatches.Batch();
            for (int i = 0; i < n; i++) {
                ChunkPos pos = pos(i);
                CompoundTag tag = tags.get((i + 1) % tags.size());
                again.begin(pos, new CompletableFuture<>());
                again.defer((WriteBatches.File) file);
                ((RegionFileAccessor) file).ga2$write(pos, FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId()));
                again.written(LOGGER);
            }
            // what a crash in the middle of the group would leave: the file on disk still reads as before the group
            try (RegionFile onDisk = new RegionFile(info(), grouped.resolve("r.0.0.mca"), grouped, false)) {
                for (int i = 0; i < n; i++) {
                    assertEquals(text(back.get(i % tags.size())), text(read(onDisk, pos(i))), "the file on disk still holds chunk " + i + "'s earlier save");
                }
            }
            again.end(LOGGER);
            for (int i = 0; i < n; i++) {
                assertEquals(text(back.get((i + 1) % tags.size())), text(read(file, pos(i))), "chunk " + i + " saved again");
            }
        }
        // what a single write leaves is what a fresh group leaves
        try (RegionFile file = new RegionFile(info(), grouped.resolve("r.1.0.mca"), grouped, false)) {
            WriteBatches.Batch batch = new WriteBatches.Batch();
            for (int i = 0; i < n; i++) {
                batch.begin(pos(i), new CompletableFuture<>());
                batch.defer((WriteBatches.File) file);
                ((RegionFileAccessor) file).ga2$write(pos(i), FastRegionWrite.encode(tags.get(i % tags.size()), RegionFileVersion.VERSION_DEFLATE.getId()));
            }
            batch.end(LOGGER);
        }
        try (RegionFile reference = new RegionFile(info(), single.resolve("r.1.0.mca"), single, false)) {
            for (int i = 0; i < n; i++) {
                ((RegionFileAccessor) reference).ga2$write(pos(i), FastRegionWrite.encode(tags.get(i % tags.size()), RegionFileVersion.VERSION_DEFLATE.getId()));
            }
        }
        byte[] x = Files.readAllBytes(grouped.resolve("r.1.0.mca"));
        byte[] y = Files.readAllBytes(single.resolve("r.1.0.mca"));
        // timestamps (second 4 KiB) are the wall clock of each write
        Arrays.fill(x, 4096, 8192, (byte) 0);
        Arrays.fill(y, 4096, 8192, (byte) 0);
        assertArrayEquals(y, x, "region file bytes");
        // the file saved twice reads back from disk
        try (RegionFile file = new RegionFile(info(), grouped.resolve("r.0.0.mca"), grouped, false)) {
            for (int i = 0; i < n; i++) {
                assertEquals(text(back.get((i + 1) % tags.size())), text(read(file, pos(i))), "chunk " + i + " after reopening");
            }
            long sectors = 2;
            for (int i = 0; i < n; i++) {
                sectors += WriteBatches.sectors(FastRegionWrite.encode(tags.get(i % tags.size()), RegionFileVersion.VERSION_DEFLATE.getId()).remaining());
                sectors += WriteBatches.sectors(FastRegionWrite.encode(tags.get((i + 1) % tags.size()), RegionFileVersion.VERSION_DEFLATE.getId()).remaining());
            }
            assertTrue(Files.size(grouped.resolve("r.0.0.mca")) <= sectors * 4096L, "no sector beyond the two saves of each chunk");
        }
        System.out.println("WriteBatchesTest: " + WriteBatches.stats());
    }

    @Test
    void failedGroupLeavesTheHeaderAsItWas(@TempDir Path dir) throws IOException {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L);
        Path folder = Files.createDirectories(dir.resolve("failing"));
        List<CompoundTag> tags = FastRegionWriteTest.synthetic();
        RegionFile file = new RegionFile(info(), folder.resolve("r.0.0.mca"), folder, false);
        ((RegionFileAccessor) file).ga2$write(pos(0), FastRegionWrite.encode(tags.get(0), RegionFileVersion.VERSION_DEFLATE.getId()));
        long failed = WriteBatches.FAILED.sum();
        WriteBatches.Batch batch = new WriteBatches.Batch();
        List<CompletableFuture<Void>> results = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            CompletableFuture<Void> result = new CompletableFuture<>();
            results.add(result);
            batch.begin(pos(i), result);
            batch.defer((WriteBatches.File) file);
            ((RegionFileAccessor) file).ga2$write(pos(i), FastRegionWrite.encode(tags.get(1), RegionFileVersion.VERSION_DEFLATE.getId()));
        }
        // the disk goes away under the group
        ((WriteBatches.File) file).ga2$batchChannel().close();
        batch.end(LOGGER);
        assertEquals(failed + 1, WriteBatches.FAILED.sum());
        for (CompletableFuture<Void> result : results) {
            assertTrue(result.isCompletedExceptionally(), "each save of the failed group fails");
            assertThrows(CompletionException.class, result::join);
        }
        assertTrue(file.hasChunk(pos(0)), "the chunk saved before the group is still named");
        assertFalse(file.hasChunk(pos(1)), "a chunk of the failed group is not");
        assertFalse(file.hasChunk(pos(2)));
        assertThrows(IOException.class, file::close);
        try (RegionFile reopened = new RegionFile(info(), folder.resolve("r.0.0.mca"), folder, false)) {
            assertEquals(text(readBack(tags).get(0)), text(read(reopened, pos(0))), "the earlier save is what the file holds");
        }
    }

    /** An IO worker held up while saves arrive writes them in groups, and every chunk reads back as saved. */
    @Test
    void ioWorkerWritesWaitingSavesTogether(@TempDir Path dir) throws Exception {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L);
        List<CompoundTag> tags = FastRegionWriteTest.synthetic();
        List<CompoundTag> back = readBack(tags);
        int n = 150;
        long groups = WriteBatches.GROUPS.sum();
        long saves = WriteBatches.SAVES.sum();
        try (SimpleRegionStorage storage = new SimpleRegionStorage(info(), dir.resolve("region"), DataFixers.getDataFixer(), false, DataFixTypes.CHUNK)) {
            ChunkPos first = new ChunkPos(40, 40);
            storage.write(first, tags.get(0)).join();
            CountDownLatch reached = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            // a scan of the saved chunk holds the IO thread until the saves are queued
            CompletableFuture<Void> scan = storage.chunkScanner().scanChunk(first, new SkipAll() {
                @Override
                public StreamTagVisitor.ValueResult visitRootEntry(TagType<?> type) {
                    reached.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return StreamTagVisitor.ValueResult.CONTINUE;
                }
            });
            assertTrue(reached.await(30, TimeUnit.SECONDS), "the scan reached the IO thread");
            List<CompletableFuture<Void>> results = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                results.add(storage.write(pos(i), tags.get(i % tags.size())));
            }
            // one chunk saved twice while waiting: the later tag is the one written
            results.add(storage.write(pos(3), tags.get(5 % tags.size())));
            release.countDown();
            scan.join();
            CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
            assertTrue(WriteBatches.GROUPS.sum() > groups, "saves that waited together were written as groups: " + WriteBatches.stats());
            assertTrue(WriteBatches.SAVES.sum() - saves >= n / 2, "most of the waiting saves went into groups: " + WriteBatches.stats());
            for (int i = 0; i < n; i++) {
                Optional<CompoundTag> read = storage.read(pos(i)).join();
                assertEquals(text(i == 3 ? back.get(5 % tags.size()) : back.get(i % tags.size())), text(read.orElse(null)), "chunk " + i);
            }
        }
        // and from the files, by a storage of its own
        try (SimpleRegionStorage storage = new SimpleRegionStorage(info(), dir.resolve("region"), DataFixers.getDataFixer(), false, DataFixTypes.CHUNK)) {
            for (int i = 0; i < n; i++) {
                assertEquals(text(i == 3 ? back.get(5 % tags.size()) : back.get(i % tags.size())), text(storage.read(pos(i)).join().orElse(null)), "chunk " + i + " from disk");
            }
        }
        System.out.println("WriteBatchesTest (IO worker): " + WriteBatches.stats() + "; " + IoDrain.stats());
    }

    /** Chunks across two rows of one region, so the saves go to one file. */
    private static ChunkPos pos(int i) {
        return new ChunkPos(i % 32, (i / 32) % 32);
    }

    /** Each tag as a save reads back. Vanilla writes a string past 65,535 bytes as an empty one. */
    private static List<CompoundTag> readBack(List<CompoundTag> tags) throws IOException {
        List<CompoundTag> back = new ArrayList<>();
        for (CompoundTag tag : tags) {
            ByteBuffer buffer = FastRegionWrite.encode(tag, RegionFileVersion.VERSION_DEFLATE.getId());
            try (DataInputStream in = new DataInputStream(new InflaterInputStream(
                new ByteArrayInputStream(buffer.array(), buffer.arrayOffset() + 5, buffer.remaining() - 5)))) {
                back.add(NbtIo.read(in));
            }
        }
        return back;
    }

    /** A tag as text, keys sorted. Tags with a NaN in them never equal each other. */
    private static String text(CompoundTag tag) {
        return String.valueOf(tag);
    }

    private static CompoundTag read(RegionFile file, ChunkPos pos) throws IOException {
        try (DataInputStream in = file.getChunkDataInputStream(pos)) {
            return in == null ? null : NbtIo.read(in);
        }
    }
}
