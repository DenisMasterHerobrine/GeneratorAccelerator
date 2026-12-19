package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.features.HarnessWorld;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * A parallel decoration's region takes a read key for a chunk 2 or more away when vanilla's lookup hands the chunk out
 * ({@link FarReads}): once per chunk, not for the 3x3, not for a structure or biome lookup, and a decoration that writes the
 * chunk then waits for the reader.
 */
public class FarReadsTest {
    private static final LevelHeightAccessor HEIGHTS = LevelHeightAccessor.create(-64, 384);
    private static final int RADIUS = 8;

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
        List<ChunkAccess> chunks = chunks(center);
        boolean[] granted = new boolean[1];
        FarReads.enter(locks, request, center);
        try {
            WorldGenRegion region = region(center, chunks);
            long keys = AreaLocks.FAR_KEYS.sum();
            ChunkAccess far = region.getChunk(12, 10, ChunkStatus.EMPTY, true);
            assertSame(chunks.get(RADIUS + 2 + RADIUS * (2 * RADIUS + 1)), far, "vanilla's answer");
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "a key for the chunk 2 away");
            region.getChunk(12, 10, ChunkStatus.EMPTY, true);
            region.getChunk(12, 10);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "taken once");
            region.getChunk(11, 9, ChunkStatus.EMPTY, true);
            region.getChunk(10, 10, ChunkStatus.EMPTY, true);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "none for the 3x3, which the decoration holds");
            region.getChunk(15, 4, ChunkStatus.STRUCTURE_STARTS, true);
            region.getChunk(15, 4, ChunkStatus.STRUCTURE_REFERENCES, true);
            region.getChunk(15, 4, ChunkStatus.BIOMES, true);
            assertEquals(keys + 1, AreaLocks.FAR_KEYS.sum(), "none for structures and biomes, which no decoration changes");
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
        region(center, chunks).getChunk(12, 10, ChunkStatus.EMPTY, true);
        assertEquals(keys, AreaLocks.FAR_KEYS.sum());
        locks.release(request);
        assertTrue(granted[0], "and runs once the reader released");
    }

    /** The chunks a decoration's region holds, row by row along x. */
    private static List<ChunkAccess> chunks(ChunkPos center) {
        List<ChunkAccess> out = new ArrayList<>();
        for (int z = center.z - RADIUS; z <= center.z + RADIUS; z++) {
            for (int x = center.x - RADIUS; x <= center.x + RADIUS; x++) {
                ProtoChunk chunk = new ProtoChunk(new ChunkPos(x, z), UpgradeData.EMPTY, HEIGHTS, HarnessWorld.registries().biomes, null);
                chunk.setStatus(ChunkStatus.CARVERS);
                out.add(chunk);
            }
        }
        return out;
    }

    /** A region with what the chunk lookup reads: its chunks and their bounds. The guard is the one its constructor would find. */
    private static WorldGenRegion region(ChunkPos center, List<ChunkAccess> chunks) throws ReflectiveOperationException {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        WorldGenRegion region = (WorldGenRegion) ((Unsafe) theUnsafe.get(null)).allocateInstance(WorldGenRegion.class);
        set(region, "cache", chunks);
        set(region, "center", chunks.get(chunks.size() / 2));
        set(region, "size", 2 * RADIUS + 1);
        set(region, "firstPos", chunks.get(0).getPos());
        set(region, "lastPos", chunks.get(chunks.size() - 1).getPos());
        set(region, "generatingStatus", ChunkStatus.FEATURES);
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
