package dev.denismasterherobrine.generatoraccelerator2.carver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.CaveCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import org.junit.jupiter.api.Test;

/**
 * {@link ModdedCarvers}: a carver that keeps a random source between carves, as Twilight Forest 4.3's cave carver for 1.20.1
 * does, carves one chunk at a time. Vanilla's carvers and modded ones without such state keep carving in parallel.
 */
public class ModdedCarversTest {
    private static final int DRAWS = 20_000;

    abstract static class Base extends WorldCarver<CaveCarverConfiguration> {
        Base() {
            super(CaveCarverConfiguration.CODEC);
        }

        @Override
        public boolean isStartChunk(CaveCarverConfiguration config, RandomSource random) {
            return true;
        }
    }

    /** Draws from its own random source while it carves. */
    static final class KeepsRandom extends Base {
        private final RandomSource rand = RandomSource.create();

        @Override
        public boolean carve(CarvingContext context, CaveCarverConfiguration config, ChunkAccess chunk, Function<BlockPos, Holder<Biome>> biomes,
                             RandomSource random, Aquifer aquifer, ChunkPos source, CarvingMask mask) {
            int sum = 0;
            for (int i = 0; i < DRAWS; i++) {
                sum += rand.nextInt(10);
            }
            return sum >= 0;
        }
    }

    /** Draws only from the random source of the call. */
    static final class UsesGivenRandom extends Base {
        @Override
        public boolean carve(CarvingContext context, CaveCarverConfiguration config, ChunkAccess chunk, Function<BlockPos, Holder<Biome>> biomes,
                             RandomSource random, Aquifer aquifer, ChunkPos source, CarvingMask mask) {
            return random.nextInt(10) == 0;
        }
    }

    @Test
    void onlyCarversWithSharedStateAreLocked() {
        assertNotNull(ModdedCarvers.lock(new KeepsRandom()));
        assertNull(ModdedCarvers.lock(new UsesGivenRandom()));
        assertNull(ModdedCarvers.lock(WorldCarver.CAVE));
        assertNull(ModdedCarvers.lock(WorldCarver.NETHER_CAVE));
        assertNull(ModdedCarvers.lock(WorldCarver.CANYON));
    }

    /** Without the lock, {@code LegacyRandomSource} throws "Accessing LegacyRandomSource from multiple threads" here. */
    @Test
    void chunksCarvedAtOnceDoNotShareTheRandom() throws Exception {
        TerrainHarness.World w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 5L);
        ConfiguredWorldCarver<CaveCarverConfiguration> carver = new ConfiguredWorldCarver<>(new KeepsRandom(), null);
        int threads = 8;
        int carves = 10;
        long before = ModdedCarvers.SERIALIZED.sum();
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> running = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                ProtoChunk chunk = w.emptyChunk(t, 0);
                running.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < carves; i++) {
                        carver.carve(null, chunk, null, null, null, chunk.getPos(), null);
                    }
                    return null;
                }));
            }
            for (Future<?> f : running) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(before + (long) threads * carves, ModdedCarvers.SERIALIZED.sum(), "every carve ran under the lock");
    }
}
