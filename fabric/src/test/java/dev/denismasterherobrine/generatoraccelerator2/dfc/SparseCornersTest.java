package dev.denismasterherobrine.generatoraccelerator2.dfc;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.SkyBounds;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.SparseCorners;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ChunkBinding;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.Test;

/**
 * The noise fill with gated roots computed only where their gate can open ({@link SparseCorners}) leaves every chunk as the fill
 * that computes them everywhere, and as vanilla's fill: sections as stored, counts, heightmaps, post-processing. Each way fills its
 * chunks in a world of its own, so the border columns neighbours share hold only that way's corners. A third world alternates the
 * two ways, so a chunk takes columns its neighbour computed the other way and completes them.
 */
public class SparseCornersTest {
    /** Neighbours in both directions, far places, and a 3x3 block so that every border column is shared. */
    private static final int[][] CHUNKS = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 1, 1 }, { 2, 0 }, { 2, 1 }, { 0, 2 }, { 1, 2 }, { 2, 2 }, { 17, -5 }, { 18, -5 },
        { -300, 412 }, { -299, 412 }, { -300, 413 }, { 2800, 2800 }, { -41, 9 }, { 123, 456 }, { 124, 456 }, { 640, -1290 }, { 641, -1290 }, { 640, -1289 } };

    /** {@code -Dga2.fuzz=full} runs every preset, seed and chunk. The default is a sample that takes a few seconds. */
    private static final boolean FULL = "full".equals(System.getProperty("ga2.fuzz"));

    @Test
    void sparseCornersLeaveTheFillAsIs() {
        long computed = ChunkBinding.SPARSE_COMPUTED.sum();
        long left = ChunkBinding.SPARSE_LEFT_OUT.sum();
        long plans = ChunkBinding.SPARSE_PLANS.sum();
        int compared = 0;
        boolean was = ChunkBinding.SPARSE;
        boolean sky = SkyBounds.ENABLED;
        try {
            // the sample: the overworld's block of nine neighbours and three far chunks
            for (TerrainHarness.Preset preset : FULL ? TerrainHarness.Preset.values() : new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD }) {
                for (long seed : FULL ? new long[] { 1234567L, -42L } : new long[] { 1234567L }) {
                    TerrainHarness.World off = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World on = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World mixed = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World noSky = new TerrainHarness.World(preset, seed);
                    for (int i = 0; i < (FULL ? CHUNKS.length : 12); i++) {
                        int[] c = CHUNKS[i];
                        String where = preset + " seed " + seed + " chunk " + c[0] + "," + c[1];
                        ChunkBinding.SPARSE = false;
                        ProtoChunk without = off.noise(c[0], c[1]);
                        ChunkBinding.SPARSE = true;
                        NoiseCellBoundsTest.sameChunk(without, on.noise(c[0], c[1]), where);
                        ChunkBinding.SPARSE = i % 2 == 0;
                        NoiseCellBoundsTest.sameChunk(without, mixed.noise(c[0], c[1]), where + " (alternating)");
                        // without the sky plan every column is computed to the top
                        ChunkBinding.SPARSE = true;
                        SkyBounds.ENABLED = false;
                        try {
                            NoiseCellBoundsTest.sameChunk(without, noSky.noise(c[0], c[1]), where + " (no sky plan)");
                        } finally {
                            SkyBounds.ENABLED = sky;
                        }
                        if (i % 4 == 0) {
                            ProtoChunk vanilla;
                            try {
                                FastFill.ENABLED = false;
                                vanilla = off.noise(c[0] + 7, c[1] - 3);
                            } finally {
                                FastFill.ENABLED = true;
                            }
                            ChunkBinding.SPARSE = true;
                            NoiseCellBoundsTest.sameChunk(vanilla, on.noise(c[0] + 7, c[1] - 3), where + " (+7,-3 against vanilla)");
                        }
                        compared++;
                    }
                }
            }
        } finally {
            ChunkBinding.SPARSE = was;
            SkyBounds.ENABLED = sky;
        }
        computed = ChunkBinding.SPARSE_COMPUTED.sum() - computed;
        left = ChunkBinding.SPARSE_LEFT_OUT.sum() - left;
        plans = ChunkBinding.SPARSE_PLANS.sum() - plans;
        assertTrue(plans > 0, "chunks were planned");
        assertTrue(left > 0, "gated corners were left out");
        assertTrue(computed > 0, "gated corners were computed");
        System.out.println("SparseCornersTest: " + compared + " chunks identical; " + plans + " plans, " + computed + " gated corner values computed, "
            + left + " left out (" + (100 * left / Math.max(1, left + computed)) + "%)");
    }
}
