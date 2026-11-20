package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RngKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;

/** Exact interpolation, positional RNG and library-to-generated callback regression tests. */
class BlockKernelTest {
    /** Compares both interpolation orders at fractions that produce distinct roundings, including signed zeros and nonfinite inputs. */
    @Test
    void interpolation_differentContextOrders_matchesIndependentNestedLerps() {
        double[] corners = {0x1.123456789abcdp30, -0x1.abc123456789ap-11, 0x1.123456789abcdp-25,
            -0x1.9876543210abcp29, 0.0, -0.0, Double.POSITIVE_INFINITY, Double.NaN};
        for (int vein = 0; vein < 2; vein++) for (int end = 0; end < 2; end++) {
            double[] data = corners.clone(); if (end == 0) { data[6] = 1.0; data[7] = -1.0; }
            double x = 0.25, y = 0.625, z = 0.75;
            double expected = vein == 0
                ? Mth.lerp(z, Mth.lerp(y, Mth.lerp(x, data[0], data[4]), Mth.lerp(x, data[1], data[5])),
                    Mth.lerp(y, Mth.lerp(x, data[2], data[6]), Mth.lerp(x, data[3], data[7])))
                : Mth.lerp(z, Mth.lerp(x, Mth.lerp(y, data[0], data[1]), Mth.lerp(y, data[4], data[5])),
                    Mth.lerp(x, Mth.lerp(y, data[2], data[3]), Mth.lerp(y, data[6], data[7])));
            assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(BlockKernel.interpolate(data, 0, 4, 2, x, y, z, vein)));
        }
    }

    /** Positional hashing includes int/long overflow, arithmetic hash shift and the forbidden zero-state replacement. */
    @Test
    void rng_extremeCoordinatesAndZeroSeed_matchesVanillaDraws() {
        int[][] points = {{0, 0, 0}, {-30000000, -64, 30000000}, {Integer.MIN_VALUE, Integer.MAX_VALUE, -1}, {13, -37, -19}};
        for (int[] xyz : points) for (long seed : new long[]{0L, -1L, Long.MIN_VALUE}) {
            long low = seed == 0 ? Mth.getSeed(xyz[0], xyz[1], xyz[2]) : seed;
            var vanilla = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(low, seed).at(xyz[0], xyz[1], xyz[2]);
            long[] state = new long[2]; RngKernel.at(state, low, seed, xyz[0], xyz[1], xyz[2]);
            for (int i = 0; i < 20; i++) {
                assertEquals(vanilla.nextLong(), RngKernel.next(state));
                assertEquals(Float.floatToRawIntBits(vanilla.nextFloat()), Float.floatToRawIntBits(RngKernel.nextFloat(state)));
            }
        }
    }

    /**
     * Checks a complete bound kernel against independently filled producer planes, with no hidden interpolation-child evaluation.
     * @param perChunk whether input corners use per-listed-chunk planes
     * @param override whether to select the independent override-mask fixture
     * @param reached whether its lazy branch evaluates the beardifier
     */
    @ParameterizedTest
    @CsvSource({"false,false,false", "true,false,false", "true,true,false", "true,true,true"})
    void block_boundLibraryAndGeneratedCallbacks_preservesCornerPlanesAndOutputTails(boolean perChunk, boolean override, boolean reached) {
        var data = override ? BlockFixture.createOverride(reached) : BlockFixture.create(perChunk);
        var input = GpuJavaEmitter.lowerBlock(data.plan(), List.of(), List.of(), true);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            byte[] output = new byte[data.expected().length + 3]; Arrays.fill(output, (byte) 99);
            double[] density = new double[BlockFixture.SIDE * BlockFixture.SIDE * 256 * BlockFixture.HEIGHT + 3]; Arrays.fill(density, 999);
            var run = Interpreter.run(module, NdRange.of1D(output.length),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), data.corners(), data.hoist(),
                output, density, data.listed(), new int[1], data.pieces(), new int[1], data.index(), data.kernel(), data.enhanced(), new int[1],
                BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ, BlockFixture.BX, BlockFixture.BZ,
                BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, new int[1], new int[2], 0);
            assertTrue(run.isOk(), run.diagnostics().toString());
            BlockFixture.verify(data, output, density);
        }
        var compiled = GpuJavaEmitter.compileBlock(data.plan(), List.of(), List.of(), JavaToGpuCompilerTest.TARGET, true);
        assertEquals(49, compiled.program().kernel("block").params().size());
    }

    /**
     * Checks sparse work mapping for empty/partial/full lists and the legacy min(count,capacity) overflow policy.
     * @param active reported uncertain cell count
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 3, 64, 70})
    void recheck_sparseCells_matchesOnlySelectedBlocksBeforeAndAfterOptimization(int active) {
        var data = BlockFixture.create(true);
        var input = GpuJavaEmitter.lowerBlock(data.plan(), List.of(), List.of(), false, true);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        int[] cells = BlockFixture.recheckCells();
        for (var module : List.of(jit.module(), optimized.module())) {
            byte[] output = new byte[data.expected().length + 3]; Arrays.fill(output, (byte) 99);
            var run = Interpreter.run(module, NdRange.of1D(cells.length * BlockFixture.CW * BlockFixture.CW * BlockFixture.CH + 3),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), data.corners(), data.hoist(),
                output, new double[1], data.listed(), new int[1], new int[1], new int[1], new int[16], new float[1], new int[1], new int[1],
                BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ, BlockFixture.BX, BlockFixture.BZ,
                BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, cells, new int[]{active, 0}, cells.length);
            assertTrue(run.isOk(), run.diagnostics().toString());
            BlockFixture.verifySparse(data, output, cells, active);
        }
    }
}
