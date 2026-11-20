package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ClimateTreeKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ClimateKernel;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Raw/optimized climate output contracts and independent tree/quantization arithmetic checks. */
class ClimateKernelTest {
    /** @param options region/targets/hand policy bits */
    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void climateAndBiome_rawAndOptimized_matchIndependentTargetsAndForest(int options) {
        var data = ClimateFixture.create(options); var expected = ClimateFixture.expected(data, -32);
        var input = GpuJavaEmitter.lowerClimate(data.plan(), data.specs(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null)); assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null)); assertTrue(optimized.ok(), optimized.failures().toString());
        for (int pass = 0; pass < 2; pass++) {
            var module = pass == 0 ? jit.module() : optimized.module();
            int columnFn = jit.kernels().get(0).function(), biomeFn = jit.kernels().get(1).function();
            if (pass != 0) { columnFn = optimized.newIndexOf(columnFn); biomeFn = optimized.newIndexOf(biomeFn); }
            double[] columns = new double[expected.columns().length]; Arrays.fill(columns, 999);
            int[] count = {73, 987, 987};
            var columnRun = Interpreter.run(module, columnFn, NdRange.of1D(67), Interpreter.Options.DEFAULT, new Object[]{input.noiseTables().permutations(), input.noiseTables().octaves(),
                input.splineTable(), data.flat(), columns, count, -8, -8, 9, 9, -2, -2, 2, 4});
            assertTrue(columnRun.isOk(), columnRun.diagnostics().toString()); assertArrayEquals(new int[]{0, 987, 987}, count);
            for (int i = 0; i < columns.length; i++) assertEquals(Double.doubleToRawLongBits(expected.columns()[i]), Double.doubleToRawLongBits(columns[i]), "column " + i);
            int[] output = filled(expected.biomes().length), fallbacks = filled(expected.fallbacks().length), targets = filled(expected.targets().length), hand = filled(expected.hand().length);
            int capacity = 3; long[] ties = new long[capacity * 7 + 3]; Arrays.fill(ties, 999);
            var run = Interpreter.run(module, biomeFn, NdRange.of1D(ClimateFixture.QUARTS + 3), Interpreter.Options.DEFAULT, new Object[]{input.noiseTables().permutations(), input.noiseTables().octaves(),
                input.splineTable(), data.flat(), columns, data.bounds(), data.offsets(), data.first(), data.counts(), data.keys(), data.roots(), data.defer(), data.regions(),
                output, fallbacks, targets, hand, ties, count, -8, -8, 9, 9, -2, -2, 2, 4, data.roots().length, capacity});
            assertTrue(run.isOk(), run.diagnostics().toString()); assertArrayEquals(expected.biomes(), output); assertArrayEquals(expected.fallbacks(), fallbacks);
            assertArrayEquals(expected.targets(), targets); assertArrayEquals(expected.hand(), hand); assertEquals(987, count[1]); assertEquals(987, count[2]);
            ClimateFixture.verifyTies(expected, ties, count[0], capacity); assertTrue(count[0] > capacity);
        }
    }

    /** @param count element count @return sentinel-filled independent buffer */
    private static int[] filled(int count) { int[] values = new int[count]; Arrays.fill(values, 999); return values; }

    /** Parameter distance retains vanilla inverted-range and long-overflow behavior; quantization retains float rounding. */
    @Test
    void distancesAndQuantization_extremeValues_matchVanilla() {
        long[] values = {Long.MIN_VALUE, Long.MIN_VALUE + 1, -1000, -1, 0, 1, 1000, Long.MAX_VALUE};
        for (long low : values) for (long high : values) for (long query : values) {
            long expected = new net.minecraft.world.level.biome.Climate.Parameter(low, high).distance(query);
            assertEquals(expected, ClimateTreeKernel.parameterDistance(low, high, query));
        }
        for (double v : new double[]{-0.0, 0.0, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Float.MIN_VALUE, -0.10005, 0.10005, 16777217, 29999999}) {
            assertEquals(net.minecraft.world.level.biome.Climate.quantizeCoord((float) v), ClimateKernel.quantize(v));
        }
        assertEquals(Integer.MIN_VALUE, ClimateKernel.target(-2147483648L)); assertEquals(-2147483647, ClimateKernel.target(-2147483647L));
        assertEquals(Integer.MAX_VALUE, ClimateKernel.target(Integer.MAX_VALUE)); assertEquals(Integer.MIN_VALUE, ClimateKernel.target(2147483648L));
        var random = new Random(88); long[] bounds = new long[12], offsets = new long[1], query = new long[6];
        for (int trial = 0; trial < 1000; trial++) {
            long expected = offsets[0] = random.nextLong();
            for (int d = 0; d < 6; d++) { bounds[d * 2] = random.nextLong(); bounds[d * 2 + 1] = random.nextLong(); query[d] = random.nextLong();
                long t = new net.minecraft.world.level.biome.Climate.Parameter(bounds[d * 2], bounds[d * 2 + 1]).distance(query[d]); expected += t * t; }
            assertEquals(expected, ClimateTreeKernel.distance(bounds, offsets, 0, query));
        }
    }
}
