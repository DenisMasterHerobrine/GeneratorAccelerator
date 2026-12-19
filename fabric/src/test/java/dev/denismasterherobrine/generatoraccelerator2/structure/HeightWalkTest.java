package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.Random;
import net.minecraft.world.level.levelgen.Heightmap;
import org.junit.jupiter.api.Test;

/**
 * Column heights walked with only the noise they read ({@link HeightWalk}) against vanilla's whole columns, for every heightmap, on all
 * presets. Columns lie far apart, so plains, peaks, oceans, rivers and caves open to the sky all occur.
 */
public class HeightWalkTest {
    private static int height(TerrainHarness.World world, int x, int z, Heightmap.Types type, boolean walk) {
        HeightWalk.ENABLED = walk;
        // an empty table, so that every height is computed
        HeightProbes.ENABLED = walk;
        try {
            return world.generator.getBaseHeight(x, z, type, world.heights, world.randomState);
        } finally {
            HeightWalk.ENABLED = true;
            HeightProbes.ENABLED = true;
        }
    }

    @Test
    void sameHeightsAsWholeColumns() {
        Heightmap.Types[] types = Heightmap.Types.values();
        for (TerrainHarness.Preset preset : TerrainHarness.Preset.values()) {
            TerrainHarness.World world = TerrainHarness.world(preset, 777L);
            Random random = new Random(preset.ordinal() * 31L + 5);
            long walks = HeightWalk.WALKS.sum();
            long parts = HeightWalk.IN_PARTS.sum();
            long asked = HeightProbes.REMEMBERED.sum();
            int lowest = Integer.MAX_VALUE;
            int highest = Integer.MIN_VALUE;
            int n = preset == TerrainHarness.Preset.OVERWORLD ? 1500 : 400;
            long fast = 0;
            long slow = 0;
            for (int i = 0; i < n; i++) {
                int range = preset == TerrainHarness.Preset.END && (i & 1) == 0 ? 160 : 300_000;
                int x = random.nextInt(2 * range) - range;
                int z = random.nextInt(2 * range) - range;
                Heightmap.Types type = types[i % types.length];
                long t0 = System.nanoTime();
                int walked = height(world, x, z, type, true);
                long t1 = System.nanoTime();
                int vanilla = height(world, x, z, type, false);
                slow += System.nanoTime() - t1;
                fast += t1 - t0;
                assertEquals(vanilla, walked, preset + " " + type + " at " + x + ", " + z);
                lowest = Math.min(lowest, walked);
                highest = Math.max(highest, walked);
            }
            long remembered = HeightProbes.REMEMBERED.sum() - asked;
            System.out.printf("HeightWalkTest: %s %d columns, heights %d to %d, %.0f us walked, %.0f us whole%n", preset, n, lowest, highest, fast / 1e3 / n, slow / 1e3 / n);
            assertTrue(HeightWalk.WALKS.sum() - walks >= n - remembered, preset + ": columns walked");
            assertTrue(HeightWalk.IN_PARTS.sum() - parts >= n - remembered, preset + ": columns walked in parts " + (HeightWalk.IN_PARTS.sum() - parts) + " of " + n);
        }
    }
}
