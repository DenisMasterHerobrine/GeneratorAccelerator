package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;
import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import java.util.Arrays;
import java.util.List;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import org.junit.jupiter.api.Test;
import net.minecraft.world.level.levelgen.DensityFunction;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Generated corner graphs must enclose independent FP64 DFC evaluations before and after optimization. */
class CertifiedCornerTest {
    /**
     * Embedded arithmetic operands must obey the same finite-constant contract as standalone constants.
     * @param argument nonfinite folded add/multiply operand
     */
    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY})
    void foldedNonfiniteOperand_rejectsDuringPreparation(double argument) {
        for (boolean multiply : new boolean[]{false, true}) {
            Node root = new Node.MulOrAdd(multiply, new Node.YGradient(-16, 16, -1, 1), argument, Double.NaN, Double.NaN);
            var plan = new GpuGraphPlan(List.of(), List.of(), List.of(root), 4, 8, -16);
            var failure = assertThrows(IllegalArgumentException.class,
                () -> GpuCertifiedEmitter.lower(plan, List.of(), List.of(), false));
            assertEquals("Nonfinite certified constant", failure.getMessage());
        }
    }

    /** Exact split noise coordinates still need their integer helpers when the surrounding double expression is hoisted. */
    @Test void hoistedShiftedIntegerCoordinate_collectsDirectNoiseDependencies() {
        var spec = DensityFixture.create().spec();
        Node base = new Node.IntToDouble(new INode.IntCoord(0));
        Node shifted = new Node.StaticCall("$op", "dadd", "(DD)D", List.of(base, new Node.Const(0.25)));
        Node coordinate = new Node.IntToDouble(new INode.DoubleToInt(shifted));
        Node root = new Node.NoiseAt(0, coordinate, new Node.Const(0), new Node.Const(0), spec.maxValue);
        var plan = new GpuGraphPlan(List.of(), List.of(coordinate), List.of(root), 4, 8, -16);
        var input = GpuCertifiedEmitter.lower(plan, List.of(spec), List.of(), false);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        var oracle = new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(List.of(spec), List.of());
        double expected = oracle.eval(root, new DensityFunction.SinglePointContext(-29999984, -16, 0));
        for (var module : List.of(jit.module(), optimized.module())) {
            float[] values = new float[1], errors = new float[1];
            var run = Interpreter.run(module, NdRange.of1D(1), input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                new double[1], new double[]{1234}, values, errors, -7499996, 0, 1, 1, -29999984, 0, 1, 1, 1, 1, 0,
                new int[1], new int[1], new int[1], new int[1], new float[1], new int[1]);
            assertTrue(run.isOk(), run.diagnostics().toString());
            assertTrue(errors[0] >= 0);
            assertTrue(Math.abs(expected - values[0]) <= errors[0], "the certified bound must enclose the independent FP64 evaluation");
        }
    }

    /** Invalid stateful marker contexts, nonfinite constants and unknown calls fail before driver compilation. */
    @Test
    void invalidNodesAndContexts_rejectDuringPreparation() {
        for (Node node : List.of(new Node.Const(Double.NaN), new Node.Const(Double.POSITIVE_INFINITY),
            new Node.StaticCall("unknown/Function", "compute", "()D", List.of()), new Node.Beardifier(null, -1, 1),
            new Node.Marker(Node.MarkerType.INTERPOLATED, new Node.Const(0), null, 0, 0),
            new Node.Marker(Node.MarkerType.CACHE_ALL_IN_CELL, new Node.Const(0), null, 0, 0),
            new Node.Marker(Node.MarkerType.CACHE_2D, new Node.YGradient(-16, 16, -1, 1), null, -1, 1))) {
            var plan = new GpuGraphPlan(List.of(), List.of(), List.of(node), 4, 8, -16);
            assertThrows(IllegalArgumentException.class, () -> GpuCertifiedEmitter.lower(plan, List.of(), List.of(), false));
        }
    }
    /**
     * @param perChunk whether to use shuffled listed-chunk planes
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void corners_noiseSplineAndLazyGraph_encloseIndependentDfc(boolean perChunk) {
        var fixture = DensityFixture.create(); var roots = List.copyOf(fixture.roots().values());
        var plan = new GpuGraphPlan(List.of(), List.of(), roots, 4, 8, -16);
        var input = GpuCertifiedEmitter.lower(plan, List.of(fixture.spec()), List.of(), perChunk);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        int width = 5, ncy = 3, samples = perChunk ? 2 * 25 * ncy : 9 * 9 * ncy;
        var oracle = new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(List.of(fixture.spec()), List.of());
        for (var module : List.of(jit.module(), optimized.module())) {
            float[] values = new float[samples * roots.size() + 3], errors = new float[values.length]; Arrays.fill(values, 999); Arrays.fill(errors, 999);
            var run = Interpreter.run(module, NdRange.of1D(samples + 3), input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                new double[1], new double[1], values, errors, -8, -12, 9, 9, -32, -48, 9, 9, ncy, 2, 2,
                new int[]{3, 0}, new int[1], new int[1], new int[16], new float[1], new int[1]);
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int g = 0; g < samples; g++) {
                int li = g / (25 * ncy), col = perChunk ? g % (25 * ncy) / ncy : g / ncy, cy = g % ncy;
                int b = li == 0 ? 3 : 0;
                int x = perChunk ? -32 + b / 2 * 16 + col / width * 4 : -32 + col / 9 * 4;
                int z = perChunk ? -48 + b % 2 * 16 + col % width * 4 : -48 + col % 9 * 4;
                for (int root = 0; root < roots.size(); root++) {
                    int at = perChunk ? ((li * roots.size() + root) * 25 + col) * ncy + cy : root * samples + g;
                    double expected = oracle.eval(roots.get(root), new DensityFunction.SinglePointContext(x, -16 + cy * 8, z));
                    assertTrue(errors[at] >= 0, "Unexpected uncertainty " + errors[at]);
                    assertTrue(Math.abs((double) values[at] - expected) <= (double) errors[at], "root=" + root + " sample=" + g + " error=" + errors[at] + " delta=" + Math.abs(values[at] - expected));
                }
            }
            for (int i = samples * roots.size(); i < values.length; i++) { assertEquals(Float.floatToRawIntBits(999), Float.floatToRawIntBits(values[i])); assertEquals(Float.floatToRawIntBits(999), Float.floatToRawIntBits(errors[i])); }
        }
        assertEquals(37, GpuCertifiedEmitter.compile(plan, List.of(fixture.spec()), List.of(), JavaToGpuCompilerTest.TARGET, perChunk).program().kernel("corner").params().size());
    }
}
