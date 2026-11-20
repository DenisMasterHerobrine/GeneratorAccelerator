package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedNoiseKernel;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Numeric containment and bit-exact CPU/IR checks for the primitive certified library. */
public class CertifiedKernelTest {
    /** Checks individual compensated operations and stateful lattice outputs before testing complete octaves. */
    @Test
    void components_compiledPrivateStateAndFloatBits_matchJvm() {
        var fixture = DensityFixture.create();
        var noise = GpuNoiseTables.pack(List.of(fixture.spec())); var tables = new GpuCertifiedTables(noise);
        String owner = Probes.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(Probes.class.getClassLoader()), Map.of(), List.of(AsmJit.Entry.of(owner, "components", "([I[F[B[J[I)V")));
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        long[] expected = new long[14], actual = new long[14]; int[] ef = new int[12], af = new int[12];
        Probes.components(fixture.xyz(), tables.values, noise.permutations(), expected, ef);
        for (var module : List.of(jit.module(), optimized.module())) {
            var run = Interpreter.run(module, NdRange.of1D(1), fixture.xyz(), tables.values, noise.permutations(), actual, af);
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int i = 0; i < 14; i++) assertEquals(expected[i], actual[i], "component=" + i + " expected=" + hi(expected[i]) + "," + lo(expected[i]) + " actual=" + hi(actual[i]) + "," + lo(actual[i]));
            assertArrayEquals(ef, af);
        }
    }
    /**
     * Preserves int endpoints and tests rounding/error algebra against independent binary64 arithmetic.
     * Exact integer/bit comparisons deliberately use no FP epsilon: the migration must retain the binary32 evaluation.
     */
    @Test
    void pairs_compensatedCoordinatesAndArithmetic_encloseIndependentDoubles() {
        for (int i : new int[]{Integer.MIN_VALUE, -30000000, -16777217, -1, 0, 16777217, 30000000, Integer.MAX_VALUE}) {
            long split = ffInt(i);
            assertEquals((long) i, (long) ((double) hi(split) + (double) lo(split)));
        }
        Random random = new Random(937L);
        for (int i = 0; i < 10000; i++) {
            double a = random.nextDouble() * 2000 - 1000, b = random.nextDouble() * 2000 - 1000;
            long x = rounded(a), y = rounded(b);
            for (int op = 0; op < 3; op++) {
                long result = op == 0 ? add(x, y) : op == 1 ? subtract(x, y) : multiply(x, y);
                double exact = op == 0 ? a + b : op == 1 ? a - b : a * b;
                assertTrue(Math.abs((double) hi(result) - exact) <= (double) safe(lo(result)));
            }
        }
        for (double v : new double[]{0.0, -0.0, Double.MIN_VALUE, -Double.MIN_VALUE, 0.1, -0.1, Float.MIN_NORMAL, Float.MAX_VALUE}) {
            long result = rounded(v);
            assertEquals(Float.floatToRawIntBits((float) v), Float.floatToRawIntBits(hi(result)));
            assertTrue((double) lo(result) >= Math.abs(v - (double) (float) v));
        }
    }

    /**
     * Checks compiled raw/optimized noise with negative coordinates and 2^24/wrap boundaries against vanilla.
     * @param blended whether to evaluate forty-octave BlendedNoise
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void noise_rawAndOptimizedIr_encloseVanillaAndPreserveBinary32Evaluation(boolean blended) {
        var fixture = DensityFixture.create();
        var bs = BlendedSpec.of(new BlendedNoise(new XoroshiroRandomSource(43), 0.25, 0.125, 80.0, 160.0, 8.0));
        var noise = GpuNoiseTables.pack(List.of(fixture.spec()), List.of(bs));
        var tables = new GpuCertifiedTables(noise);
        var spec = noise.specs().getFirst();
        String owner = Probes.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(Probes.class.getClassLoader()), Map.of(), List.of(AsmJit.Entry.of(owner, "noise", "([I[B[F[J[IIIIIFI)V")));
        var jit = AsmJit.compile(unit, AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        int count = 12;
        for (var module : List.of(jit.module(), optimized.module())) {
            long[] output = new long[count + 3]; int[] flags = new int[count + 3];
            var run = Interpreter.run(module, NdRange.of1D(count + 3), fixture.xyz(), noise.permutations(), tables.values, output, flags,
                count, blended ? 1 : 0, tables.blendedBase, spec.firstCount(), (float) spec.valueFactor(), spec.octaveCount());
            assertTrue(run.isOk(), run.diagnostics().toString());
            long[] host = new long[count]; int[] hostFlags = new int[count];
            for (int i = 0; i < count; i++) {
                int x = fixture.xyz()[3 * i], y = fixture.xyz()[3 * i + 1], z = fixture.xyz()[3 * i + 2]; int[] context = new int[12];
                host[i] = blended ? CertifiedNoiseKernel.blended(noise.permutations(), tables.values, tables.blendedBase, x, y, z, context)
                    : CertifiedNoiseKernel.normal(noise.permutations(), tables.values, 0, 0, spec.firstCount(), spec.octaveCount(), (float) spec.valueFactor(),
                        coordinate(x, 0.1), coordinate(y, 0.2), coordinate(z, 0.1), 0, 0, 0, context);
                hostFlags[i] = context[5];
                assertEquals(host[i], output[i], "point=" + i + " xyz=" + x + "," + y + "," + z + " flags=" + flags[i]); assertEquals(hostFlags[i], flags[i]);
                double expected = blended ? bs.compute(x, y, z) : fixture.spec().getValue(x * 0.1, y * 0.2, z * 0.1);
                if (flags[i] == 0) assertTrue(Math.abs(expected - (double) hi(output[i])) <= (double) safe(lo(output[i])), "sample=" + i);
            }
            for (int i = count; i < output.length; i++) { assertEquals(0L, output[i]); assertEquals(0, flags[i]); }
        }
        assertNotNull(JavaToGpuCompiler.compile(unit, JavaToGpuCompilerTest.TARGET));
    }

    /** Device entry probes, separated from JUnit/game bytecode by ClassSource reachability. */
    public static final class Probes {
        /**
     * @param xyz source coordinates
     * @param records octave floats
     * @param output compensated components
     * @param flags output lattice state
     */
        @Kernel
        public static void components(int[] xyz, float[] records, byte[] permutations, long[] output, int[] flags) {
            long a = ffInt(xyz[1]); output[0] = a;
            long b = coordinate(xyz[1], 0.2); output[1] = b;
            long c = ffMultiply(b, records[2]); output[2] = c;
            long d = ffAdd(c, pair(records[5], records[6])); output[3] = d;
            int[] context = new int[12]; output[4] = CertifiedNoiseKernel.lattice(b, records[2], records[5], records[6], 0, 8, context);
            for (int i = 0; i < 12; i++) flags[i] = context[i];
            output[5] = CertifiedNoiseKernel.smooth(hi(output[4]), rnd(hi(output[4])));
            output[6] = ffMultiplyConstant(b, (float) 1.0181268882175227, (float) (1.0181268882175227 - (double) (float) 1.0181268882175227));
            output[7] = ffDivideConstant(b, 80.0f, 0.0f);
            output[8] = CertifiedNoiseKernel.corners(permutations, 0, 13, -19, 37, 0.1f, 0.2f, 0.3f, 0.2f, 0, 0, 0, 0);
            long fx = CertifiedNoiseKernel.lattice(coordinate(xyz[0], 0.1), records[2], records[3], records[4], 0, 6, context); int ix = context[6];
            long fy = CertifiedNoiseKernel.lattice(coordinate(xyz[1], 0.2), records[2], records[5], records[6], 0, 8, context); int iy = context[8];
            long fz = CertifiedNoiseKernel.lattice(coordinate(xyz[2], 0.1), records[2], records[7], records[8], 0, 10, context); int iz = context[10];
            output[9] = pair((float) ix, hi(fx)); output[10] = pair((float) iy, hi(fy)); output[11] = pair((float) iz, hi(fz));
            output[12] = CertifiedNoiseKernel.bank(permutations, records, 0, 0, 2, coordinate(xyz[0], 0.1), coordinate(xyz[1], 0.2), coordinate(xyz[2], 0.1), 0, context);
            output[13] = CertifiedNoiseKernel.normal(permutations, records, 0, 0, 2, 4, 1.0f, coordinate(xyz[0], 0.1), coordinate(xyz[1], 0.2), coordinate(xyz[2], 0.1), 0, 0, 0, context);
        }
        /**
         * Writes one packed noise/error pair and uncertainty mask per input point.
         * @param xyz packed block coordinates
         * @param permutations expanded permutations
         * @param records certified float noise tables
         * @param output packed result
         * @param flags uncertainty output
         * @param n active point count
         * @param blended zero for NormalNoise, one for BlendedNoise
         * @param base blended float record offset
         * @param first first-bank octave count
         * @param normalization NormalNoise normalization
         * @param total total live octave count
         */
        @Kernel
        public static void noise(int[] xyz, byte[] permutations, float[] records, long[] output, int[] flags,
                                  int n, int blended, int base, int first, float normalization, int total) {
            int g = Gpu.getGlobalId(0); if (g >= n) return;
            int x = xyz[g * 3], y = xyz[g * 3 + 1], z = xyz[g * 3 + 2]; int[] context = new int[12];
            if (blended != 0) {
                output[g] = CertifiedNoiseKernel.blended(permutations, records, base, x, y, z, context);
                flags[g] = context[5]; return;
            }
            output[g] = CertifiedNoiseKernel.normal(permutations, records, 0, 0, first, total, normalization,
                coordinate(x, 0.1), coordinate(y, 0.2), coordinate(z, 0.1), 0, 0, 0, context);
            flags[g] = context[5];
        }
    }
}
