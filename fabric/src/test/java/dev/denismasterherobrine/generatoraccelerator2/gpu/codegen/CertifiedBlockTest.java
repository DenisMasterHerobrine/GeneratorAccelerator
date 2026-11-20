package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedBlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel;

/** Certified BLOCK tests against independent FP64 producer planes, before and after optimization. */
class CertifiedBlockTest {
    /** Both interpolation orders must contain independent FP64 nested lerps, including signed zero and subnormal inputs. */
    @Test
    void interpolation_randomWeightsAndCornerMasks_containsFp64() {
        var random = new java.util.Random(91); float[] corners = new float[8], errors = new float[8]; double[] exact = new double[8];
        int[] layout = new int[17]; layout[13] = 8; layout[14] = 4; layout[15] = 2;
        for (int trial = 0; trial < 10000; trial++) {
            for (int i = 0; i < 8; i++) {
                corners[i] = trial == 0 ? (i % 2 == 0 ? -0.0f : Float.MIN_VALUE) : (random.nextFloat() - 0.5f) * 100.0f;
                errors[i] = random.nextFloat() * 0.01f; exact[i] = (double) corners[i] + (random.nextDouble() * 2 - 1) * (double) errors[i];
            }
            float dx = random.nextInt(4) / 4.0f, dy = random.nextInt(8) / 8.0f, dz = random.nextInt(4) / 4.0f;
            for (int vein = 0; vein < 2; vein++) {
                long actual = CertifiedBlockKernel.interpolate(corners, errors, layout, 0, dx, dy, dz, vein);
                double reference = BlockKernel.interpolate(exact, 0, 4, 2, (double) dx, (double) dy, (double) dz, vein);
                assertTrue(Math.abs(reference - (double) CertifiedMathKernel.hi(actual)) <= (double) CertifiedMathKernel.safe(CertifiedMathKernel.lo(actual)), "trial=" + trial);
            }
        }
        Arrays.fill(errors, -1.0f); errors[7] = -256.0f; layout[5] = 4;
        CertifiedBlockKernel.interpolate(corners, errors, layout, 0, 0, 0, 0, 0); assertEquals(4 | 512 | 256, layout[5]);
        assertTrue(CertifiedBlockKernel.close(0.0, 0.0)); assertTrue(CertifiedBlockKernel.close(-0.0, 0.0));
        assertTrue(CertifiedBlockKernel.close(0.125, 0.125)); assertFalse(CertifiedBlockKernel.close(Math.nextUp(0.125) + 1e-8, 0.125));
        assertFalse(CertifiedBlockKernel.close(Double.NaN, 0)); assertFalse(CertifiedBlockKernel.close(1.0, Double.NaN));
    }

