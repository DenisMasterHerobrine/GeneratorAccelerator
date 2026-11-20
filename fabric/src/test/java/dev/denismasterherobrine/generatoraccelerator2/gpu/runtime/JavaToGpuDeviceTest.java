package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import static org.junit.jupiter.api.Assertions.*;

import com.sixik.gpu.codegen.opencl.ClProgram;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceInfo;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClLoader;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompilerTest;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.DensityFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.HoistFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.CornerFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ChunkCornerFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.RecheckFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.PackFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.TerrainFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.BlockFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.PointFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.CertifiedFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.CertifiedBlockFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ClimateFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.INode;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.Ga2RandomState;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.DensityFunction;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;

/** Real-driver acceptance of the compiler, ABI, cache, private state, local CAS and resource preflight. */
@EnabledIfSystemProperty(named = "ga2.gpu", matches = "true")
public class JavaToGpuDeviceTest {
    /** Device shared by this class, using the production isolated LWJGL loader. */
    private static GpuDevice device;
    /** Number of source builds requested through ClApi. */
    private static final AtomicInteger SOURCE_BUILDS = new AtomicInteger();
    /** Number of binary loads requested through ClApi. */
    private static final AtomicInteger BINARY_LOADS = new AtomicInteger();
    /** Native allocations observed through the production binding, used to detect stage-level leaks. */
    private static final Set<Long> LIVE_MEMORY = ConcurrentHashMap.newKeySet();
    /** Program handles created from source or cache and not yet released. */
    private static final Set<Long> LIVE_PROGRAMS = ConcurrentHashMap.newKeySet();
    /** Kernel handles created and not yet released. */
    private static final Set<Long> LIVE_KERNELS = ConcurrentHashMap.newKeySet();
    /** Test-only allocation countdown: zero disables injection, one fails the next table allocation before the driver call. */
    private static final AtomicInteger FAIL_ALLOCATION = new AtomicInteger();

