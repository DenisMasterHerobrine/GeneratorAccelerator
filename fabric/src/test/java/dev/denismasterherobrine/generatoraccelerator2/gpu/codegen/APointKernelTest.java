package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.Interpreter;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RngKernel;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Point-context marker semantics, inclusive surface walks and vanilla bounded positional draws. */
class APointKernelTest {
    /**
     * Checks closed-form status branches and bitwise conflict masks before and after optimization.
     * @param scenario independent aquifer case
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
    void status_closedFormBranchesAndLazyCapture_matchVanillaCentres(int scenario) {
        var data = PointFixture.create(scenario);
        var input = GpuJavaEmitter.lowerPoint(data.plan(), List.of(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (int pass = 0; pass < 2; pass++) {
            var module = pass == 0 ? jit.module() : optimized.module();
            int function = jit.kernels().get(2).function(); if (pass != 0) function = optimized.newIndexOf(function);
            int[] cells = new int[data.cells().length + 3], conflicts = new int[data.conflicts().length + 3];
            Arrays.fill(cells, 999); Arrays.fill(conflicts, data.plan().cache2d == null ? 0 : 999);
            var run = Interpreter.run(module, function, NdRange.of1D(data.conflicts().length + 3), Interpreter.Options.DEFAULT,
                new Object[]{input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(),
                    data.surface(), new int[1], cells, conflicts, PointFixture.CX * 4, PointFixture.CZ * 4, PointFixture.NQ, PointFixture.NQ,
                    PointFixture.CX * 4 - 16, PointFixture.CZ * 4 - 8, PointFixture.SZ, PointFixture.CX, PointFixture.CZ, PointFixture.SIDE,
                    PointFixture.SIDE * PointFixture.SIDE, PointFixture.LOW, PointFixture.HIGH});
            assertTrue(run.isOk(), run.diagnostics().toString());
            assertArrayEquals(data.cells(), Arrays.copyOf(cells, data.cells().length));
            assertArrayEquals(data.conflicts(), Arrays.copyOf(conflicts, data.conflicts().length));
            for (int i = data.cells().length; i < cells.length; i++) assertEquals(999, cells[i]);
            if (data.plan().cache2d != null) for (int i = data.conflicts().length; i < conflicts.length; i++) assertEquals(999, conflicts[i]);
        }
        if (scenario == 4 || scenario == 6 || scenario == 9) assertTrue(Arrays.stream(data.conflicts()).sum() > 0, "Fixture must contain conflicting columns");
    }

    /**
     * Exercises transparent interpolators/cell caches, flat range boundaries and equal WALK aliases.
     * @param scenario transparent markers, Y-dependent flat, equal WALK wrappers, inclusive floor, threshold, NaN or infinity
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6})
    void surface_pointPolicies_matchIndependentWalk(int scenario) {
        Node y = new Node.YGradient(-16, 16, -16, 16);
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, y, null, -16, 16);
        Node root;
        if (scenario == 0) root = new Node.Marker(Node.MarkerType.CACHE_ALL_IN_CELL,
            new Node.Marker(Node.MarkerType.INTERPOLATED, new Node.MulOrAdd(false, y, 16, 0, 32), null, 0, 32), null, 0, 32);
        else if (scenario == 1) root = flat;
        else if (scenario == 2) {
            Node a = new Node.Marker(Node.MarkerType.CACHE_2D, y, null, -16, 16);
            Node b = new Node.Marker(Node.MarkerType.CACHE_2D, y, null, -16, 16);
            Node select = new Node.RangeChoice(y, 16, 17, a, b, -16, 16);
            root = new Node.Ap2(Node.Ap2Type.ADD, select, new Node.MulOrAdd(true, y, -1, -16, 16), -32, 32);
        } else root = switch (scenario) {
            case 3 -> new Node.RangeChoice(y, -16, -15, new Node.Const(1), new Node.Const(0), 0, 1);
            case 4 -> new Node.Const(0.390625);
            case 5 -> new Node.Const(Double.NaN);
            default -> new Node.Const(Double.POSITIVE_INFINITY);
        };
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, List.of(), List.of(), List.of(), new Node.Const(1),
            Map.of("initial_density_without_jaggedness", root), 4, 8, -16, 32, 4);
        emitter.c2dKind = scenario == 2 ? GpuGraphPlan.Cache2d.WALK : null; emitter.surfacePerChunk = scenario == 1;
        var plan = new GpuPointPlan(new GpuGraphPlan(scenario == 1 ? List.of(flat) : List.of(), List.of(), List.of(), 4, 8, -16), emitter);
        var input = GpuJavaEmitter.lowerPoint(plan, List.of(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (int pass = 0; pass < 2; pass++) {
            var module = pass == 0 ? jit.module() : optimized.module();
            for (int entry = 0; entry < 2; entry++) {
                int function = jit.kernels().get(entry).function(); if (pass != 0) function = optimized.newIndexOf(function);
                int[] output = new int[28]; Arrays.fill(output, 999);
                Object[] args = {input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(),
                    new double[25], output, -8, -12, 5, 5, -2, -3, 1, 1};
                if (entry == 0) { args[9] = -8; args[10] = -12; args[11] = 5; args[12] = 5; }
                var run = Interpreter.run(module, function, NdRange.of1D(28), Interpreter.Options.DEFAULT, args);
                assertTrue(run.isOk(), run.diagnostics().toString());
                int expected = scenario == 2 ? 8 : scenario == 3 ? -16
                    : scenario == 4 || scenario == 5 || scenario == 1 && entry == 1 ? Integer.MAX_VALUE : 16;
                for (int i = 0; i < 25; i++) assertEquals(expected, output[i], "entry=" + entry + ", slot=" + i);
                for (int i = 25; i < output.length; i++) assertEquals(999, output[i]);
            }
        }
        var compiled = GpuJavaEmitter.compilePoint(plan, List.of(), List.of(), JavaToGpuCompilerTest.TARGET);
        assertEquals(18, compiled.program().kernel("surface").params().size());
        assertEquals(18, compiled.program().kernel("surfaceIn").params().size());
        assertEquals(29, compiled.program().kernel("status").params().size());
    }

    /**
     * Checks bounded draws and rejection state advancement against vanilla for small and rejection-heavy bounds.
     * @param bound positive exclusive upper bound
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 9, 10, 1073741825, Integer.MAX_VALUE})
    void nextInt_extremeBounds_matchesVanilla(int bound) {
        for (long seed : new long[]{0, -1, Long.MIN_VALUE, 1234567}) {
            var vanilla = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(seed, ~seed).at(-30000000, -37, 30000000);
            long[] state = new long[2]; RngKernel.at(state, seed, ~seed, -30000000, -37, 30000000);
            for (int i = 0; i < 1000; i++) assertEquals(vanilla.nextInt(bound), RngKernel.nextInt(state, bound));
            assertEquals(vanilla.nextLong(), RngKernel.next(state));
        }
    }
}
