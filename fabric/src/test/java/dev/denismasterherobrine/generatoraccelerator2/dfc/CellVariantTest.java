package dev.denismasterherobrine.generatoraccelerator2.dfc;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CellVariants;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ChunkBinding;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import net.minecraft.world.level.chunk.ProtoChunk;
import org.junit.jupiter.api.Test;

/**
 * The shorter cell program ({@link CellVariants}) leaves every chunk as the full program does, and as vanilla's fill: sections as
 * stored, counts, heightmaps, post-processing.
 */
public class CellVariantTest {
    private static final int[][] CHUNKS = { { 0, 0 }, { 1, 0 }, { 0, 1 }, { 17, -5 }, { -300, 412 }, { 2800, 2800 }, { -41, 9 }, { 123, 456 }, { 640, -1290 },
        { -7, -7 }, { 5000, -3 }, { 33, 34 } };

    /** {@code -Dga2.fuzz=full} runs every preset, seed and chunk. The default is a sample that takes a few seconds. */
    private static final boolean FULL = "full".equals(System.getProperty("ga2.fuzz"));

    @Test
    void theShorterProgramLeavesTheFillAsIs() {
        long shorter = ChunkBinding.CELLS_SHORTER.sum();
        int compared = 0;
        boolean was = ChunkBinding.CELL_VARIANTS;
        try {
            for (TerrainHarness.Preset preset : FULL ? new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD, TerrainHarness.Preset.AMPLIFIED,
                TerrainHarness.Preset.LARGE_BIOMES } : new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD }) {
                for (long seed : FULL ? new long[] { 1234567L, -42L } : new long[] { 1234567L }) {
                    TerrainHarness.World off = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World on = new TerrainHarness.World(preset, seed);
                    for (int i = 0; i < (FULL ? CHUNKS.length : 8); i++) {
                        int[] c = CHUNKS[i];
                        String where = preset + " seed " + seed + " chunk " + c[0] + "," + c[1];
                        ChunkBinding.CELL_VARIANTS = false;
                        ProtoChunk without = off.noise(c[0], c[1]);
                        ChunkBinding.CELL_VARIANTS = true;
                        NoiseCellBoundsTest.sameChunk(without, on.noise(c[0], c[1]), where);
                        if (i % 4 == 0) {
                            ProtoChunk vanilla;
                            try {
                                FastFill.ENABLED = false;
                                ChunkBinding.CELL_VARIANTS = false;
                                vanilla = off.noise(c[0] + 9, c[1] - 2);
                            } finally {
                                FastFill.ENABLED = true;
                                ChunkBinding.CELL_VARIANTS = true;
                            }
                            NoiseCellBoundsTest.sameChunk(vanilla, on.noise(c[0] + 9, c[1] - 2), where + " (+9,-2 against vanilla)");
                        }
                        compared++;
                    }
                }
            }
        } finally {
            ChunkBinding.CELL_VARIANTS = was;
        }
        shorter = ChunkBinding.CELLS_SHORTER.sum() - shorter;
        assertTrue(shorter > 0, "no cell took the shorter program");
        System.out.println("CellVariantTest: " + compared + " chunks identical; " + shorter + " cells filled by the shorter program");
    }
}