    /** Opens a production device and observes cache operations without replacing the real driver. */
    @BeforeAll
    static void open() throws Exception {
        var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
        ClApi observed = (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, (proxy, method, args) -> {
            if (method.getName().equals("buildProgram")) SOURCE_BUILDS.incrementAndGet();
            if (method.getName().equals("buildProgramFromBinary")) BINARY_LOADS.incrementAndGet();
            if (method.getName().equals("createBuffer") && FAIL_ALLOCATION.get() > 0 && FAIL_ALLOCATION.decrementAndGet() == 0) {
                throw new IllegalStateException("Injected graph-table allocation failure");
            }
            try {
                Object result = method.invoke(loaded.api(), args);
                switch (method.getName()) {
                    case "createBuffer" -> LIVE_MEMORY.add((Long) result);
                    case "releaseMem" -> LIVE_MEMORY.remove((Long) args[0]);
                    case "buildProgram", "buildProgramFromBinary" -> LIVE_PROGRAMS.add((Long) result);
                    case "releaseProgram" -> LIVE_PROGRAMS.remove((Long) args[0]);
                    case "createKernel" -> LIVE_KERNELS.add((Long) result);
                    case "releaseKernel" -> LIVE_KERNELS.remove((Long) args[0]);
                    default -> { }
                }
                return result;
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
        });
        ClDeviceInfo info = observed.devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
        device = GpuRuntime.open(new ClLoader.Loaded(observed, loaded.description()), info);
    }

    /** Releases the device after every program and buffer has been closed. */
    @AfterAll
    static void close() {
        if (device != null) device.close();
    }

    /**
     * Compiles for the actual selected device.
     * @param unit frontend unit
     * @return device-specific artifact
     */
    private static JavaToGpuCompiler.Artifact compile(com.sixik.gpu.frontend.asm.AsmJit.Unit unit) {
        return JavaToGpuCompiler.compileForDevice(unit, device.info, device.cl.limits(device.info.device()));
    }

    /** Generated private scratch must be visible in a noinline helper on the actual device. */
    @Test
    void privateScratch_deviceAndBinaryCache_preserveExactResults() {
        var artifact = compile(JavaToGpuCompilerTest.generated(true));
        double[] input = {0, -0.0, -2, 3.5, Double.MIN_VALUE, Double.POSITIVE_INFINITY, Double.NaN};
        long in = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(input));
        long out = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, input.length * 8L);
        try {
            int binaryLoads = BINARY_LOADS.get();
            for (int run = 0; run < 2; run++) {
                try (var program = new JavaToGpuProgram(device, artifact)) {
                    var kernel = program.kernel("point");
                    kernel.buffer(0, out, input.length);
                    kernel.buffer(1, in, input.length);
                    // Padded lanes must return before reading or writing beyond the logical arrays.
                    device.cl.releaseEvent(kernel.launch(device.queue, 64, 64));
                    ByteBuffer result = GpuWorldgen.direct(input.length * 8);
                    device.cl.read(device.queue, out, true, 0, result);
                    for (int i = 0; i < input.length; i++) {
                        assertEquals(Double.doubleToLongBits(input[i] + input[i] * input[i] + 2),
                            Double.doubleToLongBits(result.getDouble(i * 8)));
                    }
                }
            }
            assertTrue(BINARY_LOADS.get() > binaryLoads, "second build must use the production binary cache");
        } finally {
            device.cl.releaseMem(in); device.cl.releaseMem(out);
        }
    }

    /** Local CAS, barrier and helper address spaces must agree on every work-group's winning key. */
    @Test
    void localCas_conflictingDeviceKeys_selectsExactlyOneWinner() {
        var artifact = compile(JavaToGpuCompilerTest.unit("localCas", "([I[I)V"));
        int count = 256;
        long out = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, count * 4L);
        long wins = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(new int[count / 16]));
        try (var program = new JavaToGpuProgram(device, artifact)) {
            var kernel = program.kernel("localCas");
            kernel.buffer(0, out, count); kernel.buffer(1, wins, count / 16);
            device.cl.releaseEvent(kernel.launch(device.queue, count, 16));
            ByteBuffer output = GpuWorldgen.direct(count * 4), counters = GpuWorldgen.direct(count / 16 * 4);
            device.cl.read(device.queue, out, true, 0, output);
            device.cl.read(device.queue, wins, true, 0, counters);
            for (int group = 0; group < count / 16; group++) {
                assertEquals(1, counters.getInt(group * 4));
                int winner = output.getInt(group * 16 * 4);
                assertTrue(winner >= 0 && winner < 16);
                for (int local = 0; local < 16; local++) assertEquals(winner, output.getInt((group * 16 + local) * 4));
            }
        } finally {
            device.cl.releaseMem(out); device.cl.releaseMem(wins);
        }
    }

    /** Global 64-bit CAS must preserve updates from concurrently executing work-items. */
    @Test
    void longCas_concurrentAdd_preservesAllUpdates() {
        var artifact = compile(JavaToGpuCompilerTest.unit("longCas", "([J)V"));
        long total = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.longs(new long[]{0}));
        try (var program = new JavaToGpuProgram(device, artifact)) {
            var kernel = program.kernel("longCas");
            kernel.buffer(0, total, 1);
            device.cl.releaseEvent(kernel.launch(device.queue, 256, 64));
            ByteBuffer result = GpuWorldgen.direct(8);
            device.cl.read(device.queue, total, true, 0, result);
            assertEquals(256L, result.getLong(0));
        } finally {
            device.cl.releaseMem(total);
        }
    }

    /** Resource failures must be reported before either source compilation or binary loading. */
    @Test
    void resources_exceedConstantLimit_neverReachesDriverBuild() {
        var artifact = compile(JavaToGpuCompilerTest.unit("constants", "([I)V"));
        var original = artifact.program();
        var large = new ClProgram(original.source(), original.buildOptions(), original.requiredFeatures(), original.kernels(),
            device.cl.limits(device.info.device()).constantMemoryBytes() + 1);
        var oversized = new JavaToGpuCompiler.Artifact(large, artifact.moduleId(), artifact.optimizationLevel(), artifact.kernels(), List.of());
        int builds = SOURCE_BUILDS.get(), loads = BINARY_LOADS.get();
        assertThrows(IllegalArgumentException.class, () -> new JavaToGpuProgram(device, oversized));
        assertEquals(builds, SOURCE_BUILDS.get()); assertEquals(loads, BINARY_LOADS.get());
    }

    /** FP64 noise followed by a float spline must agree with the actual DFC interpreter at far and negative coordinates. */
    @Test
    void density_noiseThenSpline_matchesCpuGraphBitForBit() {
        var data = DensityFixture.create();
        var artifact = compile(JavaToGpuCompilerTest.unit("density", "([D[I[B[DIID)V"));
        long out = 0, xyz = 0, permutation = 0, octaves = 0;
        try (var program = new JavaToGpuProgram(device, artifact)) {
            int n = data.expected().length;
            out = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, n * 8L);
            xyz = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.xyz()));
            permutation = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(data.permutation()));
            octaves = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.octaves()));
            var kernel = program.kernel("density");
            kernel.buffer(0, out, n); kernel.buffer(1, xyz, data.xyz().length);
            kernel.buffer(2, permutation, data.permutation().length); kernel.buffer(3, octaves, data.octaves().length);
            kernel.i32(4, data.spec().first.count); kernel.i32(5, data.spec().first.count + data.spec().second.count);
            kernel.f64(6, data.spec().valueFactor);
            device.cl.releaseEvent(kernel.launch(device.queue, n, 64));
            ByteBuffer result = GpuWorldgen.direct(n * 8);
            device.cl.read(device.queue, out, true, 0, result);
            for (int i = 0; i < n; i++) {
                assertEquals(Double.doubleToRawLongBits(data.expected()[i]), Double.doubleToRawLongBits(result.getDouble(i * 8)), "sample " + i);
            }
        } finally {
            device.cl.releaseMem(out); device.cl.releaseMem(xyz); device.cl.releaseMem(permutation); device.cl.releaseMem(octaves);
        }
    }

    /** The first graph-level JavaToGpu lowering must match the same DFC interpreter on-device. */
    @Test
    void dfcNoiseSplineGraph_matchesDfcInterpreterOnDevice() {
        var data = DensityFixture.create();
        graphOnDevice(data.roots(), List.of(data.spec()), List.of(), data.xyz());
    }

    /** Mixed cellular forms and spline records must retain their offsets after generated graph compilation. */
    @Test
    void externSplineGraph_matchesDfcInterpreterOnDevice() {
        var fnl = dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.call(
            dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.register(
                dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.fastNoise(2, 3, 6)));
        var litho = dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.call(
            dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.register(
                dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture.litho(7, 3, 0xffc00001deadbeefL)));
        Node spline = new Node.Spline(new Node.SplineMulti(fnl, new float[]{-1, 0, 1},
            List.of(new Node.SplineConst(-0.2f), new Node.SplineConst(0.3f), new Node.SplineConst(0.7f)), new float[]{0, 0, 0}), -2, 2);
        var roots = new java.util.LinkedHashMap<String, Node>(); roots.put("fnl", fnl); roots.put("litho", litho); roots.put("spline", spline);
        graphOnDevice(roots, List.of(), List.of(), new int[]{0, -64, 0, -29999999, 17, 29999999, 16777217, -111, -16777217});
    }

    /** Exercises all vanilla point router expressions, including BlendedNoise, at world-border and wrap-boundary inputs. */
    @Test
    void vanillaRouter_blendedAndStatelessRoots_matchDfcOnDevice() {
        var lookup = VanillaRegistries.createLookup();
        var data = DensityFixture.create();
        for (var preset : List.of(NoiseGeneratorSettings.OVERWORLD, NoiseGeneratorSettings.NETHER)) {
            var settings = lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(preset).value();
            var state = RandomState.create(settings, lookup.lookupOrThrow(Registries.NOISE), 1234567L);
            var set = ((Ga2RandomState) (Object) state).ga2$programs();
            Map<String, Node> roots = new LinkedHashMap<>(set.routerRoots());
            roots.put("blended", new Node.Blended(0, set.blendedSpecs().getFirst().maxValue));
            graphOnDevice(roots, set.specs(), set.blendedSpecs(), data.xyz());
        }
    }

    /** Integer arithmetic and saturating casts must preserve JVM overflow/shift rules on the actual OpenCL compiler. */
    @Test
    void liftedNodes_integerOverflowAndBranches_matchDfcOnDevice() {
        Map<String, Node> roots = new LinkedHashMap<>();
        INode x = new INode.IntCoord(0), y = new INode.IntCoord(1);
        for (INode.IntOp operation : INode.IntOp.values()) {
            roots.put(operation.name(), new Node.IntToDouble(new INode.IntBin(operation, x, y)));
        }
        for (Node.JumpOp op : Node.JumpOp.values()) {
            var condition = new Node.Cond(Node.CmpKind.ICMP, op, null, null, x, y);
            roots.put("select" + op, new Node.Select(condition, new Node.Const(-0.0), new Node.Const(3.125)));
        }
        for (double value : new double[]{Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -1e100, 1e100, -3.125}) {
            roots.put("cast" + value, new Node.IntToDouble(new INode.DoubleToInt(new Node.Const(value))));
        }
        graphOnDevice(roots, List.of(), List.of(), new int[]{Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE, 33, -1, 17, -37, 1, -17, 5, 0});
    }

    /** Runs dynamic point bytecode through the production ABI, device compiler and cache against the original DFC oracle. */
    private static void graphOnDevice(Map<String, Node> roots, List<NoiseSpec> specs, List<BlendedSpec> blended, int[] xyz) {
        var compiled = GpuJavaEmitter.compile(roots, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device())));
        var artifact = compiled.program();
        int n = xyz.length / 3;
        int rootCount = roots.size();
        long coords = 0, permutation = 0, octaves = 0, splines = 0, out = 0;
        try (var program = new JavaToGpuProgram(device, artifact)) {
            coords = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(xyz));
            permutation = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY,
                GpuWorldgen.bytes(compiled.noiseTables().permutations()));
            octaves = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY,
                GpuWorldgen.doubles(compiled.noiseTables().octaves()));
            splines = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY,
                GpuWorldgen.floats(compiled.splineTable()));
            out = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, (long) n * rootCount * 8L);
            var kernel = program.kernel("sample");
            kernel.buffer(0, coords, xyz.length);
            kernel.buffer(1, permutation, compiled.noiseTables().permutations().length);
            kernel.buffer(2, octaves, compiled.noiseTables().octaves().length);
            kernel.buffer(3, splines, compiled.splineTable().length);
            kernel.buffer(4, out, n * rootCount);
            kernel.i32(5, n);
            device.cl.releaseEvent(kernel.launch(device.queue, ((n + 63L) / 64L) * 64L, 64));
            ByteBuffer result = GpuWorldgen.direct(n * rootCount * 8);
            device.cl.read(device.queue, out, true, 0, result);
            Interpreter interpreter = new Interpreter(specs, blended);
            for (int i = 0; i < n; i++) {
                DensityFunction.SinglePointContext context = new DensityFunction.SinglePointContext(
                    xyz[3 * i], xyz[3 * i + 1], xyz[3 * i + 2]);
                int root = 0;
                for (var entry : roots.entrySet()) {
                    double expected = interpreter.eval(entry.getValue(), context);
                    assertEquals(Double.doubleToLongBits(expected),
                        Double.doubleToLongBits(result.getDouble((i * rootCount + root) * 8)),
                        entry.getKey() + " sample " + i);
                    root++;
                }
            }
        } finally {
            if (coords != 0) device.cl.releaseMem(coords);
            if (permutation != 0) device.cl.releaseMem(permutation);
            if (octaves != 0) device.cl.releaseMem(octaves);
            if (splines != 0) device.cl.releaseMem(splines);
            if (out != 0) device.cl.releaseMem(out);
        }
    }

    /** Failure of any table allocation rolls back all tables, kernels and programs already created by preparation. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void graphTables_partialAllocationFailure_rollsBackEveryOwnedObject(int failedAllocation) {
        var data = DensityFixture.create();
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        FAIL_ALLOCATION.set(failedAllocation);
        try {
            var failure = assertThrows(IllegalStateException.class,
                () -> new JavaToGpuFlatProgram(device, List.of(data.root()), List.of(data.spec())));
            assertEquals("Injected graph-table allocation failure", failure.getMessage());
        } finally {
            FAIL_ALLOCATION.set(0);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
        assertEquals(programsBefore, LIVE_PROGRAMS.size());
        assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** The migrated stage releases its own tables/program/kernel, while retaining the caller's output buffer. */
    @Test
    void flatStage_closeTwice_releasesOnlyOwnedResources() {
        var data = DensityFixture.create();
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long output = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, 4 * 8L);
        var stage = new JavaToGpuFlatProgram(device, List.of(data.root()), List.of(data.spec()));
        try {
            device.cl.releaseEvent(stage.launch(device.queue, output, -2, -3, 2, 2));
            device.cl.finish(device.queue);
            assertEquals(memoryBefore + 4, LIVE_MEMORY.size());
            assertEquals(programsBefore + 1, LIVE_PROGRAMS.size());
            assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
            stage.close();
            stage.close();
            assertEquals(memoryBefore + 1, LIVE_MEMORY.size());
            assertTrue(LIVE_MEMORY.contains(output));
            assertEquals(programsBefore, LIVE_PROGRAMS.size());
            assertEquals(kernelsBefore, LIVE_KERNELS.size());
            assertThrows(IllegalStateException.class, stage::handle);
        } finally {
            stage.close();
            device.cl.releaseMem(output);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /** Hoist reads are exact on device, and the stage owns only its tables, program and kernel. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hoistStage_flatReadsAndClose_preservesOutputAndBorrowedBuffers(boolean blocks) {
        var data = HoistFixture.create(blocks);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long flat = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.flat()));
        double[] initial = new double[data.expected().length + 3];
        java.util.Arrays.fill(initial, 999);
        long output = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.doubles(initial));
        try (var stage = blocks ? JavaToGpuHoistProgram.blockColumns(device, data.plan(), data.specs(), List.of())
            : new JavaToGpuHoistProgram(device, data.plan(), data.specs(), List.of())) {
            assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
            assertEquals(programsBefore + 1, LIVE_PROGRAMS.size());
            assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
            assertThrows(IllegalArgumentException.class, () -> stage.launch(device.queue, flat, output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ, -1000, HoistFixture.BZ, 1, 1));
            assertThrows(IllegalArgumentException.class, () -> stage.launch(device.queue, flat, output,
                HoistFixture.QX, HoistFixture.QZ, 0, HoistFixture.NQZ, HoistFixture.BX, HoistFixture.BZ, 1, 1));
            device.cl.releaseEvent(stage.launch(device.queue, flat, output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ,
                HoistFixture.BX, HoistFixture.BZ, HoistFixture.NCX, HoistFixture.NCZ));
            ByteBuffer result = GpuWorldgen.direct(initial.length * 8);
            device.cl.read(device.queue, output, true, 0, result);
            for (int i = 0; i < data.expected().length; i++) {
                assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(result.getDouble(i * 8)), "hoist " + i);
            }
            for (int i = data.expected().length; i < initial.length; i++) assertEquals(999, result.getDouble(i * 8), 0);
            stage.close(); stage.close();
            assertEquals(memoryBefore + 2, LIVE_MEMORY.size());
            assertTrue(LIVE_MEMORY.contains(flat)); assertTrue(LIVE_MEMORY.contains(output));
            assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
            assertThrows(IllegalStateException.class, stage::handle);
        } finally {
            device.cl.releaseMem(flat); device.cl.releaseMem(output);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /** Shared corner planes consume hoist values across all vertical samples without recomputing producer subtrees. */
    @Test
    void cornerStage_sharedPlanesAndClose_preservesExactValuesAndBorrowedBuffers() {
        var data = CornerFixture.create();
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long flat = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.flat()));
        long hoist = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.hoist()));
        double[] initial = new double[data.expected().length + 3];
        java.util.Arrays.fill(initial, 999);
        long output = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.doubles(initial));
        try (var stage = new JavaToGpuCornerProgram(device, data.plan(), data.specs(), List.of())) {
            assertEquals(memoryBefore + 6, LIVE_MEMORY.size());
            assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
            assertThrows(IllegalArgumentException.class, () -> stage.launch(device.queue, flat, hoist, output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ,
                HoistFixture.BX, HoistFixture.BZ, HoistFixture.NCX, HoistFixture.NCZ, 0));
            device.cl.releaseEvent(stage.launch(device.queue, flat, hoist, output,
                HoistFixture.QX, HoistFixture.QZ, HoistFixture.NQX, HoistFixture.NQZ,
                HoistFixture.BX, HoistFixture.BZ, HoistFixture.NCX, HoistFixture.NCZ, CornerFixture.NCY));
            ByteBuffer result = GpuWorldgen.direct(initial.length * 8);
            device.cl.read(device.queue, output, true, 0, result);
            for (int i = 0; i < data.expected().length; i++) {
                assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(result.getDouble(i * 8)), "corner " + i);
            }
            for (int i = data.expected().length; i < initial.length; i++) assertEquals(999, result.getDouble(i * 8), 0);
            stage.close(); stage.close();
            assertEquals(memoryBefore + 3, LIVE_MEMORY.size());
            assertTrue(LIVE_MEMORY.contains(flat)); assertTrue(LIVE_MEMORY.contains(hoist)); assertTrue(LIVE_MEMORY.contains(output));
            assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
            assertThrows(IllegalStateException.class, stage::handle);
        } finally {
            device.cl.releaseMem(flat); device.cl.releaseMem(hoist); device.cl.releaseMem(output);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /** Full and sparse corners preserve structure contributions, untouched slots and cross-queue producer dependencies. */
    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 7, 500})
    void chunkCornerStage_structuresAndCrossQueueDependency_preservesExactIndependentChunks(int active) {
        var data = ChunkCornerFixture.create();
        boolean sparse = active >= 0;
        int capacity = 512, borrowed = sparse ? 11 : 9;
        int[] sparseList = sparse ? ChunkCornerFixture.sparseCorners(active, capacity) : new int[0];
        int[] counts = new int[16]; counts[0] = Integer.MAX_VALUE; counts[1] = active;
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[11];
        long producer = device.cl.createQueue(device.context, device.info.device(), false);
        long dependency = 0;
        ByteBuffer flatUpload = GpuWorldgen.doubles(data.flat());
        try {
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, data.flat().length * 8L);
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.hoist()));
            double[] initial = new double[data.expected().length + 3];
            java.util.Arrays.fill(initial, 999);
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.doubles(initial));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.list()));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.pieces()));
            buffers[5] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.junctions()));
            buffers[6] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.index()));
            buffers[7] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(data.kernel()));
            buffers[8] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.enhanced()));
            if (sparse) {
                buffers[9] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(sparseList));
                buffers[10] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(counts));
            }
            var structures = new JavaToGpuChunkCornerProgram.Structures(buffers[4], data.pieces().length, buffers[5], data.junctions().length,
                buffers[6], buffers[7], data.kernel().length, buffers[8], data.enhanced().length);
            try (var stage = sparse ? JavaToGpuChunkCornerProgram.recheck(device, data.plan(), data.specs(), List.of())
                : new JavaToGpuChunkCornerProgram(device, data.plan(), data.specs(), List.of())) {
                assertEquals(memoryBefore + borrowed + 3, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
                if (sparse) {
                    assertThrows(IllegalArgumentException.class, () -> stage.launchRecheck(device.queue, buffers[0], buffers[1], buffers[2],
                        ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                        ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY,
                        ChunkCornerFixture.SIDE, data.list().length, buffers[3], structures, buffers[9], 0, buffers[10], 0));
                } else {
                    assertThrows(IllegalArgumentException.class, () -> stage.launch(device.queue, buffers[0], buffers[1], buffers[2],
                        ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                        ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY,
                        ChunkCornerFixture.SIDE, 0, buffers[3], structures, 0));
                }
                dependency = device.cl.write(producer, buffers[0], false, 0, flatUpload);
                device.cl.flush(producer);
                long evaluation = sparse ? stage.launchRecheck(device.queue, buffers[0], buffers[1], buffers[2],
                    ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                    ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY,
                    ChunkCornerFixture.SIDE, data.list().length, buffers[3], structures, buffers[9], capacity, buffers[10], dependency)
                    : stage.launch(device.queue, buffers[0], buffers[1], buffers[2],
                    ChunkCornerFixture.QX, ChunkCornerFixture.QZ, ChunkCornerFixture.NQ, ChunkCornerFixture.NQ,
                    ChunkCornerFixture.BX, ChunkCornerFixture.BZ, ChunkCornerFixture.NCZ, ChunkCornerFixture.NCY,
                    ChunkCornerFixture.SIDE, data.list().length, buffers[3], structures, dependency);
                device.cl.releaseEvent(evaluation);
                ByteBuffer result = GpuWorldgen.direct(initial.length * 8);
                device.cl.releaseEvent(device.cl.read(device.queue, buffers[2], true, 0, result));
                if (sparse) {
                    double[] values = new double[initial.length]; result.asDoubleBuffer().get(values);
                    ChunkCornerFixture.verifySparse(data, sparseList, active, values);
                    assertArrayEquals(counts, readInts(buffers[10], counts.length));
                } else {
                    for (int i = 0; i < data.expected().length; i++) {
                        assertEquals(Double.doubleToLongBits(data.expected()[i]), Double.doubleToLongBits(result.getDouble(i * 8)), "chunk corner " + i);
                    }
                }
                for (int i = data.expected().length; i < initial.length; i++) assertEquals(999, result.getDouble(i * 8), 0);
                stage.close(); stage.close();
                assertEquals(memoryBefore + borrowed, LIVE_MEMORY.size());
                for (long buffer : buffers) if (buffer != 0) assertTrue(LIVE_MEMORY.contains(buffer));
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, stage::handle);
            }
        } finally {
            device.cl.finish(producer); device.cl.finish(device.queue);
            java.lang.ref.Reference.reachabilityFence(flatUpload);
            if (dependency != 0) device.cl.releaseEvent(dependency);
            device.cl.releaseQueue(producer);
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /** Certified CAS listing and reset operate only on active ranges, including empty or overflowed uncertain-cell lists. */
    @ParameterizedTest
    @CsvSource({"0,7", "130,3", "128,128"})
    void recheckStages_atomicDeduplicationAndLogicalReset_preservesCountersAndPooledTails(int reported, int capacity) {
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[5];
        try {
            int[] flags = new int[131], marks = new int[RecheckFixture.MARKS + 3], counts = new int[19], corners = new int[capacity * 8 + 3];
            java.util.Arrays.fill(flags, 999); java.util.Arrays.fill(marks, 999);
            java.util.Arrays.fill(counts, 999); java.util.Arrays.fill(corners, 999);
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(flags));
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(marks));
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(counts));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(RecheckFixture.cells()));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(corners));
            try (var stage = new JavaToGpuRecheckProgram(device, 4, 8, 32)) {
                assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 2, LIVE_KERNELS.size());
                device.cl.releaseEvent(stage.zero(device.queue, buffers[0], 128, buffers[1], RecheckFixture.MARKS, buffers[2]));
                flags = readInts(buffers[0], flags.length);
                for (int i = 0; i < flags.length; i++) assertEquals(i < 128 ? 0 : 999, flags[i]);
                counts = readInts(buffers[2], counts.length);
                for (int i = 0; i < counts.length; i++) assertEquals(i < 16 ? 0 : 999, counts[i]);
                counts[0] = reported;
                device.cl.releaseEvent(device.cl.write(device.queue, buffers[2], true, 0, GpuWorldgen.ints(counts)));
                assertThrows(IllegalArgumentException.class, () -> stage.mark(device.queue, buffers[3], buffers[2], capacity,
                    buffers[1], RecheckFixture.MARKS, buffers[4], capacity * 8 - 1));
                device.cl.releaseEvent(stage.mark(device.queue, buffers[3], buffers[2], capacity,
                    buffers[1], RecheckFixture.MARKS, buffers[4], capacity * 8));
                RecheckFixture.verify(reported, capacity, readInts(buffers[2], counts.length),
                    readInts(buffers[1], marks.length), readInts(buffers[4], corners.length));
                stage.close(); stage.close();
                assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, stage::zeroHandle); assertThrows(IllegalStateException.class, stage::markHandle);
            }
        } finally {
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /**
     * Reads primitive integer output through the real driver, preserving direct-buffer native byte order.
     * @param buffer borrowed device buffer
     * @param count number of ints
     * @return independent host ints
     */
    private static int[] readInts(long buffer, int count) {
        ByteBuffer output = GpuWorldgen.direct(count * 4);
        device.cl.releaseEvent(device.cl.read(device.queue, buffer, true, 0, output));
        int[] values = new int[count]; output.asIntBuffer().get(values);
        return values;
    }

    /** Packing preserves palettes, counters, heightmaps and fluid masks with local atomics and a fixed 256-lane group. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 4, 8, 16})
    void packingStages_localAtomicsAndBarriers_matchesIndependentPaletteAndHeightOracle(int cellWidth) {
        var data = PackFixture.create(cellWidth);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[5];
        try {
            long[] words = new long[data.storage().length + 3], masks = new long[data.marks().length + 3];
            int[] meta = new int[data.meta().length + 3], tops = new int[data.tops().length + 3];
            java.util.Arrays.fill(words, 999); java.util.Arrays.fill(masks, 999);
            java.util.Arrays.fill(meta, 999); java.util.Arrays.fill(tops, 999);
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(data.input()));
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.longs(words));
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(meta));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.longs(masks));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(tops));
            try (var stage = new JavaToGpuPackProgram(device, PackFixture.HEIGHT, PackFixture.MIN_Y, cellWidth,
                PackFixture.FLUIDS, PackFixture.NON_AIR, PackFixture.MOTION)) {
                assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 2, LIVE_KERNELS.size());
                assertThrows(IllegalArgumentException.class, () -> stage.pack(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], 0));
                assertThrows(IllegalArgumentException.class, () -> stage.heights(device.queue, buffers[0], buffers[4], 0));
                device.cl.releaseEvent(stage.pack(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], PackFixture.CHUNKS));
                device.cl.releaseEvent(stage.heights(device.queue, buffers[0], buffers[4], PackFixture.CHUNKS));
                PackFixture.verify(data, readLongs(buffers[1], words.length), readInts(buffers[2], meta.length),
                    readLongs(buffers[3], masks.length), readInts(buffers[4], tops.length));
                stage.close(); stage.close();
                assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
                for (long buffer : buffers) assertTrue(LIVE_MEMORY.contains(buffer));
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, stage::packHandle); assertThrows(IllegalStateException.class, stage::heightsHandle);
            }
        } finally {
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /**
     * Verifies both preliminary surface views, shuffled lists, pooled tails and ownership with real metadata kernels.
     * @param perChunkSurface whether terrain export reads the per-chunk surface view
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void terrainMetadata_shuffledChunksAndSurfaceViews_matchesIndependentSnapshot(boolean perChunkSurface) {
        var data = TerrainFixture.create(perChunkSurface);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[9];
        try {
            int[] levels = new int[data.levels().length + 3], flags = new int[data.flags().length + 3], terrain = new int[data.terrain().length + 3];
            java.util.Arrays.fill(levels, 999); java.util.Arrays.fill(flags, 999); java.util.Arrays.fill(terrain, 999);
            int[][] inputs = {data.listed(), data.cells(), data.conflicts(), data.surface(), data.surfaceIn()};
            for (int i = 0; i < inputs.length; i++) buffers[i] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(inputs[i]));
            buffers[5] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(data.blocks()));
            buffers[6] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(levels));
            buffers[7] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(flags));
            buffers[8] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(terrain));
            try (var stage = new JavaToGpuTerrainProgram(device, TerrainFixture.HEIGHT, TerrainFixture.CELLS, TerrainFixture.MIN_GRID_Y, perChunkSurface)) {
                assertEquals(memoryBefore + 9, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 3, LIVE_KERNELS.size());
                assertThrows(IllegalArgumentException.class, () -> stage.levels(device.queue, buffers[1], buffers[6], 0));
                assertThrows(IllegalArgumentException.class, () -> stage.flags(device.queue, buffers[2], buffers[7], 0));
                assertThrows(ArithmeticException.class, () -> stage.levels(device.queue, buffers[1], buffers[6], Integer.MAX_VALUE));
                assertThrows(IllegalArgumentException.class, () -> stage.terrain(device.queue, buffers[0], 5, buffers[1], buffers[3], buffers[4],
                    buffers[5], buffers[8], TerrainFixture.CHUNK_X, TerrainFixture.CHUNK_Z, TerrainFixture.SIDE));
                device.cl.releaseEvent(stage.levels(device.queue, buffers[1], buffers[6], TerrainFixture.CHUNKS));
                device.cl.releaseEvent(stage.flags(device.queue, buffers[2], buffers[7], TerrainFixture.CHUNKS));
                device.cl.releaseEvent(stage.terrain(device.queue, buffers[0], data.listed().length, buffers[1], buffers[3], buffers[4], buffers[5], buffers[8],
                    TerrainFixture.CHUNK_X, TerrainFixture.CHUNK_Z, TerrainFixture.SIDE));
                TerrainFixture.verify(data.levels(), readInts(buffers[6], levels.length));
                TerrainFixture.verify(data.flags(), readInts(buffers[7], flags.length));
                TerrainFixture.verify(data.terrain(), readInts(buffers[8], terrain.length));
                stage.close(); stage.close();
                assertEquals(memoryBefore + 9, LIVE_MEMORY.size());
                for (long buffer : buffers) assertTrue(LIVE_MEMORY.contains(buffer));
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, stage::levelsHandle); assertThrows(IllegalStateException.class, stage::flagsHandle);
                assertThrows(IllegalStateException.class, stage::terrainHandle);
            }
        } finally {
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /**
     * Checks complete generated block decisions and density probes against independent producer planes on the real device.
     * @param perChunk whether corner input is indexed by listed chunk
     * @param active reported sparse cell count, or -1 for full evaluation
     * @param override zero for producer-plane inputs, one for a reached override branch, two for a skipped override branch
     */
    @ParameterizedTest
    @CsvSource({"false,-1,0", "true,-1,0", "true,0,0", "true,3,0", "true,64,0", "true,70,0", "true,-1,1", "true,-1,2"})
    void blockStage_producerPlanesAndLogicalRanges_matchesIndependentDensityAndClosesOwnedResources(boolean perChunk, int active, int override) {
        var data = override == 0 ? BlockFixture.create(perChunk) : BlockFixture.createOverride(override == 1);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[13];
        try {
            byte[] output = new byte[data.expected().length + 3]; java.util.Arrays.fill(output, (byte) 99);
            double[] density = new double[data.density().length]; java.util.Arrays.fill(density, 999);
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.flat()));
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.corners()));
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.hoist()));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.bytes(output));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.doubles(density));
            buffers[5] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.listed()));
            buffers[6] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(new int[1]));
            buffers[7] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.index()));
            buffers[8] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(data.kernel()));
            int[] recheckCells = BlockFixture.recheckCells();
            buffers[9] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(recheckCells));
            buffers[10] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(new int[]{Math.max(0, active), 0}));
            buffers[11] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.pieces()));
            buffers[12] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.enhanced()));
            var structures = new JavaToGpuChunkCornerProgram.Structures(buffers[11], override == 0 ? 0 : data.pieces().length, buffers[6], 0, buffers[7],
                buffers[8], data.kernel().length, buffers[12], data.enhanced().length);
            try (var stage = active < 0 ? new JavaToGpuBlockProgram(device, data.plan(), List.of(), List.of(), true)
                : JavaToGpuBlockProgram.recheck(device, data.plan(), List.of(), List.of())) {
                assertEquals(memoryBefore + 16, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
                Class<? extends RuntimeException> expectedFailure = active < 0 ? IllegalArgumentException.class : IllegalStateException.class;
                assertThrows(expectedFailure, () -> stage.launch(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], buffers[4],
                    buffers[5], buffers[6], buffers[6], structures, BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ,
                    BlockFixture.BX, BlockFixture.BZ, BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, 0, 1L, -1L, 0));
                if (active < 0) device.cl.releaseEvent(stage.launch(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], buffers[4], buffers[5], buffers[6], buffers[6],
                    structures, BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ, BlockFixture.BX, BlockFixture.BZ,
                    BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, 0));
                else device.cl.releaseEvent(stage.launchRecheck(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], buffers[4], buffers[5], buffers[6], buffers[6],
                    structures, BlockFixture.BX >> 2, BlockFixture.BZ >> 2, BlockFixture.NQ, BlockFixture.NQ, BlockFixture.BX, BlockFixture.BZ,
                    BlockFixture.NCZ, BlockFixture.NCY, BlockFixture.SIDE, data.listed().length, 1L, -1L, buffers[9], buffers[10], recheckCells.length, 0));
                ByteBuffer bytes = GpuWorldgen.direct(output.length), doubles = GpuWorldgen.direct(density.length * 8);
                device.cl.releaseEvent(device.cl.read(device.queue, buffers[3], true, 0, bytes)); bytes.get(output);
                device.cl.releaseEvent(device.cl.read(device.queue, buffers[4], true, 0, doubles)); doubles.asDoubleBuffer().get(density);
                if (active < 0) BlockFixture.verify(data, output, density);
                else {
                    BlockFixture.verifySparse(data, output, recheckCells, active);
                    for (double value : density) assertEquals(Double.doubleToRawLongBits(999), Double.doubleToRawLongBits(value));
                }
                stage.close(); stage.close();
                assertEquals(memoryBefore + 13, LIVE_MEMORY.size());
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, stage::handle);
            }
        } finally {
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /**
     * Checks native statuses, lazy capture, padded tails, shared table ownership and all three entry lifetimes.
     * @param scenario closed-form status case
     */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9})
    void pointStage_statusBranchesAndThreeEntries_preserveLogicalRangesAndOwnedResources(int scenario) {
        var data = PointFixture.create(scenario);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[5];
        try {
            int[] expectedSurface = java.util.Arrays.copyOf(data.surface(), data.surface().length + 3);
            java.util.Arrays.fill(expectedSurface, data.surface().length, expectedSurface.length, 999);
            int[] own = new int[PointFixture.SIDE * PointFixture.SIDE * 25 + 3]; java.util.Arrays.fill(own, 999);
            int[] cells = new int[data.cells().length + 3], conflicts = new int[data.conflicts().length + 3];
            java.util.Arrays.fill(cells, 999); java.util.Arrays.fill(conflicts, 999);
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.flat()));
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(expectedSurface));
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(own));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(cells));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(conflicts));
            try (var stage = new JavaToGpuPointProgram(device, data.plan(), List.of(), List.of())) {
                assertEquals(memoryBefore + 8, LIVE_MEMORY.size());
                assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 3, LIVE_KERNELS.size());
                assertThrows(IllegalArgumentException.class, () -> stage.status(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], buffers[4],
                    PointFixture.CX * 4, PointFixture.CZ * 4, PointFixture.NQ, PointFixture.NQ, PointFixture.CX, PointFixture.CZ, 0, PointFixture.LOW, PointFixture.HIGH));
                device.cl.releaseEvent(stage.status(device.queue, buffers[0], buffers[1], buffers[2], buffers[3], buffers[4],
                    PointFixture.CX * 4, PointFixture.CZ * 4, PointFixture.NQ, PointFixture.NQ, PointFixture.CX, PointFixture.CZ,
                    PointFixture.SIDE, PointFixture.LOW, PointFixture.HIGH));
                int[] actual = readInts(buffers[3], cells.length), actualConflicts = readInts(buffers[4], conflicts.length);
                assertArrayEquals(data.cells(), java.util.Arrays.copyOf(actual, data.cells().length));
                if (data.plan().cache2d != null) assertArrayEquals(data.conflicts(), java.util.Arrays.copyOf(actualConflicts, data.conflicts().length));
                else for (int value : actualConflicts) assertEquals(999, value);
                for (int i = data.cells().length; i < actual.length; i++) assertEquals(999, actual[i]);
                for (int i = data.conflicts().length; i < actualConflicts.length; i++) assertEquals(999, actualConflicts[i]);
                device.cl.releaseEvent(stage.surface(device.queue, buffers[0], buffers[1], PointFixture.CX * 4, PointFixture.CZ * 4,
                    PointFixture.NQ, PointFixture.NQ, PointFixture.CX * 4 - 16, PointFixture.CZ * 4 - 8, PointFixture.SX, PointFixture.SZ));
                device.cl.releaseEvent(stage.surfaceIn(device.queue, buffers[0], buffers[2], PointFixture.CX * 4, PointFixture.CZ * 4,
                    PointFixture.NQ, PointFixture.NQ, PointFixture.CX, PointFixture.CZ, PointFixture.SIDE));
                int[] shared = readInts(buffers[1], expectedSurface.length), chunkSurface = readInts(buffers[2], own.length);
                for (int i = 0; i < shared.length; i++) assertEquals(i < data.surface().length ? Integer.MAX_VALUE : 999, shared[i]);
                for (int i = 0; i < chunkSurface.length; i++) assertEquals(i < own.length - 3 ? Integer.MAX_VALUE : 999, chunkSurface[i]);
                stage.close(); stage.close();
                assertThrows(IllegalStateException.class, stage::surfaceHandle); assertThrows(IllegalStateException.class, stage::surfaceInHandle);
                assertThrows(IllegalStateException.class, stage::statusHandle);
                assertEquals(memoryBefore + 5, LIVE_MEMORY.size());
                assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
                for (long buffer : buffers) assertTrue(LIVE_MEMORY.contains(buffer));
            }
        } finally { for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer); }
        assertEquals(memoryBefore, LIVE_MEMORY.size());
    }

    /**
     * Fails each common table upload after all three native kernels exist, checking complete construction rollback.
     * @param allocation failing one-based table allocation index
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void pointStage_failedSharedTableUpload_releasesAllThreeKernels(int allocation) {
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        FAIL_ALLOCATION.set(allocation);
        try { assertThrows(IllegalStateException.class, () -> new JavaToGpuPointProgram(device, PointFixture.create(0).plan(), List.of(), List.of())); }
        finally { FAIL_ALLOCATION.set(0); }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /**
     * Compares every certified value/error bit with the manual CL producer, at the origin and far lattice coordinates.
     * Also checks tails, cross-queue producer dependencies and owned resource release.
     * @param perChunk whether to evaluate shuffled chunk-local structures
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void certifiedCornerStage_nativeValuesErrorsAndResources_matchLegacy(boolean perChunk) {
        var data = CertifiedFixture.create(perChunk);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[16]; long program = 0, legacy = 0;
        int samples = perChunk ? 4 * 25 * CertifiedFixture.NY : CertifiedFixture.NC * CertifiedFixture.NC * CertifiedFixture.NY;
        int words = samples * data.plan().corners().size() + 3;
        float[] initial = new float[words]; java.util.Arrays.fill(initial, 999);
        try {
            buffers[0] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(data.emitter().permTable()));
            buffers[1] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.emitter().od));
            buffers[2] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(data.emitter().oi));
            buffers[3] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(data.emitter().of));
            buffers[4] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.flat()));
            buffers[5] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(data.hoist()));
            for (int i = 6; i < 10; i++) buffers[i] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.floats(initial));
            var st = data.structures();
            buffers[10] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(perChunk ? st.list() : new int[]{0}));
            buffers[11] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(perChunk ? st.pieces() : new int[1]));
            buffers[12] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(perChunk ? st.junctions() : new int[1]));
            buffers[13] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(perChunk ? st.index() : new int[1]));
            buffers[14] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(perChunk ? st.kernel() : new float[24 * 24 * 24]));
            buffers[15] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.ints(perChunk ? st.enhanced() : new int[1]));
            var structures = new JavaToGpuChunkCornerProgram.Structures(buffers[11], perChunk ? st.pieces().length : 0,
                buffers[12], perChunk ? st.junctions().length : 0, buffers[13], buffers[14], perChunk ? st.kernel().length : 24 * 24 * 24,
                buffers[15], perChunk ? st.enhanced().length : 1);
            program = device.cl.buildProgram(device.context, device.info.device(), data.source(), "-cl-std=CL1.2 -cl-fp32-correctly-rounded-divide-sqrt", new StringBuilder());
            legacy = device.cl.createKernel(program, perChunk ? "k_corner32_pc" : "k_corner32");
            try (var stage = new JavaToGpuCertifiedCornerProgram(device, data.plan(), data.specs(), data.blended(), perChunk)) {
                assertEquals(memoryBefore + 19, LIVE_MEMORY.size()); assertEquals(programsBefore + 2, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 2, LIVE_KERNELS.size());
                for (int origin : new int[]{-32, 16777216, -29999984}) {
                    int at = 0;
                    for (int i = 0; i < 5; i++) device.cl.argMem(legacy, at++, buffers[i]);
                    for (int v : new int[]{origin >> 2, origin >> 2, 9, 9}) device.cl.argInt(legacy, at++, v);
                    device.cl.argMem(legacy, at++, buffers[5]); device.cl.argMem(legacy, at++, buffers[6]); device.cl.argMem(legacy, at++, buffers[7]);
                    device.cl.argInt(legacy, at++, origin); device.cl.argInt(legacy, at++, origin);
                    if (!perChunk) device.cl.argInt(legacy, at++, 9);
                    device.cl.argInt(legacy, at++, 9); device.cl.argInt(legacy, at++, CertifiedFixture.NY);
                    if (perChunk) {
                        device.cl.argInt(legacy, at++, 2); device.cl.argInt(legacy, at++, 4);
                        for (int i = 10; i < 16; i++) device.cl.argMem(legacy, at++, buffers[i]);
                    }
                    long event = device.cl.launch(device.queue, legacy, samples, 64);
                    device.cl.releaseEvent(stage.launch(device.sideQueue, buffers[4], buffers[5], buffers[8], buffers[9], origin >> 2, origin >> 2,
                        9, 9, origin, origin, 9, 9, CertifiedFixture.NY, 2, perChunk ? 4 : 0, buffers[10], structures, event));
                    device.cl.finish(device.sideQueue); device.cl.releaseEvent(event);
                    for (int pair = 0; pair < 2; pair++) {
                        int[] expected = readInts(buffers[6 + pair], words), actual = readInts(buffers[8 + pair], words);
                        for (int i = 0; i < words; i++) assertEquals(expected[i], actual[i], "origin=" + origin + " pair=" + pair + " index=" + i);
                    }
                }
                stage.close(); stage.close(); assertThrows(IllegalStateException.class, stage::handle);
                assertEquals(memoryBefore + 16, LIVE_MEMORY.size()); assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
            }
        } finally {
            if (legacy != 0) device.cl.releaseKernel(legacy); if (program != 0) device.cl.releaseProgram(program);
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** @param perChunk corner layout @param aquifers whether to exercise nearest-centre pressure decisions */
    @ParameterizedTest
    @CsvSource({"false,false", "false,true", "true,false", "true,true"})
    void certifiedBlockStage_nativeBitsAndUniqueBoundedLists_matchLegacy(boolean perChunk, boolean aquifers) {
        var data = CertifiedBlockFixture.create(perChunk, aquifers); var st = data.structures();
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[27]; long program = 0, legacy = 0;
        int blocks = data.listed().length * 256 * CertifiedBlockFixture.HEIGHT, cellCount = data.listed().length * 16 * 4, capacity = 3;
        byte[] bytes = new byte[blocks + 4]; java.util.Arrays.fill(bytes, (byte) 99);
        float[] density = new float[4 * 256 * CertifiedBlockFixture.HEIGHT * 3 + 3]; java.util.Arrays.fill(density, 999.0f);
        int[] flags = new int[cellCount + 3], counts = new int[15], list = new int[capacity + 3];
        java.util.Arrays.fill(flags, cellCount, flags.length, 987); java.util.Arrays.fill(counts, 12, counts.length, 987); java.util.Arrays.fill(list, 987);
        try {
            ByteBuffer[] initial = {GpuWorldgen.bytes(data.emitter().permTable()), GpuWorldgen.doubles(data.emitter().od), GpuWorldgen.ints(data.emitter().oi), GpuWorldgen.floats(data.emitter().of),
                GpuWorldgen.doubles(data.flat()), GpuWorldgen.doubles(data.hoist()), GpuWorldgen.floats(data.corners()), GpuWorldgen.floats(data.errors()), GpuWorldgen.ints(data.listed()),
                GpuWorldgen.ints(CertifiedBlockFixture.cells(data, -32)), GpuWorldgen.ints(st.pieces()), GpuWorldgen.ints(st.junctions()), GpuWorldgen.ints(st.index()),
                GpuWorldgen.floats(st.kernel()), GpuWorldgen.ints(st.enhanced()), GpuWorldgen.ints(data.liquids()), GpuWorldgen.ints(new int[]{12, 12, 12, 12})};
            for (int i = 0; i < initial.length; i++) buffers[i] = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, initial[i]);
            for (int i = 17; i < 27; i++) buffers[i] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE,
                i < 19 ? GpuWorldgen.bytes(bytes) : i < 21 ? GpuWorldgen.floats(density) : GpuWorldgen.ints(i < 23 ? flags : i < 25 ? list : counts));
            var structures = new JavaToGpuChunkCornerProgram.Structures(buffers[10], st.pieces().length, buffers[11], st.junctions().length,
                buffers[12], buffers[13], st.kernel().length, buffers[14], st.enhanced().length);
            program = device.cl.buildProgram(device.context, device.info.device(), data.source(), "-D WRITE_DENSITY -cl-std=CL1.2 -cl-fp32-correctly-rounded-divide-sqrt", new StringBuilder());
            legacy = device.cl.createKernel(program, "k_block32");
            try (var stage = new JavaToGpuCertifiedBlockProgram(device, data.plan(), data.specs(), List.of(), true, false)) {
                assertEquals(memoryBefore + 30, LIVE_MEMORY.size()); assertEquals(programsBefore + 2, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 2, LIVE_KERNELS.size());
                assertThrows(IllegalArgumentException.class, () -> stage.launch(device.queue, buffers[4], buffers[6], buffers[7], buffers[5], buffers[18], buffers[20], buffers[8], buffers[9], buffers[15],
                    structures, buffers[22], buffers[24], buffers[26], buffers[16], capacity, -8, -8, 9, 9, -32, -32, 9, 5, 2, 0, 1L, -1L, 0));
                for (int origin : new int[]{-32, 16777216, -29999984}) {
                    device.cl.releaseEvent(device.cl.write(device.queue, buffers[9], true, 0, GpuWorldgen.ints(CertifiedBlockFixture.cells(data, origin))));
                    for (int i = 17; i < 27; i++) device.cl.releaseEvent(device.cl.write(device.queue, buffers[i], true, 0,
                        i < 19 ? GpuWorldgen.bytes(bytes) : i < 21 ? GpuWorldgen.floats(density) : GpuWorldgen.ints(i < 23 ? flags : i < 25 ? list : counts)));
                    int at = 0; for (int i = 0; i < 5; i++) device.cl.argMem(legacy, at++, buffers[i]);
                    for (int v : new int[]{origin >> 2, origin >> 2, 9, 9}) device.cl.argInt(legacy, at++, v);
                    for (int i : new int[]{6, 7, 17, 19}) device.cl.argMem(legacy, at++, buffers[i]);
                    for (int v : new int[]{origin, origin, 32, 9, 9, 5, data.listed().length}) device.cl.argInt(legacy, at++, v);
                    device.cl.argMem(legacy, at++, buffers[8]); device.cl.argMem(legacy, at++, buffers[9]);
                    device.cl.argInt(legacy, at++, origin >> 4); device.cl.argInt(legacy, at++, origin >> 4); device.cl.argInt(legacy, at++, 2);
                    device.cl.argLong(legacy, at++, 1L); device.cl.argLong(legacy, at++, -1L);
                    for (int i : new int[]{10, 11, 12, 13, 14, 5, 21, 23, 25}) device.cl.argMem(legacy, at++, buffers[i]);
                    device.cl.argInt(legacy, at++, capacity); device.cl.argMem(legacy, at++, buffers[16]); device.cl.argMem(legacy, at++, buffers[15]);
                    long event = device.cl.launch(device.queue, legacy, blocks, 128);
                    device.cl.releaseEvent(stage.launch(device.sideQueue, buffers[4], buffers[6], buffers[7], buffers[5], buffers[18], buffers[20], buffers[8], buffers[9], buffers[15],
                        structures, buffers[22], buffers[24], buffers[26], buffers[16], capacity, origin >> 2, origin >> 2, 9, 9, origin, origin, 9, 5, 2, data.listed().length, 1L, -1L, event));
                    device.cl.finish(device.sideQueue); device.cl.releaseEvent(event);
                    assertArrayEquals(readInts(buffers[17], bytes.length / 4), readInts(buffers[18], bytes.length / 4), "decided bytes origin=" + origin);
                    int[] expected = readInts(buffers[19], density.length), actual = readInts(buffers[20], density.length);
                    for (int i = 0; i < actual.length; i++) assertEquals(expected[i], actual[i], "origin=" + origin + " density word=" + i);
                    assertArrayEquals(readInts(buffers[21], flags.length), readInts(buffers[22], flags.length));
                    int[] registered = readInts(buffers[22], flags.length), actualCounts = readInts(buffers[26], counts.length), actualList = readInts(buffers[24], list.length);
                    int marked = 0; for (int i = 0; i < cellCount; i++) marked += registered[i];
                    assertTrue(marked > capacity); assertEquals(marked, actualCounts[0]); assertEquals(marked, readInts(buffers[25], counts.length)[0]);
                    assertEquals(0, actualCounts[1]); for (int i = 2; i < 12; i++) assertTrue(actualCounts[i] >= 0 && actualCounts[i] <= marked);
                    var unique = new java.util.HashSet<Integer>(); for (int i = 0; i < capacity; i++) { assertTrue(unique.add(actualList[i])); assertEquals(1, registered[actualList[i]]); }
                    for (int i = capacity; i < actualList.length; i++) assertEquals(987, actualList[i]);
                    for (int i = 12; i < actualCounts.length; i++) assertEquals(987, actualCounts[i]);
                }
                stage.close(); stage.close(); assertThrows(IllegalStateException.class, stage::handle);
                assertEquals(memoryBefore + 27, LIVE_MEMORY.size()); assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 1, LIVE_KERNELS.size());
            }
        } finally {
            if (legacy != 0) device.cl.releaseKernel(legacy); if (program != 0) device.cl.releaseProgram(program);
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** @param options region/target/hand output policies */
    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void climateStage_nativeOutputsAndBoundedTies_matchManualAndIndependentOracle(int options) {
        var data = ClimateFixture.create(options); var shape = ClimateFixture.expected(data, -32);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        long[] buffers = new long[28]; long program = 0, legacyColumns = 0, legacyBiome = 0;
        double[] columns = new double[shape.columns().length]; java.util.Arrays.fill(columns, 999.0);
        int[] output = new int[shape.biomes().length], target = new int[shape.targets().length], hand = new int[shape.hand().length], counts = {79, 987, 987};
        java.util.Arrays.fill(output, 999); java.util.Arrays.fill(target, 999); java.util.Arrays.fill(hand, 999);
        long[] ties = new long[ClimateFixture.QUARTS * 7 + 3]; java.util.Arrays.fill(ties, 999L);
        try {
            ByteBuffer[] initial = {GpuWorldgen.bytes(data.emitter().permTable()), GpuWorldgen.doubles(data.emitter().od), GpuWorldgen.ints(data.emitter().oi), GpuWorldgen.floats(data.emitter().of),
                GpuWorldgen.doubles(data.flat()), GpuWorldgen.doubles(columns), GpuWorldgen.doubles(columns), GpuWorldgen.longs(data.bounds()), GpuWorldgen.longs(data.offsets()),
                GpuWorldgen.ints(data.first()), GpuWorldgen.ints(data.counts()), GpuWorldgen.ints(data.keys()), GpuWorldgen.ints(data.roots()), GpuWorldgen.ints(data.defer()), GpuWorldgen.ints(data.regions())};
            for (int i = 0; i < initial.length; i++) buffers[i] = device.cl.createBuffer(device.context, i == 5 || i == 6 ? ClApi.MEM_READ_WRITE : ClApi.MEM_READ_ONLY, initial[i]);
            for (int i = 15; i < 28; i++) buffers[i] = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE,
                i < 19 ? GpuWorldgen.ints(output) : i < 21 ? GpuWorldgen.ints(target) : i < 23 ? GpuWorldgen.ints(hand) : i < 25 ? GpuWorldgen.longs(ties) : i < 27 ? GpuWorldgen.ints(counts) : GpuWorldgen.ints(data.keys()));
            program = device.cl.buildProgram(device.context, device.info.device(), data.source(), "-cl-std=CL1.2 -cl-fp32-correctly-rounded-divide-sqrt", new StringBuilder());
            legacyColumns = device.cl.createKernel(program, "k_climate"); legacyBiome = device.cl.createKernel(program, "k_biome");
            try (var stage = new JavaToGpuClimateProgram(device, data.plan(), data.specs(), List.of(), data.counts().length, data.roots().length)) {
                assertEquals(memoryBefore + 31, LIVE_MEMORY.size()); assertEquals(programsBefore + 2, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 4, LIVE_KERNELS.size());
                assertThrows(IllegalStateException.class, () -> stage.biome(device.queue, buffers[4], buffers[6], buffers[14], buffers[16], buffers[18], buffers[20], buffers[22], buffers[24], buffers[26], 3, -8, -8, 9, 9, -2, -2, 2, 0));
                stage.bindTrees(buffers[7], buffers[8], buffers[9], buffers[10], buffers[11], buffers[12], buffers[13]);
                assertThrows(IllegalArgumentException.class, () -> stage.climate(device.queue, buffers[4], buffers[6], buffers[26], -8, -8, 9, 9, -2, -2, 0, 0));
                for (int origin : new int[]{-32, 16777216, -29999984}) for (int capacity : new int[]{0, 3, ClimateFixture.QUARTS}) {
                    for (int i = 5; i <= 6; i++) device.cl.releaseEvent(device.cl.write(device.queue, buffers[i], true, 0, GpuWorldgen.doubles(columns)));
                    for (int i = 15; i < 27; i++) device.cl.releaseEvent(device.cl.write(device.queue, buffers[i], true, 0,
                        i < 19 ? GpuWorldgen.ints(output) : i < 21 ? GpuWorldgen.ints(target) : i < 23 ? GpuWorldgen.ints(hand) : i < 25 ? GpuWorldgen.longs(ties) : GpuWorldgen.ints(counts)));
                    int at = 0; for (int i = 0; i < 5; i++) device.cl.argMem(legacyColumns, at++, buffers[i]);
                    for (int v : new int[]{origin >> 2, origin >> 2, 9, 9}) device.cl.argInt(legacyColumns, at++, v);
                    device.cl.argMem(legacyColumns, at++, buffers[5]);
                    for (int v : new int[]{origin >> 4, origin >> 4, 2, 4}) device.cl.argInt(legacyColumns, at++, v);
                    device.cl.argMem(legacyColumns, at, buffers[25]); long event = device.cl.launch(device.queue, legacyColumns, 64, 64);
                    at = 0; for (int i = 0; i < 5; i++) device.cl.argMem(legacyBiome, at++, buffers[i]);
                    for (int i : new int[]{origin >> 2, origin >> 2, 9, 9}) device.cl.argInt(legacyBiome, at++, i);
                    for (int i : new int[]{7, 8, 9, 10, 27, 15}) device.cl.argMem(legacyBiome, at++, buffers[i]);
                    for (int i : new int[]{origin >> 4, origin >> 4, 2, 4}) device.cl.argInt(legacyBiome, at++, i);
                    for (int i : new int[]{5, 23, 25}) device.cl.argMem(legacyBiome, at++, buffers[i]); device.cl.argInt(legacyBiome, at++, capacity);
                    if (data.plan().regions) { device.cl.argMem(legacyBiome, at++, buffers[12]); device.cl.argInt(legacyBiome, at++, data.roots().length);
                        for (int i : new int[]{13, 14, 17}) device.cl.argMem(legacyBiome, at++, buffers[i]); }
                    if (data.plan().targets) device.cl.argMem(legacyBiome, at++, buffers[19]);
                    if (data.plan().hand) { device.cl.argMem(legacyBiome, at++, buffers[11]); device.cl.argMem(legacyBiome, at, buffers[21]); }
                    device.cl.releaseEvent(device.cl.launch(device.queue, legacyBiome, ClimateFixture.QUARTS, 64));
                    device.cl.releaseEvent(stage.climate(device.sideQueue, buffers[4], buffers[6], buffers[26], origin >> 2, origin >> 2, 9, 9, origin >> 4, origin >> 4, 2, event));
                    device.cl.releaseEvent(stage.biome(device.sideQueue, buffers[4], buffers[6], buffers[14], buffers[16], buffers[18], buffers[20], buffers[22], buffers[24], buffers[26],
                        capacity, origin >> 2, origin >> 2, 9, 9, origin >> 4, origin >> 4, 2, 0));
                    device.cl.finish(device.sideQueue); device.cl.releaseEvent(event);
                    var expected = ClimateFixture.expected(data, origin);
                    long[] actualColumns = readLongs(buffers[6], columns.length); assertArrayEquals(readLongs(buffers[5], columns.length), actualColumns);
                    for (int i = 0; i < actualColumns.length; i++) assertEquals(Double.doubleToRawLongBits(expected.columns()[i]), actualColumns[i], "column=" + i);
                    int[][] expectedOutputs = {expected.biomes(), expected.fallbacks(), expected.targets(), expected.hand()};
                    for (int pair = 0; pair < 4; pair++) {
                        int[] actual = readInts(buffers[16 + pair * 2], expectedOutputs[pair].length);
                        assertArrayEquals(readInts(buffers[15 + pair * 2], actual.length), actual, "manual pair=" + pair + " origin=" + origin);
                        assertArrayEquals(expectedOutputs[pair], actual, "oracle pair=" + pair + " origin=" + origin);
                    }
                    int[] actualCounts = readInts(buffers[26], counts.length); assertArrayEquals(readInts(buffers[25], counts.length), actualCounts);
                    assertEquals(987, actualCounts[1]); assertEquals(987, actualCounts[2]);
                    ClimateFixture.verifyTies(expected, readLongs(buffers[24], ties.length), actualCounts[0], capacity);
                    ClimateFixture.verifyTies(expected, readLongs(buffers[23], ties.length), actualCounts[0], capacity);
                }
                stage.close(); stage.close(); assertThrows(IllegalStateException.class, stage::climateHandle); assertThrows(IllegalStateException.class, stage::biomeHandle);
                assertEquals(memoryBefore + 28, LIVE_MEMORY.size()); assertEquals(programsBefore + 1, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore + 2, LIVE_KERNELS.size());
            }
        } finally {
            if (legacyColumns != 0) device.cl.releaseKernel(legacyColumns); if (legacyBiome != 0) device.cl.releaseKernel(legacyBiome); if (program != 0) device.cl.releaseProgram(program);
            for (long buffer : buffers) if (buffer != 0) device.cl.releaseMem(buffer);
        }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** @param allocation one-based failed noise/spline table allocation */
    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    void climateStage_failedUpload_releasesOwnedResources(int allocation) {
        var data = ClimateFixture.create(7); int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        FAIL_ALLOCATION.set(allocation);
        try { assertThrows(IllegalStateException.class, () -> new JavaToGpuClimateProgram(device, data.plan(), data.specs(), List.of(), data.counts().length, data.roots().length)); }
        finally { FAIL_ALLOCATION.set(0); }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** @param allocation one-based failing certified block table upload */
    @ParameterizedTest @ValueSource(ints = {1, 2, 3})
    void certifiedBlockStage_failedUpload_rollsBackNativeObjects(int allocation) {
        var data = BlockFixture.create(false);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size(); FAIL_ALLOCATION.set(allocation);
        try { assertThrows(IllegalStateException.class, () -> new JavaToGpuCertifiedBlockProgram(device, data.plan(), List.of(), List.of(), false, false)); }
        finally { FAIL_ALLOCATION.set(0); }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /** @param allocation one-based failing primitive table upload; all prior native resources must be released */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void certifiedCornerStage_failedTableUpload_rollsBackNativeObjects(int allocation) {
        var data = CertifiedFixture.create(false);
        int memoryBefore = LIVE_MEMORY.size(), programsBefore = LIVE_PROGRAMS.size(), kernelsBefore = LIVE_KERNELS.size();
        FAIL_ALLOCATION.set(allocation);
        try { assertThrows(IllegalStateException.class, () -> new JavaToGpuCertifiedCornerProgram(device, data.plan(), data.specs(), data.blended(), false)); }
        finally { FAIL_ALLOCATION.set(0); }
        assertEquals(memoryBefore, LIVE_MEMORY.size()); assertEquals(programsBefore, LIVE_PROGRAMS.size()); assertEquals(kernelsBefore, LIVE_KERNELS.size());
    }

    /**
     * Reads native long words, retaining their raw signed bit patterns.
     * @param buffer borrowed device buffer
     * @param count word count
     * @return independent host words
     */
    private static long[] readLongs(long buffer, int count) {
        ByteBuffer output = GpuWorldgen.direct(count * 8);
        device.cl.releaseEvent(device.cl.read(device.queue, buffer, true, 0, output));
        long[] values = new long[count]; output.asLongBuffer().get(values);
        return values;
    }

    /** Struct returns, GlobalDoublePtr base offsets and explicit FMA must also work on the actual driver. */
    @Test
    void deviceLibrary_structPointerAndFma_preservesJvmValues() {
        var artifact = compile(JavaToGpuCompilerTest.unit("values", "([D[D)V"));
        double[] input = {999, 0, -0.0, -2, 0.125, Double.MIN_VALUE, 1.0e100};
        int n = input.length - 1;
        long in = 0, out = 0;
        try (var program = new JavaToGpuProgram(device, artifact)) {
            in = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(input));
            out = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, n * 8L);
            var kernel = program.kernel("values");
            kernel.buffer(0, out, n); kernel.buffer(1, in, input.length);
            device.cl.releaseEvent(kernel.launch(device.queue, n, 64));
            ByteBuffer result = GpuWorldgen.direct(n * 8);
            device.cl.read(device.queue, out, true, 0, result);
            for (int i = 0; i < n; i++) {
                double value = input[i + 1];
                assertEquals(Double.doubleToRawLongBits(value + Math.fma(value, value, 1.0) + 2),
                    Double.doubleToRawLongBits(result.getDouble(i * 8)));
            }
        } finally {
            device.cl.releaseMem(in); device.cl.releaseMem(out);
        }
    }
}
