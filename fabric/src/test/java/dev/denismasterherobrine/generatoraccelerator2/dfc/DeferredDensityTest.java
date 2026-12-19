package dev.denismasterherobrine.generatoraccelerator2.dfc;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.Test;

/**
 * Cells without solid blocks that the aquifer keeps fluid in (oceans, flooded caves): asking the aquifer without their densities
 * first, and filling the densities only when a pressure term reads them, leaves every chunk as filling them at once does, and as
 * vanilla's fill: sections as stored, counts, heightmaps, post-processing marks.
 */
public class DeferredDensityTest {
    /** Land, coasts and open ocean. */
    private static final int[][] CHUNKS = { { 0, 0 }, { 1, 0 }, { 17, -5 }, { -300, 412 }, { 2800, 2800 }, { -41, 9 }, { 123, 456 }, { 640, -1290 },
        { -7, -7 }, { 5000, -3 }, { 33, 34 }, { -1024, 77 }, { 300, 300 }, { -90, -2000 }, { 12, -640 }, { 7777, 7777 } };

    /** {@code -Dga2.fuzz=full} runs every preset, seed and chunk. The default is a sample that takes a few seconds. */
    private static final boolean FULL = "full".equals(System.getProperty("ga2.fuzz"));

    @Test
    void deferredDensitiesLeaveTheFillAsIs() {
        long deferred = FastFill.CELLS_DEFERRED.sum();
        long filled = FastFill.CELLS_DEFERRED_FILLED.sum();
        int compared = 0;
        boolean was = FastFill.DEFER_DENSITY;
        try {
            for (TerrainHarness.Preset preset : FULL ? TerrainHarness.Preset.values() : new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD }) {
                for (long seed : FULL ? new long[] { 1234567L, -42L, 99L } : new long[] { 1234567L }) {
                    TerrainHarness.World off = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World on = new TerrainHarness.World(preset, seed);
                    for (int i = 0; i < (FULL ? CHUNKS.length : 10); i++) {
                        int[] c = CHUNKS[i];
                        String where = preset + " seed " + seed + " chunk " + c[0] + "," + c[1];
                        FastFill.DEFER_DENSITY = false;
                        ProtoChunk without = off.noise(c[0], c[1]);
                        FastFill.DEFER_DENSITY = true;
                        NoiseCellBoundsTest.sameChunk(without, on.noise(c[0], c[1]), where);
                        if (i % 4 == 0) {
                            ProtoChunk vanilla;
                            try {
                                FastFill.ENABLED = false;
                                vanilla = off.noise(c[0] + 5, c[1] + 11);
                            } finally {
                                FastFill.ENABLED = true;
                            }
                            NoiseCellBoundsTest.sameChunk(vanilla, on.noise(c[0] + 5, c[1] + 11), where + " (+5,+11 against vanilla)");
                        }
                        compared++;
                    }
                }
            }
        } finally {
            FastFill.DEFER_DENSITY = was;
        }
        deferred = FastFill.CELLS_DEFERRED.sum() - deferred;
        filled = FastFill.CELLS_DEFERRED_FILLED.sum() - filled;
        assertTrue(deferred > 0, "no cell was asked without its densities");
        System.out.println("DeferredDensityTest: " + compared + " chunks identical; " + deferred + " cells asked without their densities, " + filled
            + " filled after all (" + (100 * filled / deferred) + "%)");
    }
}
