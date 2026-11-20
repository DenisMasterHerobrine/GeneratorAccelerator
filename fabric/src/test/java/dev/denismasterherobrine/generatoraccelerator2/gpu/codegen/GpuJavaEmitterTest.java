package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.ir.interpreter.NdRange;
import com.sixik.gpu.ir.optimizer.OptimizeOptions;
import com.sixik.gpu.ir.optimizer.Optimizer;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BeardKernel;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.Ga2RandomState;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Exactness of dynamically lowered graphs before and after JavaToGpu optimization, without a driver. */
class GpuJavaEmitterTest {
    /** Exercises nonzero offsets, DAG sharing, all noise coordinate forms, multipoint and nested spline control flow. */
    @Test
    void graph_multipleSpecsAndNestedSplines_matchesDfcBeforeAndAfterOptimization() {
        var fixture = DensityFixture.create();
        var second = NoiseSpec.of(NormalNoise.create(new XoroshiroRandomSource(-99), -3, 0.5, 1.0));
        List<NoiseSpec> specs = List.of(fixture.spec(), second);
        Map<String, Node> roots = new LinkedHashMap<>(fixture.roots());
        Node noise = new Node.Noise(1, 0.13, -0.07, second.maxValue);
        Node coordinate = new Node.YGradient(-100, 300, -3, 3);
        Node.SplineMulti inner = new Node.SplineMulti(noise, new float[]{-0.5f, -0.5f, 0.125f, 0.75f},
            List.of(new Node.SplineConst(-1), new Node.SplineConst(2), new Node.SplineConst(0.25f), new Node.SplineConst(1)),
            new float[]{0, -0.5f, 1.5f, 0});
        Node.SplineMulti outer = new Node.SplineMulti(coordinate, new float[]{-2, 0, 2},
            List.of(inner, new Node.SplineConst(-0.125f), inner), new float[]{0, 1, -0.75f});
        roots.put("nested", new Node.Spline(outer, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY));
        roots.put("secondNoise", noise);
        roots.put("shiftA", new Node.ShiftA(1, second.maxValue * 4));
        roots.put("shiftB", new Node.ShiftB(1, second.maxValue * 4));
        roots.put("shift", new Node.Shift(1, second.maxValue * 4));
        roots.put("noiseAt", new Node.NoiseAt(1, noise, coordinate, new Node.Const(-0.0), second.maxValue));
        for (Node.Ap2Type type : Node.Ap2Type.values()) {
            roots.put(type.name(), new Node.Ap2(type, noise, coordinate, -10, 10));
        }
        for (Node.MappedType type : Node.MappedType.values()) {
            roots.put(type.name(), new Node.Mapped(type, coordinate, -100, 100));
        }
        assertMatchesDfc(roots, specs, fixture.xyz());
        var packed = GpuNoiseTables.pack(specs);
        var offset = packed.specs().get(1);
        assertEquals(fixture.permutation().length, offset.permutationOffset());
        assertEquals(fixture.octaves().length, offset.octaveOffset());
    }

    /** NaN, infinity, signed zero, zero derivatives and unordered knot input preserve JVM branch behavior. */
    @Test
    void graph_specialValuesAndEmptyNoiseTables_preservesBits() {
        Map<String, Node> roots = new LinkedHashMap<>();
        double[] inputs = {0.0, -0.0, Double.MIN_VALUE, -Double.MIN_VALUE, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NaN, -2, 0.125};
        int id = 0;
        for (double value : inputs) {
            Node node = new Node.Const(value);
            for (Node.MappedType type : Node.MappedType.values()) {
                roots.put("map" + id++, new Node.Mapped(type, node, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY));
            }
            roots.put("range" + id++, new Node.RangeChoice(node, -0.5, 0.5, new Node.Const(1), new Node.Const(-1), -1, 1));
            roots.put("zeroMul" + id++, new Node.Ap2(Node.Ap2Type.MUL, new Node.Const(-0.0), node, -1, 1));
            roots.put("clamp" + id++, new Node.Clamp(node, -1, 1));
            roots.put("unorderedSpline" + id++, new Node.Spline(new Node.SplineMulti(node, new float[]{0.5f, -1, 0.25f},
                List.of(new Node.SplineConst(-0.0f), new Node.SplineConst(1), new Node.SplineConst(-1)),
                new float[]{0, 0.5f, 0}), -10, 10));
            for (Node.Ap2Type type : List.of(Node.Ap2Type.MIN, Node.Ap2Type.MAX)) {
                roots.put("bound" + id++, new Node.Ap2(type, node, new Node.Const(-0.0), -1, 1));
            }
        }
        assertMatchesDfc(roots, List.of(), new int[]{0, -64, 0});
        var tables = GpuNoiseTables.pack(List.of());
        assertEquals(1, tables.permutations().length);
        assertEquals(1, tables.octaves().length);
        assertTrue(tables.specs().isEmpty());
    }

