package dev.denismasterherobrine.generatoraccelerator2.features.modded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.features.HarnessWorld;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * The lock of a seeded feature ({@link SeededStatics}) counts as in use only until a placement has made the feature's state. So one
 * placement at the start of a game does not widen the area locks of every later decoration ({@link ModdedFeatures#locksUsed}). A
 * feature that needs the lock in every placement counts for good. The features are placed through {@code Feature.place} on a
 * generation region, as a decoration places them.
 */
public class PlacementLockUseTest {
    /** Fills a static map at its first placement and reads it afterwards, as TerraFirmaGreg's mineshaft ores do. */
    static final class FilledOnce extends Feature<NoneFeatureConfiguration> {
        static final Map<String, Integer> sizes = new HashMap<>();
        static Runnable inside;
        static boolean fills;

        FilledOnce() {
            super(NoneFeatureConfiguration.CODEC);
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            inside.run();
            if (fills && sizes.isEmpty()) {
                sizes.put("vein", 3);
            }
            return true;
        }
    }

    /** Counts its placements in a static field: it needs the lock every time. */
    static final class Counted extends Feature<NoneFeatureConfiguration> {
        static int placements;

        Counted() {
            super(NoneFeatureConfiguration.CODEC);
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            placements++;
            return true;
        }
    }

    @Test
    void lockCountsOnlyUntilTheStateIsMade() throws Exception {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        SeededStatics.register(FilledOnce.class.getName(), null, List.of("sizes"));
        // another test of this JVM may have placed a feature that counts for good
        Field forGood = ModdedFeatures.class.getDeclaredField("locksUsed");
        forGood.setAccessible(true);
        boolean before = forGood.getBoolean(null);
        forGood.setBoolean(null, false);
        try {
            run();
        } finally {
            forGood.setBoolean(null, before);
        }
    }

    private static void run() throws Exception {
        WorldGenRegion region = region();
        FilledOnce feature = new FilledOnce();
        ModdedFeatures.Profile profile = ModdedFeatures.of(FilledOnce.class);
        assertNotNull(profile);
        assertNotNull(profile.init(), "recognized as made once");
        assertFalse(ModdedFeatures.locksUsed(), "nothing placed yet");

        List<Boolean> locked = new ArrayList<>();
        FilledOnce.inside = () -> {
            locked.add(Thread.holdsLock(profile.lock()));
            assertEquals(Thread.holdsLock(profile.lock()), ModdedFeatures.locksUsed(), "the lock counts while it is held");
        };
        FilledOnce.fills = false;
        place(feature, region);
        assertTrue(ModdedFeatures.locksUsed(), "nothing was made, so the next placement takes the lock as well");
        FilledOnce.fills = true;
        place(feature, region);
        assertFalse(ModdedFeatures.locksUsed(), "made, so later placements take no lock");
        place(feature, region);
        assertEquals(List.of(true, true, false), locked, "placements under the lock");
        assertFalse(ModdedFeatures.locksUsed());

        // a placement that waited while another one made the state goes on without the lock
        FilledOnce.sizes.clear();
        Thread first = Thread.currentThread();
        Thread second = new Thread(() -> place(feature, region), "second placement");
        List<Boolean> secondLocked = new ArrayList<>();
        FilledOnce.inside = () -> {
            if (Thread.currentThread() != first) {
                secondLocked.add(Thread.holdsLock(profile.lock()));
                return;
            }
            second.start();
            for (long end = System.nanoTime() + 10_000_000_000L; second.getState() != Thread.State.BLOCKED && System.nanoTime() < end; ) {
                Thread.onSpinWait();
            }
        };
        place(feature, region);
        second.join(10_000L);
        assertFalse(second.isAlive(), "the second placement ended");
        assertEquals(List.of(false), secondLocked, "and ran without the lock");
        assertFalse(ModdedFeatures.locksUsed());

        place(new Counted(), region);
        assertTrue(ModdedFeatures.locksUsed(), "a feature that needs the lock every time counts for good");
    }

    private static void place(Feature<NoneFeatureConfiguration> feature, WorldGenRegion region) {
        assertTrue(feature.place(NoneFeatureConfiguration.INSTANCE, region, null, RandomSource.create(1L), new BlockPos(8, 64, 8)));
    }

    /** A region with what a feature's placement asks before it runs: its centre and its step, which says how far it may write. */
    private static WorldGenRegion region() throws ReflectiveOperationException {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        WorldGenRegion region = (WorldGenRegion) ((Unsafe) theUnsafe.get(null)).allocateInstance(WorldGenRegion.class);
        set(region, "center", new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384),
            HarnessWorld.registries().containers, null));
        set(region, "generatingStep", ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.FEATURES));
        return region;
    }

    private static void set(WorldGenRegion region, String name, Object value) throws ReflectiveOperationException {
        Field f = WorldGenRegion.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(region, value);
    }
}
