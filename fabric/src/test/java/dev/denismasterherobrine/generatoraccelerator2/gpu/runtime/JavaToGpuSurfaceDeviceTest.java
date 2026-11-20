package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.*;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.lang.reflect.Proxy;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.*;
import dev.denismasterherobrine.generatoraccelerator2.surface.SurfaceHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.SurfaceExtern;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.SurfaceEval;
import dev.denismasterherobrine.generatoraccelerator2.surface.compile.Ir;
import net.minecraft.util.KeyDispatchDataCodec;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Real-driver comparison of every surface buffer against the previous production OpenCL. */
@EnabledIfSystemProperty(named = "ga2.gpu", matches = "true")
class JavaToGpuSurfaceDeviceTest {
    /** Existing runtime context and queues shared by the comparisons. */
    private static GpuDevice device;
    /** Live allocations observed through the real binding. */
    private static final Set<Long> LIVE_MEMORY = ConcurrentHashMap.newKeySet(), LIVE_PROGRAMS = ConcurrentHashMap.newKeySet(), LIVE_KERNELS = ConcurrentHashMap.newKeySet();
    /** Table-allocation failure countdown; zero disables injection. */
    private static final AtomicInteger FAIL_TABLE = new AtomicInteger();
    /** Opens the production native binding and a FP64-capable device. */
    @BeforeAll static void open() throws Exception {
        SurfaceExtern.register((SurfaceExtern.RuleLowering) (source, ctx) ->
            source instanceof CompatRuleSource r ? ctx.extern(new CompatRule(r.bands())) : null);
        SurfaceExtern.register((SurfaceExtern.CondLowering) (source, ctx) ->
            source instanceof CompatConditionSource c ? ctx.extern(new CompatCondition(c.noise())) : null);
        var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
        ClApi observed = (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, (proxy, method, args) -> {
            if (method.getName().equals("createBuffer") && FAIL_TABLE.get() > 0 && FAIL_TABLE.decrementAndGet() == 0)
                throw new IllegalStateException("Injected surface table allocation failure");
            try {
                Object result = method.invoke(loaded.api(), args);
                switch (method.getName()) {
                    case "createBuffer" -> LIVE_MEMORY.add((Long) result);
                    case "releaseMem" -> LIVE_MEMORY.remove((Long) args[0]);
                    case "createKernel" -> LIVE_KERNELS.add((Long) result);
                    case "releaseKernel" -> LIVE_KERNELS.remove((Long) args[0]);
                    case "buildProgram", "buildProgramFromBinary" -> LIVE_PROGRAMS.add((Long) result);
                    case "releaseProgram" -> LIVE_PROGRAMS.remove((Long) args[0]);
                }
                return result;
            } catch (InvocationTargetException e) { throw e.getCause(); }
        });
        var info = observed.devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
        device = GpuRuntime.open(new ClLoader.Loaded(observed, loaded.description()), info);
    }
    /** Every stage must release program, kernel and device-buffer allocations after success or failure. */
    @AfterEach void noLeaks() { assertEquals(Set.of(), LIVE_MEMORY); assertEquals(Set.of(), LIVE_KERNELS); assertEquals(Set.of(), LIVE_PROGRAMS); }
    /** Releases the device after all caller-owned buffers/programs. */
    @AfterAll static void close() throws Exception {
        if (device != null) {
            device.close();
            var done = new java.util.concurrent.CompletableFuture<Void>();
            device.submit(() -> done.complete(null));
            done.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    /** @param scenario 0 original rules, 1 mixed vanilla rules, 2 air-fallback, 3 primitive compat externs */
    @ParameterizedTest @ValueSource(ints = {0, 1, 2, 3})
    void allStages_realRulesAndMixedColumns_matchLegacy(int scenario) {
        var w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 521389L + scenario);
        var settings = w.settings;
        if (scenario != 0) {
            SurfaceRules.RuleSource rule = scenario == 3 ? SurfaceRules.sequence(
                    SurfaceRules.ifTrue(new CompatConditionSource(false), SurfaceRules.ifTrue(new CompatConditionSource(true), new CompatRuleSource(false))),
                    new CompatRuleSource(true))
                : scenario == 2 ? SurfaceRules.state(Blocks.AIR.defaultBlockState())
                : SurfaceRules.sequence(
                    SurfaceRules.ifTrue(SurfaceRules.verticalGradient("ga2test", VerticalAnchor.absolute(-62), VerticalAnchor.absolute(-40)),
                        SurfaceRules.state(Blocks.BEDROCK.defaultBlockState())),
                    SurfaceRules.ifTrue(SurfaceRules.temperature(), SurfaceRules.state(Blocks.SNOW_BLOCK.defaultBlockState())),
                    SurfaceRules.ifTrue(SurfaceRules.waterBlockCheck(-1, 0), SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(Blocks.GRASS_BLOCK.defaultBlockState()))),
                    SurfaceRules.ifTrue(SurfaceRules.steep(), SurfaceRules.state(Blocks.GRAVEL.defaultBlockState())),
                    SurfaceRules.ifTrue(SurfaceRules.ON_CEILING, SurfaceRules.state(Blocks.SANDSTONE.defaultBlockState())),
                    SurfaceRules.bandlands());
            settings = new NoiseGeneratorSettings(settings.noiseSettings(), settings.defaultBlock(), settings.defaultFluid(), settings.noiseRouter(), rule,
                settings.spawnTarget(), settings.seaLevel(), settings.disableMobGeneration(), settings.aquifersEnabled(), settings.oreVeinsEnabled(), false);
        }
        var ns = settings.noiseSettings();
        var states = List.of(Blocks.AIR.defaultBlockState(), settings.defaultBlock(), settings.defaultFluid());
        var biomes = List.copyOf(w.biomeSource.possibleBiomes());
        var spec = new SurfaceSpec(w.generator, settings, w.randomState, states, biomes, w.seed, ns.minY(), ns.height(), w.heights);
        spec.specBase = 0;
        Map<String, Node> router = new LinkedHashMap<>();
        for (String key : List.of("temperature", "vegetation", "continents", "erosion", "depth", "ridges", "initial_density_without_jaggedness", "fluid_level_floodedness", "fluid_level_spread", "lava", "barrier", "vein_toggle", "vein_ridged", "vein_gap"))
            router.put(key, new Node.Const(0));
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, spec.noiseSpecs, List.of(), List.of(), new Node.Const(1), router, 4, 8, ns.minY(), ns.height(), settings.seaLevel());
        emitter.aquifers = false; emitter.veins = false;
        emitter.extra = e -> spec.source(e.commonArgs(), "", e.commonInit(), 32);
        String source = ProgramParts.only(emitter.source(), List.of("k_sunpack", "k_sbuild", "k_spack", "k_sheights"));
        var cl = device.cl;
        long manual = cl.buildProgram(device.context, device.info.device(), source, "-cl-std=CL1.2 -cl-fp32-correctly-rounded-divide-sqrt", new StringBuilder());
        long[] kernels = new long[4];
        List<Long> memory = new ArrayList<>();
        try (var java = new JavaToGpuSurfaceProgram(device, spec.javaPlan())) {
            String[] names = {"k_sunpack", "k_sbuild", "k_spack", "k_sheights"};
            for (int i = 0; i < 4; i++) kernels[i] = cl.createKernel(manual, names[i]);
            long perm = buffer(memory, GpuWorldgen.bytes(emitter.permTable()));
            long od = buffer(memory, GpuWorldgen.doubles(emitter.od)), oi = buffer(memory, GpuWorldgen.ints(emitter.oi));
            long of = buffer(memory, GpuWorldgen.floats(emitter.of)), table = buffer(memory, GpuWorldgen.ints(spec.table));
            int height = ns.height(), chunks = 3, sections = chunks * height / 16;
            for (int origin : new int[] {0, -3000000, 28000000}) {
                int[] meta = new int[sections * 32], tops = new int[chunks * 256], cpar = new int[chunks * 8];
                long[] words = new long[sections * 256];
                char[] window = new char[chunks * spec.windowInts];
                for (int li = 0; li < chunks; li++) {
                    cpar[li * 8] = (origin >> 4) + li; cpar[li * 8 + 1] = -(origin >> 4) - li;
                    Arrays.fill(cpar, li * 8 + 2, li * 8 + 6, 64);
                    for (int col = 0; col < 256; col++) tops[li * 256 + col] = 70 + col % 17;
                    for (int i = 0; i < spec.windowInts; i++) window[li * spec.windowInts + i] = (char) ((i * 37 + li) % biomes.size());
                }
                for (int sec = 0; sec < sections; sec++) {
                    meta[sec * 32] = 3; meta[sec * 32 + 1] = 1; meta[sec * 32 + 2] = 2;
                    int sy = (sec % (height / 16)) * 16 + ns.minY();
                    for (int index = 0; index < 4096; index++) {
                        int y = sy + (index >> 8), x = index & 15, z = (index >> 4) & 15;
                        int id = y > 68 + ((x * 13 + z) % 17) ? (y < 78 ? 2 : 0) : (y > -30 && y < -24 ? 0 : 1);
                        words[sec * 256 + (index >> 4)] |= (long) id << ((index & 15) * 4);
                    }
                }
                ByteBuffer wb = GpuWorldgen.direct(window.length * 2); wb.asCharBuffer().put(window);
                long inStore = buffer(memory, GpuWorldgen.longs(words)), inMeta = buffer(memory, GpuWorldgen.ints(meta));
                long inTops = buffer(memory, GpuWorldgen.ints(tops)), inWin = buffer(memory, wb), inCpar = buffer(memory, GpuWorldgen.ints(cpar));
                long[][] outputs = new long[2][];
                byte[][] expected = null;
                for (int backend = 0; backend < 2; backend++) {
                    int[] bytes = {chunks * 256 * height * 2, chunks * 256 * height * 2, chunks * 4, sections * 512 * 8, sections * 514 * 4, sections * 64 * 8, chunks * 512 * 4};
                    long[] out = outputs[backend] = new long[bytes.length];
                    for (int i = 0; i < bytes.length; i++) out[i] = buffer(memory, GpuWorldgen.direct(bytes[i] + 16));
                    long q = device.queue;
                    if (backend == 0) {
                        bind(kernels[0], inStore, inMeta); cl.argInt(kernels[0], 2, chunks); cl.argMem(kernels[0], 3, out[0]); cl.argMem(kernels[0], 4, out[1]);
                        cl.releaseEvent(cl.launch(q, kernels[0], (long) chunks * 256 * height, 128));
                        bind(kernels[1], perm, od, oi, of, of);
                        int[] scalars = {0, 0, 1, 1}; for (int i = 0; i < 4; i++) cl.argInt(kernels[1], 5 + i, scalars[i]);
                        long[] inputs = {out[0], inTops, inWin, inCpar, table, out[2]};
                        for (int i = 0; i < inputs.length; i++) cl.argMem(kernels[1], 9 + i, inputs[i]); cl.argInt(kernels[1], 15, chunks);
                        cl.releaseEvent(cl.launch(q, kernels[1], chunks * 256L, 64));
                        bind(kernels[2], out[1], out[0], inMeta); cl.argInt(kernels[2], 3, chunks);
                        for (int i = 3; i <= 5; i++) cl.argMem(kernels[2], i + 1, out[i]);
                        cl.releaseEvent(cl.launch(q, kernels[2], sections * 256L, 256));
                        cl.argMem(kernels[3], 0, out[0]); cl.argInt(kernels[3], 1, chunks); cl.argMem(kernels[3], 2, out[6]);
                        cl.releaseEvent(cl.launch(q, kernels[3], chunks * 256L, 64));
                    } else {
                        cl.releaseEvent(java.unpack(q, chunks, inStore, inMeta, out[0], out[1]));
                        long samples = buffer(memory, GpuWorldgen.direct((int) java.columnNoiseBytes(chunks)));
                        cl.releaseEvent(java.noise(q, chunks, inTops, inWin, inCpar, samples));
                        cl.releaseEvent(java.build(q, chunks, out[0], inTops, inWin, inCpar, out[2], samples));
                        cl.releaseEvent(java.pack(q, chunks, out[1], out[0], inMeta, out[3], out[4], out[5]));
                        cl.releaseEvent(java.heights(q, chunks, out[0], out[6]));
                    }
                    byte[][] actual = new byte[bytes.length][];
                    for (int i = 0; i < bytes.length; i++) {
                        ByteBuffer data = GpuWorldgen.direct(bytes[i] + 16);
                        cl.releaseEvent(cl.read(q, out[i], true, 0, data)); actual[i] = new byte[bytes[i] + 16]; data.get(actual[i]);
                    }
                    if (backend == 0) expected = actual;
                    else for (int i = 0; i < bytes.length; i++) assertArrayEquals(expected[i], actual[i], "scenario=" + scenario + " origin=" + origin + " buffer=" + i);
                }
            }
        } finally {
            cl.finish(device.queue);
            for (long mem : memory) cl.releaseMem(mem);
            for (long kernel : kernels) if (kernel != 0) cl.releaseKernel(kernel);
            cl.releaseProgram(manual);
        }
    }

    /** @param bands whether this stand-in returns a scaled band rather than one constant state */
    private record CompatRuleSource(boolean bands) implements SurfaceRules.RuleSource {
        /** @return no codec: this fixture is lowered directly */
        @Override public KeyDispatchDataCodec<? extends SurfaceRules.RuleSource> codec() { throw new UnsupportedOperationException("fixture"); }
        /** @param context unused CPU context @return fixture has no CPU execution path */
        @Override public SurfaceRules.SurfaceRule apply(SurfaceRules.Context context) { throw new UnsupportedOperationException("fixture"); }
    }

    /** @param noise true for spatial noise, false for the seed-dependent draw table */
    private record CompatConditionSource(boolean noise) implements SurfaceRules.ConditionSource {
        /** @return no codec: this fixture is lowered directly */
        @Override public KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() { throw new UnsupportedOperationException("fixture"); }
        /** @param context unused CPU context @return fixture has no CPU execution path */
        @Override public SurfaceRules.Condition apply(SurfaceRules.Context context) { throw new UnsupportedOperationException("fixture"); }
    }

    /** @param bands whether to execute the exact scaled-secondary/floorMod band form used by compat */
    private record CompatRule(boolean bands) implements SurfaceExtern.Rule, SurfaceExtern.Gpu {
        /** @param eval unused CPU context @return unused CPU stand-in state */
        @Override public BlockState apply(SurfaceEval eval) { return Blocks.STONE.defaultBlockState(); }
        /** @param setup registry @return slot of modulus and band ids */
        private int table(SurfaceExtern.GpuSetup setup) {
            return setup.table(new int[] {3, setup.state(Blocks.RED_TERRACOTTA.defaultBlockState()),
                setup.state(Blocks.ORANGE_TERRACOTTA.defaultBlockState()), setup.state(Blocks.WHITE_TERRACOTTA.defaultBlockState())});
        }
        /** @param setup registry @return independent legacy CL expression */
        @Override public String gpu(SurfaceExtern.GpuSetup setup) {
            if (!bands) return "return " + setup.state(Blocks.GOLD_BLOCK.defaultBlockState()) + ";";
            int slot = table(setup);
            return "{ double bn = nn(s->c,SN_SECONDARY,(double)((float)s->x * 0.125f),0.0,(double)((float)s->z * 0.125f))*7.0;"
                + " int t=SF_EXT(" + slot + "); long i=((long)s->y+sf_round(bn))%(long)s->sp[t]; if(i<0)i+=s->sp[t]; return s->sp[t+1+(int)i]; }";
        }
        /** @param setup registry @return typed operation matching the supported compat provider */
        @Override public SurfaceExtern.JavaForm javaGpu(SurfaceExtern.GpuSetup setup) {
            return bands ? new SurfaceExtern.JavaForm(1, table(setup), 7, 0.125f, 0, 0)
                : new SurfaceExtern.JavaForm(0, setup.state(Blocks.GOLD_BLOCK.defaultBlockState()), 0, 0, 0, 0);
        }
    }

    /** @param noise whether to sample the block Y rather than read the weighted column-draw table */
    private record CompatCondition(boolean noise) implements SurfaceExtern.Cond, SurfaceExtern.Gpu {
        /** @param eval unused CPU context @return unused CPU fixture result */
        @Override public boolean test(SurfaceEval eval) { return false; }
        /** @return block scope for spatial noise, column scope for draws */
        @Override public Ir.Scope scope() { return noise ? Ir.Scope.BLOCK : Ir.Scope.COLUMN; }
        /** @param setup registry @return weighted draw table slot */
        private int table(SurfaceExtern.GpuSetup setup) {
            int[] draws = new int[256]; for (int i = 0; i < draws.length; i++) draws[i] = i & 1;
            return setup.table(draws);
        }
        /** @param setup registry @return independent legacy GPU condition */
        @Override public String gpu(SurfaceExtern.GpuSetup setup) {
            if (!noise) return "s->sp[SF_EXT(" + table(setup) + ")+(s->x&15)*16+(s->z&15)]==1";
            return "sf_between(" + setup.noise(setup.randomState().getOrCreateNoise(Noises.SURFACE_SECONDARY),
                "(double)s->x", "(double)s->y", "(double)s->z") + ", -0.2, 0.3)";
        }
        /** @param setup registry @return typed condition matching the supported compat provider */
        @Override public SurfaceExtern.JavaForm javaGpu(SurfaceExtern.GpuSetup setup) {
            return noise ? new SurfaceExtern.JavaForm(3, setup.noiseIndex(setup.randomState().getOrCreateNoise(Noises.SURFACE_SECONDARY)), 0, 0, -0.2, 0.3)
                : new SurfaceExtern.JavaForm(2, table(setup), 1, 0, 0, 0);
        }
    }

    /** @param memory allocation ledger
     * @param data initialized contents
     * @return owned OpenCL memory handle
     */
    private static long buffer(List<Long> memory, ByteBuffer data) {
        long result = device.cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, data); memory.add(result); return result;
    }
    /** @param kernel legacy kernel
     * @param buffers leading memory arguments
     */
    private static void bind(long kernel, long... buffers) {
        for (int i = 0; i < buffers.length; i++) device.cl.argMem(kernel, i, buffers[i]);
    }

    /** Partial table uploads roll back all native objects, and repeated successful close is idempotent. */
    @Test void construction_partialAllocationFailure_releasesAllOwnedResources() {
        var w = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 12345);
        var ns = w.settings.noiseSettings();
        var spec = new SurfaceSpec(w.generator, w.settings, w.randomState,
            List.of(Blocks.AIR.defaultBlockState(), w.settings.defaultBlock(), w.settings.defaultFluid()),
            List.copyOf(w.biomeSource.possibleBiomes()), w.seed, ns.minY(), ns.height(), w.heights);
        var plan = spec.javaPlan();
        for (int i = 1; i <= 7; i++) {
            FAIL_TABLE.set(i);
            try { assertThrows(IllegalStateException.class, () -> new JavaToGpuSurfaceProgram(device, plan)); }
            finally { FAIL_TABLE.set(0); }
            noLeaks();
        }
        var stage = new JavaToGpuSurfaceProgram(device, plan);
        assertThrows(IllegalArgumentException.class, () -> stage.unpack(device.queue, 0, 0, 0, 0, 0));
        assertThrows(ArithmeticException.class, () -> stage.heights(device.queue, Integer.MAX_VALUE, 0, 0));
        stage.close(); stage.close();
        assertThrows(IllegalStateException.class, () -> stage.heights(device.queue, 1, 0, 0));
    }

    /** Real work-group CAS and both resize paths preserve unsigned ids past 32767, exact palette order and bounded writes. */
    @Test void palette_resizesAndUnsignedIds_matchIndependentCpuReplay() {
        var cl = device.cl;
        var artifact = JavaToGpuCompiler.compileForDevice(SurfaceSectionKernelTest.unit("pack", "([C[C[I[B[J[I[JII)V"),
            device.info, cl.limits(device.info.device()));
        List<Long> allocated = new ArrayList<>();
        try (var program = new JavaToGpuProgram(device, artifact)) {
            var kernel = program.kernel("pack");
            for (int states : new int[] {8, 17, 40, 80, 270}) for (int parallel = 0; parallel <= 1; parallel++) {
                char[] before = new char[4096], after = new char[4096]; Arrays.fill(before, (char) 1);
                Random random = new Random(887392);
                for (int i = 0; i < after.length; i++) {
                    int state = 1 + random.nextInt(states);
                    after[i] = (char) (state == 1 ? 1 : state == states ? 65535 : 32768 + state);
                }
                byte[] flags = new byte[65536];
                for (int i = 0; i < flags.length; i++) flags[i] = (byte) (i % 5 == 0 ? 7 : 3);
                var expected = SurfaceSectionKernelTest.expected(before, after, flags);
                ByteBuffer ba = GpuWorldgen.direct(8192), bf = GpuWorldgen.direct(8192);
                ba.asCharBuffer().put(before); bf.asCharBuffer().put(after);
                int[] meta = new int[32]; meta[0] = 2; meta[1] = 1;
                long[] words = new long[515], marks = new long[67]; int[] output = new int[517];
                Arrays.fill(words, 999L); Arrays.fill(marks, 999L); Arrays.fill(output, 999);
                long[] mem = {buffer(allocated, ba), buffer(allocated, bf), buffer(allocated, GpuWorldgen.ints(meta)),
                    buffer(allocated, GpuWorldgen.bytes(flags)), buffer(allocated, GpuWorldgen.longs(words)),
                    buffer(allocated, GpuWorldgen.ints(output)), buffer(allocated, GpuWorldgen.longs(marks))};
                int[] lengths = {4096, 4096, 32, 65536, 512, 514, 64};
                for (int i = 0; i < mem.length; i++) kernel.buffer(i, mem[i], lengths[i]);
                kernel.i32(7, 16); kernel.i32(8, parallel);
                cl.releaseEvent(kernel.launch(device.queue, 256, 256));
                ByteBuffer om = GpuWorldgen.direct(517 * 4), os = GpuWorldgen.direct(515 * 8), ok = GpuWorldgen.direct(67 * 8);
                cl.read(device.queue, mem[4], true, 0, os); cl.read(device.queue, mem[5], true, 0, om); cl.read(device.queue, mem[6], true, 0, ok);
                om.asIntBuffer().get(output); os.asLongBuffer().get(words); ok.asLongBuffer().get(marks);
                assertEquals(expected.meta()[0], output[0]);
                if (output[0] > 0) {
                    assertEquals(expected.meta()[1], output[1]);
                    for (int i = 0; i < output[0]; i++) {
                        assertEquals(expected.meta()[i + 2], output[i + 2]);
                        assertEquals(expected.meta()[i + 258], output[i + 258]);
                    }
                    assertArrayEquals(expected.words(), Arrays.copyOf(words, expected.words().length));
                }
                assertArrayEquals(expected.marks(), Arrays.copyOf(marks, 64));
                assertEquals(999, output[514]); assertEquals(999L, words[512]); assertEquals(999L, marks[64]);
                for (long memory : allocated) cl.releaseMem(memory);
                allocated.clear();
            }
        } finally { for (long memory : allocated) cl.releaseMem(memory); }
    }

    /**
     * The production pinned-buffer dispatcher builds real filled chunks, then every state and heightmap is compared with vanilla.
     * @param seed independent world seed
     */
    @ParameterizedTest @ValueSource(longs = {12345, -559038737L})
    void batch_realFilledChunks_matchesVanilla(long seed) throws Exception {
        int built = 0;
        for (int[] at : new int[][] {{0, 0}, {37, -12}, {-80, 55}, {611, -313}}) {
            var site = TerrainHarness.site(TerrainHarness.Preset.OVERWORLD, seed, at[0], at[1]);
            var w = site.world; var chunk = site.center(); var expected = site.center();
            SurfaceHooks.runVanilla(() -> TerrainHarness.vanillaSurface(site, expected));
            int height = w.settings.noiseSettings().height(), minY = w.settings.noiseSettings().minY(), sections = height / 16;
            List<BlockState> base = new ArrayList<>(List.of(Blocks.AIR.defaultBlockState(), w.settings.defaultBlock(), w.settings.defaultFluid()));
            long[][] words = new long[sections][256]; int[] meta = new int[sections * 32], tops = new int[256];
            for (int section = 0; section < sections; section++) {
                List<BlockState> palette = new ArrayList<>(List.of(Blocks.AIR.defaultBlockState()));
                var src = chunk.getSection(section);
                for (int i = 0; i < 4096; i++) {
                    var state = src.getBlockState(i & 15, i >> 8, (i >> 4) & 15);
                    int pi = palette.indexOf(state);
                    if (pi < 0) { pi = palette.size(); palette.add(state); }
                    if (!base.contains(state)) base.add(state);
                    assertTrue(pi < 16, "noise section outside input ABI");
                    words[section][i >> 4] |= (long) pi << ((i & 15) * 4);
                }
                meta[section * 32] = palette.size();
                for (int i = 1; i < palette.size(); i++) meta[section * 32 + i] = base.indexOf(palette.get(i));
            }
            var biomes = List.copyOf(w.biomeSource.possibleBiomes());
            var spec = new SurfaceSpec(w.generator, w.settings, w.randomState, base, biomes, seed, minY, height, w.heights);
            short[] win = new short[spec.windowInts];
            var source = site.regionBiomes(chunk);
            for (int y = 0; y < spec.quartsY; y++) for (int z = 0; z < 6; z++) for (int x = 0; x < 6; x++) {
                Holder<net.minecraft.world.level.biome.Biome> biome = source.getNoiseBiome(at[0] * 4 - 1 + x, (minY >> 2) + y, at[1] * 4 - 1 + z);
                win[(y * 6 + z) * 6 + x] = (short) biomes.indexOf(biome);
            }
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) tops[x * 16 + z] = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 1;
            var noise = w.noiseChunk(chunk); int bx = at[0] * 16, bz = at[1] * 16;
            int[] cp = {at[0], at[1], noise.preliminarySurfaceLevel(bx, bz), noise.preliminarySurfaceLevel(bx + 16, bz),
                noise.preliminarySurfaceLevel(bx, bz + 16), noise.preliminarySurfaceLevel(bx + 16, bz + 16), 0, 0};
            var program = new JavaToGpuSurfaceProgram(device, spec.javaPlan());
            var batches = new SurfaceBatches(device.cl, device.context, device.queue, device.hostQueue, program, spec, height, () -> {});
            try {
                var future = batches.submit(chunk.getPos(), words, meta, tops, win, cp);
                batches.pump(System.nanoTime()); device.cl.finish(device.queue); batches.pump(System.nanoTime());
                var result = future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                if (result.cpu()) continue;
                built++;
                var pos = new BlockPos.MutableBlockPos();
                for (int y = minY; y < minY + height; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    int section = (y - minY) >> 4, i = ((y & 15) << 8) | (z << 4) | x;
                    BlockState state;
                    if (result.palettes()[section] == null) state = chunk.getSection(section).getBlockState(x, y & 15, z);
                    else {
                        int bits = result.bits()[section], perWord = 64 / bits;
                        int pi = (int) (result.storage()[section][i / perWord] >>> ((i % perWord) * bits)) & ((1 << bits) - 1);
                        state = spec.states.get(result.palettes()[section][pi]);
                    }
                    pos.set(x, y, z);
                    assertEquals(expected.getBlockState(pos), state, "seed=" + seed + " chunk=" + chunk.getPos() + " at=" + pos);
                }
                for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                    assertEquals(expected.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x, z) + 1, result.heights()[(x * 16 + z) * 2]);
                    assertEquals(expected.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) + 1, result.heights()[(x * 16 + z) * 2 + 1]);
                }
            } finally { device.cl.finish(device.queue); batches.close(); }
        }
        assertTrue(built > 0, "all test sites used CPU fallback");
        // the main queue records device times by default: the minute's batches have their queue wait and kernel time
        var minutes = dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceTimeline.RUN.lines(System.currentTimeMillis(), java.time.ZoneId.systemDefault());
        assertTrue(minutes.stream().anyMatch(l -> l.contains("queued on the device")), "no device times: " + minutes);
        System.out.println("JavaToGpu complete surface: seed=" + seed + " chunks=" + built + "\n" + String.join("\n", minutes));
    }
}