    /** Identical graphs must retain semantic identity between independent lowering calls. */
    @Test
    void compile_repeatGraph_hasStableModuleIdAndSource() {
        var fixture = DensityFixture.create();
        var a = GpuJavaEmitter.compile(fixture.roots(), List.of(fixture.spec()), JavaToGpuCompilerTest.TARGET);
        var b = GpuJavaEmitter.compile(fixture.roots(), List.of(fixture.spec()), JavaToGpuCompilerTest.TARGET);
        assertEquals(a.program().moduleId(), b.program().moduleId());
        assertEquals(a.program().program().source(), b.program().program().source());
        float original = a.splineTable()[0];
        a.splineTable()[0] = 999;
        assertEquals(Float.floatToRawIntBits(original), Float.floatToRawIntBits(a.splineTable()[0]));
    }

    /** Unsupported state is rejected before a driver build rather than silently given point semantics. */
    @Test
    void lower_invalidGraphs_failWithNamedDiagnostics() {
        assertThrows(IllegalArgumentException.class, () -> GpuJavaEmitter.lower(Map.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> GpuJavaEmitter.lower(Map.of("noise", new Node.Noise(2, 1, 1, 1)), List.of()));
        var unsupported = new Node.Unsupported(null, "test", -1, 1);
        assertTrue(assertThrows(IllegalArgumentException.class,
            () -> GpuJavaEmitter.lower(Map.of("unsupported", unsupported), List.of())).getMessage().contains("Unsupported"));
    }

    /** JVM integer overflow, shift masks, saturation and NaN-dependent branch direction must survive both IR versions. */
    @Test
    void liftedNodes_integerAndDoubleConditions_matchJvmRules() {
        Map<String, Node> roots = new LinkedHashMap<>();
        INode x = new INode.IntCoord(0), y = new INode.IntCoord(1);
        for (INode.IntOp operation : INode.IntOp.values()) {
            roots.put(operation.name(), new Node.IntToDouble(new INode.IntBin(operation, x, y)));
        }
        roots.put("negate", new Node.IntToDouble(new INode.IntNeg(x)));
        double[] doubles = { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 1e100, -1e100, -0.0, 0.125, -1.25 };
        for (int i = 0; i < doubles.length; i++) {
            Node value = new Node.Const(doubles[i]);
            roots.put("cast" + i, new Node.IntToDouble(new INode.DoubleToInt(value)));
            roots.put("round" + i, new Node.RoundFloat(value));
            roots.put("floor" + i, new Node.IntToDouble(new INode.IntStaticCall("net/minecraft/util/Mth", "floor", "(D)I", List.of(value))));
            for (Node.CmpKind kind : List.of(Node.CmpKind.DCMPL, Node.CmpKind.DCMPG)) {
                for (Node.JumpOp jump : Node.JumpOp.values()) {
                    Node.Cond condition = new Node.Cond(kind, jump, value, new Node.Const(0), null, null);
                    roots.put("select" + i + kind + jump, new Node.Select(condition, new Node.Const(-1), new Node.Const(1)));
                    roots.put("selectInt" + i + kind + jump,
                        new Node.IntToDouble(new INode.SelectInt(condition, new INode.IntConst(17), new INode.IntConst(-7))));
                }
            }
        }
        for (Node.JumpOp jump : Node.JumpOp.values()) {
            var condition = new Node.Cond(Node.CmpKind.ICMP, jump, null, null, x, y);
            roots.put("icmp" + jump, new Node.Select(condition, new Node.Const(5), new Node.Const(-3)));
        }
        int[] xyz = {Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, 33, -1, 17, -37, 1, -17, 5, 0};
        assertMatchesDfc(roots, List.of(), xyz);
        GpuJavaEmitter.compile(roots, List.of(), JavaToGpuCompilerTest.TARGET);
    }

    /** Weird rarity thresholds, direct noise coordinates and the supported static-call subset preserve the oracle. */
    @Test
    void liftedNodes_weirdAndStaticCalls_matchDfc() {
        var fixture = DensityFixture.create();
        Map<String, Node> roots = new LinkedHashMap<>();
        Node x = new Node.IntToDouble(new INode.IntCoord(0));
        Node value = new Node.MulOrAdd(true, x, 0.125, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY);
        for (String operation : List.of("dadd", "dsub", "dmul", "ddiv", "drem")) {
            roots.put(operation, new Node.StaticCall("$op", operation, "(DD)D", List.of(value, new Node.Const(0.75))));
        }
        for (String method : List.of("abs", "floor", "ceil")) {
            roots.put(method, new Node.StaticCall("java/lang/Math", method, "(D)D", List.of(value)));
        }
        roots.put("sqrt", new Node.StaticCall("java/lang/Math", "sqrt", "(D)D", List.of(new Node.Mapped(Node.MappedType.ABS, value, 0, Double.POSITIVE_INFINITY))));
        roots.put("min", new Node.StaticCall("java/lang/Math", "min", "(DD)D", List.of(value, new Node.Const(-0.0))));
        roots.put("max", new Node.StaticCall("java/lang/Math", "max", "(DD)D", List.of(value, new Node.Const(0.0))));
        roots.put("clamp", new Node.StaticCall("net/minecraft/util/Mth", "clamp", "(DDD)D", List.of(value, new Node.Const(-0.5), new Node.Const(0.5))));
        roots.put("map", new Node.StaticCall("net/minecraft/util/Mth", "clampedMap", "(DDDDD)D",
            List.of(value, new Node.Const(-2), new Node.Const(2), new Node.Const(1), new Node.Const(-1))));
        roots.put("weird3D", new Node.Weird(value, 0, true, 10));
        roots.put("weird2D", new Node.Weird(value, 0, false, 10));
        roots.put("weirdAbsent", new Node.Weird(value, -1, false, 10));
        int[] xyz = new int[33 * 3];
        for (int i = 0; i < 33; i++) { xyz[3 * i] = i - 16; xyz[3 * i + 1] = i - 80; xyz[3 * i + 2] = 16 - i; }
        assertMatchesDfc(roots, List.of(fixture.spec()), xyz);
        GpuJavaEmitter.compile(roots, List.of(fixture.spec()), JavaToGpuCompilerTest.TARGET);
    }

    /** Real router expressions, including the main blended terrain noise, compile without Minecraft bytecode on the device. */
    @Test
    void vanillaRouter_blendedAndStatelessRoots_matchDfc() {
        var lookup = VanillaRegistries.createLookup();
        for (var preset : List.of(NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.NETHER)) {
            var settings = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(preset).value();
            var state = RandomState.create(settings, lookup.lookupOrThrow(Registries.NOISE), 1234567L);
            var set = ((Ga2RandomState) (Object) state).ga2$programs();
            var roots = new LinkedHashMap<String, Node>(set.routerRoots());
            roots.put("blended", new Node.Blended(0, set.blendedSpecs().getFirst().maxValue));
            assertMatchesDfc(roots, set.specs(), set.blendedSpecs(), new int[]{0, -64, 0, -999, 17, 101,
                16777217, 256, -16777217, -29999999, -1, 29999999});
            GpuJavaEmitter.compile(roots, set.specs(), set.blendedSpecs(), JavaToGpuCompilerTest.TARGET);
        }
    }

    /** Hoist consumes prefilled flat planes and preserves signed coordinate shifts, memo sharing and padded lanes. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hoist_flatInputsAndNegativeCoordinates_preservesLayoutBeforeAndAfterOptimization(boolean blocks) {
        var data = HoistFixture.create(blocks);
        assertNotSame(data.plan().flats().get(0), data.plan().flats().get(1));
        assertEquals(data.plan().flats().get(0), data.plan().flats().get(1));
        assertEquals(1, data.plan().flatIndex(data.plan().flats().get(1)));
        var input = blocks ? GpuJavaEmitter.lowerBlockHoist(data.plan(), data.specs(), List.of())
            : GpuJavaEmitter.lowerHoist(data.plan(), data.specs(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            double[] output = new double[data.expected().length + 3];
            java.util.Arrays.fill(output, 999);
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(HoistFixture.NCX * HoistFixture.NCZ + 3),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ,
                HoistFixture.BX, HoistFixture.BZ, HoistFixture.NCX, HoistFixture.NCZ);
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int i = 0; i < data.expected().length; i++) {
                assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(output[i]), "hoist value " + i);
            }
            for (int i = data.expected().length; i < output.length; i++) assertEquals(999, output[i], 0);
        }
        if (blocks) GpuJavaEmitter.compileBlockHoist(data.plan(), data.specs(), List.of(), JavaToGpuCompilerTest.TARGET);
        else GpuJavaEmitter.compileHoist(data.plan(), data.specs(), List.of(), JavaToGpuCompilerTest.TARGET);
    }

    /** Context-sensitive markers and unresolved plane identities cannot silently acquire point semantics. */
    @Test
    void hoist_invalidStateAndLayouts_rejectBeforeDriverCompilation() {
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.Const(1), null, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> new GpuGraphPlan(List.of(flat, flat), List.of(flat), 4));
        assertThrows(IllegalArgumentException.class, () -> new GpuGraphPlan(List.of(flat), List.of(flat), 3));
        assertThrows(IllegalArgumentException.class, () -> new GpuGraphPlan(List.of(), List.of(new Node.YGradient(0, 1, 0, 1)), 4));
        for (var marker : List.of(Node.MarkerType.INTERPOLATED, Node.MarkerType.CACHE_ALL_IN_CELL, Node.MarkerType.CACHE_2D)) {
            assertThrows(IllegalArgumentException.class, () -> new GpuGraphPlan(List.of(),
                List.of(new Node.Marker(marker, new Node.YGradient(0, 1, 0, 1), null, 0, 1)), 4));
        }
        var missing = new GpuGraphPlan(List.of(), List.of(flat), 4);
        assertThrows(IllegalArgumentException.class, () -> GpuJavaEmitter.lowerHoist(missing, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new GpuGraphPlan(List.of(), List.of(), List.of(),
            List.of(new Node.YGradient(0, 1, 0, 1)), 4, 8, 0));
        var blockMissing = new GpuGraphPlan(List.of(), List.of(), List.of(), List.of(flat), 4, 8, 0);
        assertThrows(IllegalArgumentException.class, () -> GpuJavaEmitter.lowerBlockHoist(blockMissing, List.of(), List.of()));
    }

    /** Corner indexing preserves flat/hoist reads and Y sampling before and after optimization, including padded lanes. */
    @Test
    void corner_flatAndHoistBuffers_preservesPlaneLayoutAndVerticalSampling() {
        var data = CornerFixture.create();
        var input = GpuJavaEmitter.lowerCorner(data.plan(), data.specs(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            double[] output = new double[data.expected().length + 3];
            java.util.Arrays.fill(output, 999);
            int samples = HoistFixture.NCX * HoistFixture.NCZ * CornerFixture.NCY;
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(samples + 3),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), data.hoist(), output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ,
                HoistFixture.BX, HoistFixture.BZ, HoistFixture.NCX, HoistFixture.NCZ, CornerFixture.NCY);
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int i = 0; i < data.expected().length; i++) {
                assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(output[i]), "corner value " + i);
            }
            for (int i = data.expected().length; i < output.length; i++) assertEquals(999, output[i], 0);
        }
        GpuJavaEmitter.compileCorner(data.plan(), data.specs(), List.of(), JavaToGpuCompilerTest.TARGET);
    }

    /** Chunk-local structures, enhanced kernels and buffered inputs preserve independent corner planes before/after optimization. */
    @Test
    void chunkCorners_distinctStructuresOnBorders_matchesVanillaAndEnhancedBeforeAndAfterOptimization() {
        var data = ChunkCornerFixture.create();
        assertNotEquals(Double.doubleToLongBits(data.beard()[2]),
            Double.doubleToLongBits(data.beard()[(3 * ChunkCornerFixture.PC + 20) * ChunkCornerFixture.NCY + 2]),
            "The same border coordinate must have distinct chunk-local structure contributions");
        int count = data.list().length * ChunkCornerFixture.PC * ChunkCornerFixture.NCY;
        for (int g = 0; g < count; g++) {
            int li = g / (ChunkCornerFixture.PC * ChunkCornerFixture.NCY), col = g % (ChunkCornerFixture.PC * ChunkCornerFixture.NCY) / ChunkCornerFixture.NCY;
            int x = ChunkCornerFixture.BX + data.list()[li] / ChunkCornerFixture.SIDE * 16 + col / 5 * ChunkCornerFixture.CW;
            int z = ChunkCornerFixture.BZ + data.list()[li] % ChunkCornerFixture.SIDE * 16 + col % 5 * ChunkCornerFixture.CW;
            int y = ChunkCornerFixture.MIN_Y + g % ChunkCornerFixture.NCY * ChunkCornerFixture.CH;
            assertEquals(Double.doubleToLongBits(data.beard()[g]), Double.doubleToLongBits(BeardKernel.density(
                data.pieces(), data.junctions(), data.index(), data.kernel(), data.enhanced(), li, x, y, z)), "JVM beard " + g);
        }
        var input = GpuJavaEmitter.lowerChunkCorner(data.plan(), data.specs(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            double[] output = new double[data.expected().length + 3];
            java.util.Arrays.fill(output, 999);
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(count + 3),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), data.hoist(), output,
                ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY, ChunkCornerFixture.SIDE, data.list().length,
                data.list(), data.pieces(), data.junctions(), data.index(), data.kernel(), data.enhanced());
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int i = 0; i < data.expected().length; i++) {
                assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(output[i]), "listed corner value " + i);
            }
            for (int i = data.expected().length; i < output.length; i++) assertEquals(999, output[i], 0);
        }
        GpuJavaEmitter.compileChunkCorner(data.plan(), data.specs(), List.of(), JavaToGpuCompilerTest.TARGET);
    }

    /** Sparse rechecks write only the requested corner/root positions, including lists with no active entries. */
    @ParameterizedTest
    @ValueSource(ints = {0, 7, 500})
    void sparseCorners_shuffledPartialOrEmptyList_preservesFullLayoutAndUntouchedValues(int active) {
        var data = ChunkCornerFixture.create();
        int capacity = 512;
        int[] corners = ChunkCornerFixture.sparseCorners(active, capacity);
        int[] counts = new int[16]; counts[0] = Integer.MAX_VALUE; counts[1] = active;
        var input = GpuJavaEmitter.lowerRecheckCorner(data.plan(), data.specs(), List.of());
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        for (var module : List.of(jit.module(), optimized.module())) {
            double[] output = new double[data.expected().length + 3]; java.util.Arrays.fill(output, 999);
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(capacity * data.plan().corners().size() + 3),
                input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), data.flat(), data.hoist(), output,
                ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY, ChunkCornerFixture.SIDE, capacity,
                data.list(), data.pieces(), data.junctions(), data.index(), data.kernel(), data.enhanced(), corners, counts);
            assertTrue(run.isOk(), run.diagnostics().toString());
            ChunkCornerFixture.verifySparse(data, corners, active, output);
            assertEquals(active, counts[1]); assertEquals(Integer.MAX_VALUE, counts[0]);
        }
        GpuJavaEmitter.compileRecheckCorner(data.plan(), data.specs(), List.of(), JavaToGpuCompilerTest.TARGET);
    }

    /** Runs both IR versions and compares integer bit patterns; NaNs are canonicalized since their payload is unspecified. */
    private static void assertMatchesDfc(Map<String, Node> roots, List<NoiseSpec> specs, int[] xyz) {
        assertMatchesDfc(roots, specs, List.of(), xyz);
    }

    /** Adds legacy blended descriptors to the same graph oracle and primitive-buffer launch. */
    private static void assertMatchesDfc(Map<String, Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, int[] xyz) {
        var input = GpuJavaEmitter.lower(roots, specs, blended, false);
        var jit = AsmJit.compile(input.unit(), AsmJit.Options.DEFAULT.synthesizeLvt(true).withBudget(null));
        assertTrue(jit.ok(), jit.diagnostics().toString());
        var optimized = Optimizer.optimize(jit.module(), OptimizeOptions.DEFAULT.withTimeBudget(null));
        assertTrue(optimized.ok(), optimized.failures().toString());
        var oracle = new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(specs, blended);
        List<Node> rootList = new ArrayList<>(roots.values());
        int count = xyz.length / 3;
        for (var module : List.of(jit.module(), optimized.module())) {
            double[] output = new double[count * roots.size()];
            var run = com.sixik.gpu.ir.interpreter.Interpreter.run(module, NdRange.of1D(count + 3),
                xyz, input.noiseTables().permutations(), input.noiseTables().octaves(), input.splineTable(), output, count);
            assertTrue(run.isOk(), run.diagnostics().toString());
            for (int i = 0; i < count; i++) {
                var context = new DensityFunction.SinglePointContext(xyz[3 * i], xyz[3 * i + 1], xyz[3 * i + 2]);
                for (int r = 0; r < rootList.size(); r++) {
                    double expected = oracle.eval(rootList.get(r), context);
                    assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(output[i * rootList.size() + r]),
                        input.roots().get(r) + " at " + context);
                }
            }
        }
    }
}
