package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import java.util.Random;
import net.minecraft.util.LinearCongruentialGenerator;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.SimplexNoiseAccessor;
import org.junit.jupiter.api.Test;

/** Independent JDK/vanilla references for rounding, wrapping hash and exact simplex arithmetic. */
class SurfaceMathTest {
    /** Half-way ties, saturating conversion, subnormals and random finite inputs preserve every long result. */
    @Test void round_exceptionalAndRandomValues_matchesJdk() {
        double[] values = {Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.MIN_VALUE, -Double.MIN_VALUE,
            0, -0.0, 0.5, -0.5, 1.5, -1.5, Math.nextDown(0.5), Math.nextUp(-0.5), Long.MIN_VALUE, Long.MAX_VALUE};
        for (double v : values) assertEquals(Math.round(v), SurfaceBuildKernel.round(v), "value=" + v);
        Random random = new Random(7421);
        for (int i = 0; i < 10000; i++) {
            double value = Double.longBitsToDouble(random.nextLong());
            assertEquals(Math.round(value), SurfaceBuildKernel.round(value));
            long a = random.nextLong(), b = random.nextLong();
            assertEquals(LinearCongruentialGenerator.next(a, b), SurfaceBuildKernel.lcg(a, b));
        }
    }

    /** The integer pick of the zoom's quart agrees with vanilla's fp64 distances, ties included, at random seeds and blocks. */
    @Test void nearest_randomSeedsAndBlocks_matchesFp64Zoom() {
        Random random = new Random(90210);
        for (int s = 0; s < 64; s++) {
            long zs = random.nextLong();
            for (int n = 0; n < 40000; n++) {
                int i = random.nextInt(60_000_000) - 30_000_000, j = random.nextInt(4096) - 2048, k = random.nextInt(60_000_000) - 30_000_000;
                if (n % 4 == 0) { i = random.nextInt(64) - 32; k = random.nextInt(64) - 32; }
                assertEquals(SurfaceBuildKernel.zoomTie(zs, i, j, k), SurfaceBuildKernel.nearest(zs, i, j, k),
                    "seed " + zs + " at " + i + "," + j + "," + k);
            }
        }
    }

    /** Exact operation order is required: compare raw double bits, including signed zero. */
    @Test void simplex_negativeAndBorderCoordinates_matchesVanillaBits() {
        SimplexNoise simplex = new SimplexNoise(new LegacyRandomSource(4783992));
        int[] permutation = ((SimplexNoiseAccessor) simplex).ga2$p();
        Random random = new Random(72819);
        for (int i = 0; i < 3000; i++) {
            double x = i % 2 == 0 ? i - 1500 : random.nextDouble() * 60000000 - 30000000;
            double z = i % 3 == 0 ? 0.0 : random.nextDouble() * 60000000 - 30000000;
            assertEquals(Double.doubleToRawLongBits(simplex.getValue(x, z)),
                Double.doubleToRawLongBits(SurfaceBuildKernel.simplexValue(permutation, 0, x, z)), "x=" + x + " z=" + z);
        }
    }
}