    /**
     * @param aquifers whether to exercise raw/optimized nearest-centre and barrier calls */
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void decisions_rawAndOptimizedIr_preserveAllOutputBits(boolean aquifers) {
        var data = CertifiedBlockFixture.create(true, aquifers); var st = data.structures();
        var input = GpuCertifiedEmitter.lowerBlock(data.plan(), data.specs(), List.of(), true, false);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true)); assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null)); assertTrue(optimized.ok(), optimized.failures().toString());
        byte[] reference = null; int[] referenceBits = null, referenceCounts = null;
        for (var module : List.of(jit.module(), optimized.module())) {
            byte[] output = new byte[257]; float[] density = new float[4 * 256 * 32 * 3];
            int[] flags = new int[4 * 16 * 4], list = new int[3], counts = new int[12];
            var run = Interpreter.run(module, NdRange.of1D(output.length), input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                data.flat(), data.corners(), data.errors(), data.hoist(), output, density, data.listed(), CertifiedBlockFixture.cells(data, -32), st.pieces(), st.junctions(),
                st.index(), st.kernel(), st.enhanced(), data.liquids(), flags, list, counts, new int[]{12, 12, 12, 12}, -8, -8, 9, 9, -32, -32, 9, 5, 2, 4, 1L, -1L, 3);
            assertTrue(run.isOk(), run.diagnostics().toString());
            int[] bits = new int[density.length]; for (int i = 0; i < bits.length; i++) bits[i] = Float.floatToRawIntBits(density[i]);
            if (reference == null) { reference = output; referenceBits = bits; referenceCounts = counts; }
            else { assertArrayEquals(reference, output); assertArrayEquals(referenceBits, bits); assertArrayEquals(referenceCounts, counts); }
        }
    }

    /**
     * @param reached whether a selected lazy branch actually evaluates the enhanced beardifier */
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void override_lazyBeardifier_preservesIndependentMask(boolean reached) {
        var data = BlockFixture.createOverride(reached);
        var input = GpuCertifiedEmitter.lowerBlock(data.plan(), List.of(), List.of(), false, false);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true)); assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null)); assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            byte[] output = new byte[data.expected().length];
            var run = Interpreter.run(module, NdRange.of1D(output.length), input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                data.flat(), new float[data.corners().length], new float[data.corners().length], data.hoist(), output, new float[1], data.listed(), new int[1], data.pieces(), new int[1],
                data.index(), data.kernel(), data.enhanced(), new int[1], new int[64], new int[64], new int[12], new int[1],
                BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ, BlockFixture.BX, BlockFixture.BZ,
                BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, 64);
            assertTrue(run.isOk(), run.diagnostics().toString()); assertArrayEquals(data.expected(), output);
        }
    }

    /**
     * @param perChunk whether input planes follow shuffled listed chunks rather than the region grid */
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void block_rawAndOptimizedIr_containIndependentDensityAndListUniqueCells(boolean perChunk) {
        var data = BlockFixture.create(perChunk);
        var input = GpuCertifiedEmitter.lowerBlock(data.plan(), List.of(), List.of(), true, false);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        float[] corners = new float[data.corners().length], errors = new float[corners.length];
        for (int i = 0; i < corners.length; i++) corners[i] = (float) data.corners()[i];
        // One explicit corner reason exercises mask propagation independently of arithmetic errors.
        errors[0] = -256.0f;
        int cellCount = data.listed().length * 16 * 2, capacity = 1;
        for (var module : List.of(jit.module(), optimized.module())) {
            byte[] output = new byte[data.expected().length + 3]; Arrays.fill(output, (byte) 99);
            float[] density = new float[(data.density().length - 3) * 3 + 3]; Arrays.fill(density, 999.0f);
            int[] flags = new int[cellCount + 3], list = { -1, 987, 987 }, counts = new int[15];
            Arrays.fill(flags, cellCount, flags.length, 987); Arrays.fill(counts, 12, counts.length, 987);
            var run = Interpreter.run(module, NdRange.of1D(output.length), input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                data.flat(), corners, errors, data.hoist(), output, density, data.listed(), new int[1], data.pieces(), new int[1], data.index(), data.kernel(), data.enhanced(),
                new int[1], flags, list, counts, new int[1], BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ,
                BlockFixture.BX, BlockFixture.BZ, BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, capacity);
            assertTrue(run.isOk(), run.diagnostics().toString());
            int marked = 0; for (int i = 0; i < cellCount; i++) { assertTrue(flags[i] == 0 || flags[i] == 1); marked += flags[i]; }
            assertEquals(marked, counts[0]); assertTrue(marked > capacity, "Fixture must exercise bounded-list overflow");
            assertTrue(list[0] >= 0 && list[0] < cellCount); assertEquals(987, list[1]); assertEquals(987, list[2]);
            for (int i = cellCount; i < flags.length; i++) assertEquals(987, flags[i]);
            for (int i = 12; i < counts.length; i++) assertEquals(987, counts[i]);
            for (int li = 0; li < data.listed().length; li++) for (int at = 0; at < 256 * BlockFixture.HEIGHT; at++) {
                int di = (data.listed()[li] * 256 * BlockFixture.HEIGHT + at) * 3, reason = Float.floatToRawIntBits(density[di + 2]);
                assertTrue(Math.abs((double) density[di] - data.density()[di / 3]) <= (double) density[di + 1], "density " + di);
                if (reason == 0) assertEquals(data.expected()[li * 256 * BlockFixture.HEIGHT + at], output[li * 256 * BlockFixture.HEIGHT + at]);
            }
            for (int i = data.expected().length; i < output.length; i++) assertEquals(99, output[i]);
            for (int i = density.length - 3; i < density.length; i++) assertEquals(Float.floatToRawIntBits(999.0f), Float.floatToRawIntBits(density[i]));
        }
    }
}
