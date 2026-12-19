package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.features.HarnessWorld;
import dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload.GenerationChunkHolderAccessor;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * A parallel decoration's region takes a read key for a chunk 2 or more away when vanilla's lookup hands the chunk out
 * ({@link FarReads}): once per chunk, not for the 3x3, not for a structure or biome lookup, and a decoration that writes the
 * chunk then waits for the reader.
 */
public class FarReadsTest {
    private static final LevelHeightAccessor HEIGHTS = LevelHeightAccessor.create(-64, 384);

    @Test
    void regionTakesAFarChunkWhenItHandsItOut() throws Exception {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        ChunkPos center = new ChunkPos(10, 10);
        Constructor<AreaLocks> made = AreaLocks.class.getDeclaredConstructor();
        made.setAccessible(true);
        AreaLocks locks = made.newInstance();
        AreaLocks.Request request = AreaLocks.features(center, 1, 0);
        request.onDemand = true;
        assertTrue(locks.acquireOrPark(request, () -> {}));
        StaticCache2D<GenerationChunkHolder> cache = StaticCache2D.create(center.x(), center.z(), 8, FarReadsTest::holder);
        boolean[] granted = new boolean[1];
        FarReads.enter(locks, request, center);
        try {
            WorldGenRegion region = region(center, cache);
            long keys = AreaLocks.FAR_KEYS.sum();
            ChunkAccess far = region.getChunk(12, 10, ChunkStatus.EMPTY, true);
            assertSame(cache.get(12, 10).getChunkIfPresentUnchecked(ChunkStatus.STRUCTURE_STARTS), far, "vanilla's answer");
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "a key for the chunk 2 away");
            region.getChunk(12, 10, ChunkStatus.EMPTY, true);
            region.getChunk(12, 10);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "taken once");
            region.getChunk(11, 9, ChunkStatus.EMPTY, true);
            region.getChunk(10, 10, ChunkStatus.EMPTY, true);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "none for the 3x3, which the decoration holds");
            // the only other lookup vanilla answers this far out: a chunk for its structure starts
            region.getChunk(15, 4, ChunkStatus.STRUCTURE_STARTS, true);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "none for structure starts, which no decoration changes");
            region.getChunk(4, 16, ChunkStatus.EMPTY, true);
            assertEquals(keys + 2, AreaLocks.FAR_KEYS.sum(), "a chunk 6 away");
            assertFalse(locks.acquireOrPark(AreaLocks.features(new ChunkPos(13, 10), 1, 0), () -> granted[0] = true),
                "a decoration that writes the far chunk waits");
            assertTrue(locks.acquireOrPark(AreaLocks.features(new ChunkPos(13, 14), 1, 0), () -> {}), "one that does not runs");
        } finally {
            FarReads.exit();
        }
        // a region made outside a decoration reports nothing
        long keys = AreaLocks.FAR_KEYS.sum();
        region(center, cache).getChunk(12, 10, ChunkStatus.EMPTY, true);
        assertEquals(keys, AreaLocks.FAR_KEYS.sum());
        locks.release(request);
        assertTrue(granted[0], "and runs once the reader released");
    }

    private static GenerationChunkHolder holder(int x, int z) {
        ChunkPos pos = new ChunkPos(x, z);
        ChunkHolder holder = new ChunkHolder(pos, 33, HEIGHTS, null, null, null);
        ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, HEIGHTS, HarnessWorld.registries().containers, null);
        CompletableFuture<ChunkResult<ChunkAccess>> done = CompletableFuture.completedFuture(ChunkResult.of(chunk));
        for (ChunkStatus status : new ChunkStatus[] { ChunkStatus.EMPTY, ChunkStatus.STRUCTURE_STARTS, ChunkStatus.STRUCTURE_REFERENCES, ChunkStatus.BIOMES,
            ChunkStatus.NOISE, ChunkStatus.SURFACE, ChunkStatus.CARVERS }) {
            ((GenerationChunkHolderAccessor) holder).ga2$futures().set(status.getIndex(), done);
        }
        return holder;
    }

    /** A region with what the chunk lookup reads: its centre chunk, its step and its holders. The guard is the one its constructor would find. */
    private static WorldGenRegion region(ChunkPos center, StaticCache2D<GenerationChunkHolder> cache) throws ReflectiveOperationException {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        WorldGenRegion region = (WorldGenRegion) ((Unsafe) theUnsafe.get(null)).allocateInstance(WorldGenRegion.class);
        set(region, "center", cache.get(center.x(), center.z()).getChunkIfPresentUnchecked(ChunkStatus.CARVERS));
        set(region, "generatingStep", ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES));
        set(region, "cache", cache);
        Field guard = null;
        for (Field f : WorldGenRegion.class.getDeclaredFields()) {
            if (f.getType() == FarReads.Guard.class) {
                guard = f;
            }
        }
        assertNotNull(guard, "the region keeps its decoration's guard");
        guard.setAccessible(true);
        guard.set(region, FarReads.guardFor(center, ChunkStatus.FEATURES));
        return region;
    }

    private static void set(WorldGenRegion region, String name, Object value) throws ReflectiveOperationException {
        Field f = WorldGenRegion.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(region, value);
    }
}
