package dev.denismasterherobrine.generatoraccelerator2.gpu;

import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;

import com.mojang.datafixers.util.Pair;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.LiquidRegions;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.LiquidRegionsTest;
import dev.denismasterherobrine.generatoraccelerator2.beardifier.EnhancedBeard;
import dev.denismasterherobrine.generatoraccelerator2.biome.ClimateSearch;
import dev.denismasterherobrine.generatoraccelerator2.biome.FlatClimateTree;
import dev.denismasterherobrine.generatoraccelerator2.biome.Ga2ClimateLeaf;
import dev.denismasterherobrine.generatoraccelerator2.biome.Ga2ClimateTree;
import dev.denismasterherobrine.generatoraccelerator2.chunkio.SectionWriter;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.LithostitchedFunctions;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.LithostitchedGpuBiomes;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FillHeights;
import dev.denismasterherobrine.generatoraccelerator2.features.HarnessWorld;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceInfo;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClLoader;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ClEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.Apply;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.BiomeHand;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.BiomeRegions;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.ChunkCompare;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuDevice;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuRuntime;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuWorldgen;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.SelfTest;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.GpuBiomeSourceInspectMixin;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.NoiseChunkSamplerInvoker;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleFunction;
import java.util.function.Supplier;
import dev.worldgen.lithostitched.impl.LithostitchedInternalHooks;
import dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.MixDensityFunction;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.SelectDensityFunction;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.ShiftDensityFunction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.InclusiveRange;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The production GPU path (gpu.cl's loader and binding, gpu.runtime's batches and apply step) against GA2's CPU path on whole chunks:
 * biomes, sections as stored, counters, heightmaps and marks. Chunks carry synthetic structures and lie across region borders and far
 * out. Throughput is measured separately by {@code GpuBackendPerformanceTest}. Certified fp32 (the default precision) is also checked block by block. Every
 * float density's bound must hold against the exact density. Decisions made on densities moved to the edge of their bounds must still
 * come out exact.
 * {@code gradlew test --tests "*GpuRuntimeTest*" -Dga2.gpu=true --no-configuration-cache [-Dga2.gpu.datapack=<dir>]
 * [-Dgeneratoraccelerator2.gpu.precision=fp64]}
 */
@EnabledIfSystemProperty(named = "ga2.gpu", matches = "true")
public class GpuRuntimeTest {
    private static void log(String fmt, Object... args) {
        System.out.println("[GpuRuntime] " + String.format(Locale.ROOT, fmt, args));
    }

    private static GpuDevice device;
    private static GpuProbe.Setup setup;

    private static synchronized GpuDevice device() throws Exception {
        if (device == null) {
            ClLoader.Loaded loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
            log("binding: %s", loaded.description());
            ClDeviceInfo info = loaded.api().devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
            device = GpuRuntime.open(loaded, info);
            log("device: %s", device.describe());
            String bad = SelfTest.arithmetic(device, Gpu.BUILD_OPTIONS);
            log("arithmetic: %s", bad.isEmpty() ? "every pattern bit-identical to Java" : bad);
        }
        return device;
    }

    private static synchronized GpuProbe.Setup setup() throws Exception {
        if (setup == null) {
            setup = GpuDatapack.setup(Long.getLong("ga2.gpu.seed", 1234567L));
        }
        return setup;
    }

    /** A dimension's GPU path. {@code precision} is the config's ({@code auto} or {@code fp64}). {@code defines} adds build options. */
    private static GpuWorldgen open(String name, String precision, String defines) throws Exception {
        return open(setup(), name, precision, defines);
    }

    /** As {@link #open(String, String, String)}, for the world of {@code s}. */
    private static GpuWorldgen open(GpuProbe.Setup s, String name, String precision, String defines) throws Exception {
        GpuDevice d = device();
        String old = System.getProperty("generatoraccelerator2.gpu.precision");
        System.setProperty("generatoraccelerator2.gpu.precision", precision);
        try {
            GpuWorldgen wg = GpuRuntime.worldgen(d, name, s.world.settings, s.world.randomState);
            wg.buildDefines = defines;
            long t0 = System.nanoTime();
            GpuRuntime.prepare(wg, s.world.biomeSource);
            d.addPump(wg);
            GpuRuntime.ready(wg);
            if ("javatogpu".equalsIgnoreCase(System.getProperty("generatoraccelerator2.gpu.codegen"))) {
                org.junit.jupiter.api.Assertions.assertEquals(0, wg.sourceChars, "Java backend must not generate a manual program");
                org.junit.jupiter.api.Assertions.assertFalse(wg.hasManualResources(), "Java backend must not allocate manual programs or legacy tables");
            }
            log("%s prepared in %.1f s: %s", name, (System.nanoTime() - t0) / 1e9, wg.status());
            return wg;
        } finally {
            if (old == null) {
                System.clearProperty("generatoraccelerator2.gpu.precision");
            } else {
                System.setProperty("generatoraccelerator2.gpu.precision", old);
            }
        }
    }

    private static GpuWorldgen.Beard beard(GpuWorldgen wg, Structures st, int cx, int cz) {
        List<Integer> p = new ArrayList<>();
        for (Beardifier.Rigid r : st.piecesFor(cx, cz)) {
            BoundingBox b = r.box();
            p.addAll(List.of(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ(), r.terrainAdjustment().ordinal(), r.groundLevelDelta()));
        }
        List<Integer> j = new ArrayList<>();
        for (JigsawJunction jj : st.junctionsFor(cx, cz)) {
            j.addAll(List.of(jj.getSourceX(), jj.getSourceGroundY(), jj.getSourceZ()));
        }
        // other mods' pieces, as GpuSteps.beard attaches them (tests set EnhancedBeard.testChunks)
        EnhancedBeard.Chunk enhanced = null;
        if (EnhancedBeard.testChunks != null) {
            enhanced = EnhancedBeard.testChunks.apply(new ChunkPos(cx, cz));
        }
        // the chunk's liquid-region table, as GpuSteps.beard attaches it (tests set LiquidRegions.testTables)
        int[] liquids = null;
        if (wg.liquidRegions) {
            LiquidRegions.Table t = LiquidRegions.table(
                LiquidRegions.regionsOf(setup.world.randomState), cx, cz);
            liquids = t == null ? null : LiquidRegions.gpu(t, wg.states);
        }
        int overrideId = -1;
        if (enhanced != null && enhanced.override() != null) {
            if (enhanced.override().overrideKind() == EnhancedBeard.OVERRIDE_SOLIDIFY) overrideId = ClEmitter.ID_STONE;
            else if (enhanced.override().overrideKind() == EnhancedBeard.OVERRIDE_REPLACE) {
                for (int state = 0; state < wg.states.length; state++) if (wg.states[state] == enhanced.override().overrideState()) { overrideId = state; break; }
                if (overrideId < 0) throw new AssertionError("Synthetic enhanced override has no GPU state id");
            }
        }
        return new GpuWorldgen.Beard(p.stream().mapToInt(Integer::intValue).toArray(), j.stream().mapToInt(Integer::intValue).toArray(), liquids, enhanced, overrideId);
    }

    /**
     * Other mods' terrain adaptation on the GPU ({@code beardifier.EnhancedBeard}): synthetic YUNG's API and Integrated API pieces and
     * junctions around every test origin, in the block kernels against GA2's CPU path, whose piece index adds the Java form of the
     * mods' density.
     */
    @Test
    void enhancedBeards() throws Exception {
        EnhancedBeard.Chunk chunk = syntheticEnhanced();
        EnhancedBeard.testChunks = pos -> chunk;
        try {
            String precision = System.getProperty("generatoraccelerator2.gpu.precision", "auto");
            GpuWorldgen wg = open("test-enhanced-" + precision, precision, System.getProperty("ga2.gpu.defines", ""));
            long chunks = exactness(wg, "enhanced beards, " + precision);
            if (chunks == 0) {
                throw new AssertionError("no chunk compared");
            }
        } finally {
            EnhancedBeard.testChunks = null;
        }
    }

    /** Pieces and junctions of both kinds near every origin {@link #exactness} uses, with kernels like the mods' (a Gaussian over the distance). */
    private static EnhancedBeard.Chunk syntheticEnhanced() {
        Random r = new Random(20261023L);
        var yung = new EnhancedBeard.Adaptation(
            EnhancedBeard.Kind.YUNG, 24, kernel(24, 6.0, r), 1, -1, false, false, false, 0, null);
        var yungCarve = new EnhancedBeard.Adaptation(
            EnhancedBeard.Kind.YUNG, 16, kernel(16, 4.0, r), -1, 0, false, false, false, 0, null);
        var integrated = new EnhancedBeard.Adaptation(
            EnhancedBeard.Kind.INTEGRATED, 20, kernel(20, 5.0, r), 0, 0, true, true, false, 0, null);
        var integratedUp = new EnhancedBeard.Adaptation(
            EnhancedBeard.Kind.INTEGRATED, 12, kernel(12, 3.0, r), 0, 0, true, false, true, 0, null);
        var kinds = new EnhancedBeard.Adaptation[] { yung, yungCarve, integrated, integratedUp, null };
        List<EnhancedBeard.Piece> pieces = new ArrayList<>();
        List<EnhancedBeard.Junction> junctions = new ArrayList<>();
        int[][] origins = { { -2, -2 }, { 5, 6 }, { -1953, 771 }, { 117187, -117187 }, { 1048574, 1048574 } };
        for (int[] o : origins) {
            int bx = o[0] * 16, bz = o[1] * 16;
            for (int i = 0; i < 6; i++) {
                int x0 = bx - 8 + r.nextInt(72), z0 = bz - 8 + r.nextInt(72), y0 = 40 + r.nextInt(50);
                pieces.add(new EnhancedBeard.Piece(x0, y0, z0, x0 + 4 + r.nextInt(12), y0 + 3 + r.nextInt(8),
                    z0 + 4 + r.nextInt(12), kinds[r.nextInt(kinds.length)]));
            }
            for (int i = 0; i < 3; i++) {
                junctions.add(new EnhancedBeard.Junction(bx + r.nextInt(64), 50 + r.nextInt(40), bz + r.nextInt(64),
                    kinds[r.nextInt(kinds.length - 1)]));
            }
        }
        // the same list for every chunk: the CPU's index asks by the block's chunk, the GPU by the request's chunk, and corners sit on both
        return new EnhancedBeard.Chunk(EnhancedBeard.Kind.YUNG,
            pieces, junctions, null);
    }

    private static float[] kernel(int size, double spread, Random r) {
        float[] k = new float[size * size * size];
        int rad = size / 2;
        for (int x = 0; x < size; x++) {
            for (int y = 0; y < size; y++) {
                for (int z = 0; z < size; z++) {
                    double d = (x - rad) * (x - rad) + (y - rad) * (y - rad) + (z - rad) * (z - rad);
                    k[z * size * size + x * size + y] = (float) Math.pow(Math.E, -d / (spread * spread)) * (0.5f + r.nextFloat());
                }
            }
        }
        return k;
    }

    /** The chunk's climate sampler, as the BIOMES step makes it for the quarts the GPU leaves to the CPU (ties). */
    private static Supplier<Climate.Sampler> tieSampler(ProtoChunk chunk, Beardifier beardifier) {
        return tieSampler(setup, chunk, beardifier);
    }

    private static Supplier<Climate.Sampler> tieSampler(GpuProbe.Setup s, ProtoChunk chunk, Beardifier beardifier) {
        return () -> ((NoiseChunkSamplerInvoker) chunk.getOrCreateNoiseChunk(
            c -> NoiseChunk.forChunk(c, s.world.randomState, beardifier, s.world.settings, s.world.fluidPicker,
                Blender.empty())))
            .ga2$cachedClimateSampler(s.world.randomState.router(), s.world.settings.spawnTarget());
    }

    /** 4x4 chunks at each origin (across region borders and far out), with synthetic structures, against GA2's CPU path. */
    private static long exactness(GpuWorldgen wg, String what) throws Exception {
        return exactness(setup(), wg, what);
    }

    /** As {@link #exactness(GpuWorldgen, String)}, for the world of {@code s}. */
    private static long exactness(GpuProbe.Setup s, GpuWorldgen wg, String what) throws Exception {
        int[][] origins = { { -2, -2 }, { 5, 6 }, { -1953, 771 }, { 117187, -117187 }, { 1048574, 1048574 } };
        // -Dga2.gpu.origins="x,z;x,z": other 4x4 origins (an in-game difference's place)
        String extra = System.getProperty("ga2.gpu.origins");
        if (extra != null) {
            origins = Arrays.stream(extra.split(";")).map(p -> Arrays.stream(p.trim().split(",")).mapToInt(Integer::parseInt).toArray())
                .toArray(int[][]::new);
        }
        long chunks = 0, ties = 0;
        long rc0 = GpuWorldgen.RECHECKED_CELLS.sum(), cc0 = GpuWorldgen.CERT_CELLS.sum();
        for (int[] o : origins) {
            Structures st = Structures.synthetic(99L + o[0], o[0], o[1], 4, 4, 128);
            List<CompletableFuture<GpuWorldgen.BiomeResult>> bf = new ArrayList<>();
            List<CompletableFuture<GpuWorldgen.NoiseResult>> nf = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    ChunkPos pos = new ChunkPos(o[0] + i, o[1] + j);
                    bf.add(wg.decidesBiomes() ? wg.biomes(pos) : CompletableFuture.completedFuture(null));
                    nf.add(wg.noise(pos, beard(wg, st, pos.x, pos.z)));
                }
            }
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    int cx = o[0] + i, cz = o[1] + j;
                    ProtoChunk gpu = s.world.emptyChunk(cx, cz);
                    GpuWorldgen.BiomeResult b = bf.get(i * 4 + j).get(120, TimeUnit.SECONDS);
                    if (b != null) {
                        ties += b.ties();
                        if (!Apply.biomes(wg, gpu, b, tieSampler(s, gpu, st.beardifierFor(cx, cz)))) {
                            throw new AssertionError("biomes not applicable");
                        }
                    }
                    GpuWorldgen.NoiseResult n = nf.get(i * 4 + j).get(120, TimeUnit.SECONDS);
                    if (n == null) {
                        throw new AssertionError("chunk " + cx + "," + cz + " handed to the CPU (recheck list overflow)");
                    }
                    if (!Apply.noise(wg, gpu, n)) {
                        throw new AssertionError("noise not applicable: section writes " + SectionWriter.ENABLED
                            + "/" + HookTargets.allowed(HookTargets.NOISE_SECTION_WRITES)
                            + ", fill heights " + FillHeights.ENABLED + ", fits " + Apply.fits(wg, gpu)
                            + ", sections " + gpu.getSections().length + ", meta[0] " + n.meta()[0]);
                    }
                    ProtoChunk cpu = GpuProbe.refChunk(s, cx, cz, st);
                    String diff = ChunkCompare.blocks(cpu, gpu);
                    if (diff == null && b != null) {
                        diff = ChunkCompare.biomes(cpu, gpu, b::tie);
                    }
                    if (diff == null && wg.javaToGpuTerrain()) {
                        var spec = wg.terrainSpec(() -> s.world.fluidPicker);
                        org.junit.jupiter.api.Assertions.assertNotNull(spec, "The migrated terrain fixture must support CPU terrain consumers");
                        org.junit.jupiter.api.Assertions.assertNotNull(n.terrain());
                        NoiseChunk cpuNoise = cpu.getOrCreateNoiseChunk(c -> NoiseChunk.forChunk(c, s.world.randomState,
                            st.beardifierFor(cx, cz), s.world.settings, s.world.fluidPicker, Blender.empty()));
                        diff = new GpuTerrain(spec, n.terrain(), cx, cz).compare(cpuNoise, s.world.randomState.aquiferRandom());
                    }
                    if (diff != null) {
                        // which side gives another answer when asked again (the GPU request alone, the CPU reference again)
                        ProtoChunk gpu2 = s.world.emptyChunk(cx, cz);
                        GpuWorldgen.NoiseResult n2 = wg.noise(new ChunkPos(cx, cz), beard(wg, st, cx, cz)).get(120, TimeUnit.SECONDS);
                        String g2 = n2 == null || !Apply.noise(wg, gpu2, n2) ? "not applicable" : String.valueOf(ChunkCompare.blocks(gpu, gpu2));
                        String c2 = String.valueOf(ChunkCompare.blocks(cpu, GpuProbe.refChunk(s, cx, cz, st)));
                        GpuProbe.Setup fresh = GpuDatapack.setup(Long.getLong("ga2.gpu.seed", 1234567L));
                        String c3 = String.valueOf(ChunkCompare.blocks(cpu, GpuProbe.refChunk(fresh, cx, cz, st)));
                        String g3 = String.valueOf(ChunkCompare.blocks(GpuProbe.refChunk(fresh, cx, cz, st), gpu));
                        throw new AssertionError(what + ": chunk " + cx + "," + cz + ": " + diff + " (CPU vs GPU); the GPU again: " + g2 + "; the CPU again: " + c2
                            + "; the CPU in a new world: " + c3 + "; that against the GPU: " + g3);
                    }
                    chunks++;
                }
            }
        }
        long rc = GpuWorldgen.RECHECKED_CELLS.sum() - rc0, cc = GpuWorldgen.CERT_CELLS.sum() - cc0;
        log("EXACT (%s): %d chunks with structures identical to GA2's CPU path (sections as stored, counters, heightmaps, marks%s; %d tie quarts asked on the CPU)%s",
            what, chunks, wg.decidesBiomes() ? ", biomes" : "", ties,
            cc > 0 ? String.format(Locale.ROOT, "; certified fp32: %,d of %,d cells rechecked in fp64 (%.4f%%)", rc, cc, 100.0 * rc / cc) : "");
        return chunks;
    }

    /**
     * Better Caves' liquid regions on the GPU ({@code aquifer.LiquidRegions}): synthetic tables applied in the block kernels, against
     * GA2's CPU path, whose aquifer fast path applies the same tables.
     */
    @Test
    void liquidRegions() throws Exception {
        LiquidRegions.testTables = LiquidRegionsTest::table;
        try {
            String precision = System.getProperty("generatoraccelerator2.gpu.precision", "auto");
            GpuWorldgen wg = open("test-liquids-" + precision, precision, System.getProperty("ga2.gpu.defines", ""));
            if (!wg.liquidRegions) {
                throw new AssertionError("the program does not apply liquid regions: " + wg.status());
            }
            long chunks = exactness(wg, "liquid regions, " + precision);
            if (chunks == 0) {
                throw new AssertionError("no chunk compared");
            }
        } finally {
            LiquidRegions.testTables = null;
        }
    }

    @Test
    void exactAndFast() throws Exception {
        String precision = System.getProperty("generatoraccelerator2.gpu.precision", "auto");
        // Build-option experiments must still preserve the correctness contract in this suite.
        GpuWorldgen wg = open("test-" + precision, precision, System.getProperty("ga2.gpu.defines", ""));
        try { exactness(wg, precision); }
        finally { closeMigratedWorld(wg); }
    }

    /** Migrated flat-cache filling and hoisting must preserve full chunks for both precision pipelines. */
    @ParameterizedTest
    @ValueSource(strings = { "fp64", "auto" })
    void javaToGpuRegionStages_preservesWholeChunks(String precision) throws Exception {
        String old = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", "javatogpu");
        GpuWorldgen wg = null;
        try {
            wg = open("javatogpu-region-" + precision, precision, "");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuFlat(), "JavaToGpu flat stage must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuHoist(), "JavaToGpu hoist stage must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuPacking(), "JavaToGpu packing and heightmaps must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuTerrain(), "JavaToGpu aquifer metadata and terrain export must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuClimate(), "JavaToGpu climate/biome must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuPoint(), "JavaToGpu surface walks and aquifer statuses must be active");
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuCertifiedCorner());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuCertifiedBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("fp64"), wg.javaToGpuBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheckBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("fp64"), wg.javaToGpuCorner(),
                "Shared FP64 corners must be migrated; auto retains certified corners");
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheck(),
                "Certified reset and corner listing must use JavaToGpu");
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheckCorner(),
                "FP64 corner rechecks must use JavaToGpu");
            org.junit.jupiter.api.Assertions.assertTrue(exactness(wg, "JavaToGpu region stages, " + precision) > 0);
        } finally {
            if (old == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", old);
            closeMigratedWorld(wg);
        }
    }

    /** The Java pipeline uses queue markers when the graph has interpolated Y density but no flat or hoist roots. */
    @ParameterizedTest @ValueSource(strings = {"fp64", "auto", "fallback"})
    void javaToGpuEmptyProducers_preservesWholeChunksWithoutManualResources(String precision) throws Exception {
        var base = setup().world; var settings = base.settings;
        DensityFunction zero = DensityFunctions.constant(0), one = DensityFunctions.interpolated(DensityFunctions.yClampedGradient(-64, 320, 1, -1));
        if (precision.equals("fallback")) one = DensityFunctions.add(one, DensityFunctions.constant(Double.NaN));
        var router = new NoiseRouter(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, one, zero, zero, zero);
        var modified = new NoiseGeneratorSettings(settings.noiseSettings(), settings.defaultBlock(), settings.defaultFluid(), router,
            settings.surfaceRule(), settings.spawnTarget(), settings.seaLevel(), settings.disableMobGeneration(), false, false, settings.useLegacyRandomSource());
        var noises = base.registries.lookup.lookupOrThrow(Registries.NOISE);
        var dimension = base.registries.lookup.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
        var source = base.biomeSource;
        var fixture = new GpuProbe.Setup(new TerrainHarness.World(base.registries, Holder.direct(modified), source, noises, dimension, base.seed));
        String oldBackend = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", "javatogpu");
        GpuWorldgen world = null;
        try {
            world = open(fixture, "javatogpu-empty-" + precision, precision.equals("fallback") ? "auto" : precision, "");
            org.junit.jupiter.api.Assertions.assertTrue(world.gen.flats.isEmpty());
            org.junit.jupiter.api.Assertions.assertTrue(world.gen.hoisted.isEmpty());
            org.junit.jupiter.api.Assertions.assertFalse(world.gen.roots.isEmpty());
            org.junit.jupiter.api.Assertions.assertFalse(world.hasManualResources());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), world.javaToGpuCertifiedBlock(), "unsupported certified input must fall back to Java FP64");
            org.junit.jupiter.api.Assertions.assertTrue(exactness(fixture, world, "empty producers " + precision) > 0);
        } finally {
            closeMigratedWorld(world);
            if (oldBackend == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", oldBackend);
        }
    }

    /** The production prepare path publishes all Java surface entries after required terrain kernels are ready. */
    @Test
    void javaToGpuSurface_deferredPreparation_publishesMigratedBatchDispatcher() throws Exception {
        String old = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", "javatogpu");
        GpuWorldgen wg = null;
        try {
            var s = setup(); var d = device();
            wg = GpuRuntime.worldgen(d, "javatogpu-surface-publication", s.world.settings, s.world.randomState);
            wg.surfaceInputs(s.world.generator, s.world.seed);
            GpuRuntime.prepare(wg, s.world.biomeSource);
            d.addPump(wg); GpuRuntime.ready(wg);
            org.junit.jupiter.api.Assertions.assertNotNull(wg.surfaceSpec, wg.surfaceOff);
            org.junit.jupiter.api.Assertions.assertFalse(wg.javaToGpuSurface());
            wg.prepareSurface();
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuSurface(), wg.surfaceOff);
            org.junit.jupiter.api.Assertions.assertTrue(wg.status().contains("sunpack/sbuild/spack/sheights"));
            org.junit.jupiter.api.Assertions.assertEquals(0, wg.sourceChars, "Java backend must not emit a legacy CL program");
        } finally {
            if (old == null) System.clearProperty("generatoraccelerator2.gpu.codegen"); else System.setProperty("generatoraccelerator2.gpu.codegen", old);
            closeMigratedWorld(wg);
        }
    }

    /** X/Z block hoisting and chunk-specific beardifier corners must both run in a real modified density router. */
    @ParameterizedTest
    @ValueSource(strings = {"fp64", "auto"})
    void javaToGpuBlockHoistAndChunkCorners_preservesWholeChunks(String precision) throws Exception {
        var reg = HarnessWorld.registries();
        var noises = reg.lookup.lookupOrThrow(Registries.NOISE);
        var base = reg.lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        var r = base.noiseRouter();
        var xz = DensityFunctions.mul(DensityFunctions.constant(0.02), DensityFunctions.noise(noises.getOrThrow(Noises.TEMPERATURE), 0.5, 0.0));
        var chunkBeard = DensityFunctions.interpolated(DensityFunctions.mul(DensityFunctions.constant(0.1), DensityFunctions.BeardifierMarker.INSTANCE));
        var terrain = DensityFunctions.add(r.finalDensity(), DensityFunctions.add(xz, chunkBeard));
        var router = new NoiseRouter(r.barrierNoise(), r.fluidLevelFloodednessNoise(), r.fluidLevelSpreadNoise(), r.lavaNoise(),
            r.temperature(), r.vegetation(), r.continents(), r.erosion(), r.depth(), r.ridges(), r.initialDensityWithoutJaggedness(),
            terrain, r.veinToggle(), r.veinRidged(), r.veinGap());
        var settings = new NoiseGeneratorSettings(base.noiseSettings(), base.defaultBlock(), base.defaultFluid(), router, base.surfaceRule(),
            base.spawnTarget(), base.seaLevel(), base.disableMobGeneration(), base.aquifersEnabled(), base.oreVeinsEnabled(), base.useLegacyRandomSource());
        var dimension = reg.lookup.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
        var source = MultiNoiseBiomeSource.createFromPreset(Holder.direct(new MultiNoiseBiomeSourceParameterList(
            MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, reg.biomes.asLookup())));
        var fixture = new GpuProbe.Setup(new TerrainHarness.World(reg, Holder.direct(settings), source, noises, dimension, 1234567L));
        String old = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", "javatogpu");
        EnhancedBeard.Chunk enhanced = syntheticEnhanced();
        EnhancedBeard.testChunks = pos -> enhanced;
        GpuWorldgen wg = null;
        try {
            wg = open(fixture, "javatogpu-chunk-corners-" + precision, precision, "");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuBlockHoist(), "Block-column stage must be active");
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuPacking());
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuTerrain());
            org.junit.jupiter.api.Assertions.assertTrue(wg.javaToGpuPoint());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuCertifiedCorner());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuCertifiedBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("fp64"), wg.javaToGpuBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheckBlock());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("fp64"), wg.javaToGpuChunkCorner(), "FP64 chunk corners must be active");
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheck());
            org.junit.jupiter.api.Assertions.assertEquals(precision.equals("auto"), wg.javaToGpuRecheckCorner());
            org.junit.jupiter.api.Assertions.assertTrue(exactness(fixture, wg, "JavaToGpu block hoist + chunk corners, " + precision) > 0);
        } finally {
            EnhancedBeard.testChunks = null;
            if (old == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", old);
            closeMigratedWorld(wg);
        }
    }

    /**
     * Closes an acceptance-test world on the GPU thread after its asynchronous region work finishes.
     * @param world world to close, or null if preparation failed
     * @throws Exception if close fails or the GPU thread times out
     */
    private static void closeMigratedWorld(GpuWorldgen world) throws Exception {
        if (world == null) return;
        CompletableFuture<Void> closed = new CompletableFuture<>();
        device.submit(() -> {
            try { GpuRuntime.close(world); closed.complete(null); }
            catch (Throwable failure) { closed.completeExceptionally(failure); }
        });
        closed.get(60, TimeUnit.SECONDS);
    }

    /**
     * Compares floodedness fallback, WALK persistence and chunk-specific flat surfaces with the manual backend.
     * @param policy flooded, walk or flat point-context policy
     * @throws Exception if world preparation, chunk generation or asynchronous close fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"flooded", "walk", "flat"})
    void javaToGpuPointPolicies_preserveCpuFallbackAndPerChunkSurfaceView(String policy) throws Exception {
        var reg = HarnessWorld.registries();
        var noises = reg.lookup.lookupOrThrow(Registries.NOISE);
        var base = reg.lookup.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        var r = base.noiseRouter();
        DensityFunction flooded = policy.equals("flooded") ? new DensityFunctions.Marker(DensityFunctions.Marker.Type.Cache2D,
            DensityFunctions.yClampedGradient(-1000, 1000, -0.1, 0.1)) : DensityFunctions.constant(0);
        var gradient = DensityFunctions.yClampedGradient(-64, 320, 1.0, -1.0);
        var initial = policy.equals("walk") ? new DensityFunctions.Marker(DensityFunctions.Marker.Type.Cache2D, gradient)
            : DensityFunctions.flatCache(gradient);
        var router = new NoiseRouter(r.barrierNoise(), flooded, r.fluidLevelSpreadNoise(), r.lavaNoise(),
            r.temperature(), r.vegetation(), r.continents(), DensityFunctions.constant(0), DensityFunctions.constant(0), r.ridges(),
            initial, r.finalDensity(), r.veinToggle(), r.veinRidged(), r.veinGap());
        var settings = new NoiseGeneratorSettings(base.noiseSettings(), base.defaultBlock(), base.defaultFluid(), router, base.surfaceRule(),
            base.spawnTarget(), base.seaLevel(), base.disableMobGeneration(), true, base.oreVeinsEnabled(), base.useLegacyRandomSource());
        var dimension = reg.lookup.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
        var source = MultiNoiseBiomeSource.createFromPreset(Holder.direct(new MultiNoiseBiomeSourceParameterList(
            MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD, reg.biomes.asLookup())));
        var fixture = new GpuProbe.Setup(new TerrainHarness.World(reg, Holder.direct(settings), source, noises, dimension, 1234567L));
        String old = System.getProperty("generatoraccelerator2.gpu.codegen");
        GpuWorldgen.NoiseResult[][] answers = new GpuWorldgen.NoiseResult[2][16];
        try {
            for (int backend = 0; backend < 2; backend++) {
                System.setProperty("generatoraccelerator2.gpu.codegen", backend == 0 ? "manual" : "javatogpu");
                GpuWorldgen world = null;
                try {
                    world = open(fixture, "point-" + policy + "-" + backend, "fp64", "");
                    org.junit.jupiter.api.Assertions.assertEquals(backend != 0, world.javaToGpuTerrain());
                    org.junit.jupiter.api.Assertions.assertEquals(backend != 0, world.javaToGpuPoint());
                    org.junit.jupiter.api.Assertions.assertEquals(policy.equals("flooded") ? GpuGraphPlan.Cache2d.FLOODED
                        : policy.equals("walk") ? GpuGraphPlan.Cache2d.WALK : null, world.gen.c2dKind);
                    org.junit.jupiter.api.Assertions.assertEquals(!policy.equals("walk"), world.gen.surfacePerChunk);
                    List<CompletableFuture<GpuWorldgen.NoiseResult>> pending = new ArrayList<>();
                    var noStructures = new GpuWorldgen.Beard(new int[0], new int[0]);
                    for (int x = 0; x < 4; x++) for (int z = 0; z < 4; z++) pending.add(world.noise(new ChunkPos(-2 + x, -2 + z), noStructures));
                    for (int i = 0; i < pending.size(); i++) answers[backend][i] = pending.get(i).get(120, TimeUnit.SECONDS);
                } finally {
                    closeMigratedWorld(world);
                }
            }
            int fallbacks = 0;
            for (int i = 0; i < answers[0].length; i++) {
                org.junit.jupiter.api.Assertions.assertEquals(answers[0][i] == null, answers[1][i] == null, "CACHE_2D fallback at chunk " + i);
                if (answers[0][i] == null) fallbacks++;
                else {
                    org.junit.jupiter.api.Assertions.assertArrayEquals(answers[0][i].terrain(), answers[1][i].terrain());
                    org.junit.jupiter.api.Assertions.assertArrayEquals(answers[0][i].meta(), answers[1][i].meta());
                    org.junit.jupiter.api.Assertions.assertArrayEquals(answers[0][i].tops(), answers[1][i].tops());
                    org.junit.jupiter.api.Assertions.assertTrue(java.util.Arrays.deepEquals(answers[0][i].storage(), answers[1][i].storage()));
                    org.junit.jupiter.api.Assertions.assertTrue(java.util.Arrays.deepEquals(answers[0][i].marks(), answers[1][i].marks()));
                }
            }
            if (policy.equals("flooded")) org.junit.jupiter.api.Assertions.assertTrue(fallbacks > 0, "Fixture must exercise cell conflicts");
            else org.junit.jupiter.api.Assertions.assertEquals(0, fallbacks);
            log("JavaToGpu point %s: %d/16 CPU fallback decisions, complete outputs match the manual backend", policy, fallbacks);
        } finally {
            if (old == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", old);
        }
    }

    /**
     * Checks post-aquifer liquid regions with enhanced density in full and sparse migrated block stages.
     * @param precision full FP64 or certified mode with sparse FP64 block rechecks
     * @throws Exception if world preparation, exactness or asynchronous close fails
     */
    @ParameterizedTest
    @ValueSource(strings = {"fp64", "auto"})
    void javaToGpuBlockLiquidRegions_preservesWholeChunks(String precision) throws Exception {
        var enhanced = syntheticEnhanced();
        String old = System.getProperty("generatoraccelerator2.gpu.codegen");
        String backend = System.getProperty("ga2.gpu.blockBackend", "javatogpu");
        System.setProperty("generatoraccelerator2.gpu.codegen", backend);
        EnhancedBeard.testChunks = pos -> enhanced; LiquidRegions.testTables = LiquidRegionsTest::table;
        GpuWorldgen world = null;
        try {
            world = open("javatogpu-block-liquids-" + precision, precision, "");
            org.junit.jupiter.api.Assertions.assertTrue(world.liquidRegions);
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("auto"), world.javaToGpuCertifiedCorner());
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("auto"), world.javaToGpuCertifiedBlock());
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("fp64"), world.javaToGpuBlock());
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("auto"), world.javaToGpuRecheckBlock());
            org.junit.jupiter.api.Assertions.assertTrue(exactness(world, "JavaToGpu block liquids, " + precision) > 0);
        } finally {
            LiquidRegions.testTables = null; EnhancedBeard.testChunks = null;
            if (old == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", old);
            closeMigratedWorld(world);
        }
    }

    /**
     * Lithostitched's functions on the GPU ({@code compat.lithostitched.LithostitchedFunctions}), on stand-ins with the mod's class
     * names and code. As in a pack, the aquifer's floodedness is read at a shifted position, and the terrain adds a mix of a shifted
     * noise and a select. The program must compile them all, and its chunks must be GA2's CPU chunks.
     */
    @ParameterizedTest
    @CsvSource({"manual,auto", "manual,fp64", "javatogpu,auto", "javatogpu,fp64"})
    void lithostitchedFunctions(String backend, String precision) throws Exception {
        String oldBackend = System.getProperty("generatoraccelerator2.gpu.codegen");
        long oldSeed = LithostitchedInternalHooks.WORLD_SEED;
        System.setProperty("generatoraccelerator2.gpu.codegen", backend);
        GpuWorldgen wg = null;
        try {
        LithostitchedFunctions.register();
        var reg = HarnessWorld.registries();
        var noises = reg.lookup.lookupOrThrow(Registries.NOISE);
        var base = reg.lookup.lookupOrThrow(Registries.NOISE_SETTINGS)
            .getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
        var r = base.noiseRouter();
        var t = DensityFunctions.noise(noises.getOrThrow(Noises.TEMPERATURE), 1.0, 1.0);
        var e = DensityFunctions.noise(noises.getOrThrow(Noises.EROSION), 0.5, 0.0);
        var c = DensityFunctions.noise(noises.getOrThrow(Noises.CONTINENTALNESS), 0.25, 0.0);
        DoubleFunction<DensityFunction> k = DensityFunctions::constant;
        var flood = new ShiftDensityFunction(r.fluidLevelFloodednessNoise(),
            DensityFunctions.mul(k.apply(64.0), e), DensityFunctions.zero(),
            DensityFunctions.mul(k.apply(64.0), c));
        var shifted = new ShiftDensityFunction(t, DensityFunctions.mul(k.apply(40.0), c),
            k.apply(-3.0), DensityFunctions.zero());
        var select = SelectDensityFunction.create(c, t, List.of(
            new SelectDensityFunction.Selection(new InclusiveRange<>(-0.2, 0.1), e)));
        var mix = new MixDensityFunction(
            DensityFunctions.add(k.apply(0.5), e), shifted, select);
        LithostitchedInternalHooks.WORLD_SEED = 1234567L;
        var cellular = new CellularDensityFunction(Optional.empty(),
            new CellularDensityFunction.GridDimensions(48, 0), 0.75f,
            CellularDensityFunction.ReturnType.DISTANCE_2_SUB, 17);
        var terrain = DensityFunctions.add(r.finalDensity(), DensityFunctions.add(
            DensityFunctions.mul(k.apply(0.15), mix), DensityFunctions.mul(k.apply(-0.004), cellular)));
        var router = new NoiseRouter(r.barrierNoise(), flood, r.fluidLevelSpreadNoise(), r.lavaNoise(), r.temperature(),
            r.vegetation(), r.continents(), r.erosion(), r.depth(), r.ridges(), r.initialDensityWithoutJaggedness(), terrain, r.veinToggle(), r.veinRidged(), r.veinGap());
        var settings = new NoiseGeneratorSettings(base.noiseSettings(), base.defaultBlock(), base.defaultFluid(), router,
            base.surfaceRule(), base.spawnTarget(), base.seaLevel(), base.disableMobGeneration(), base.aquifersEnabled(), base.oreVeinsEnabled(),
            base.useLegacyRandomSource());
        var dim = reg.lookup.lookupOrThrow(Registries.DIMENSION_TYPE)
            .getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
        var source = MultiNoiseBiomeSource.createFromPreset(Holder.direct(
            new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
                reg.biomes.asLookup())));
        var world = new TerrainHarness.World(reg, Holder.direct(settings), source, noises, dim,
            1234567L);
        GpuProbe.Setup s = new GpuProbe.Setup(world);
        wg = open(s, "test-lithostitched-" + backend + "-" + precision, precision, "");
        if (!wg.ready()) {
            throw new AssertionError("the GPU program did not build: " + wg.status());
        }
        org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu"), wg.javaToGpuPoint());
        org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("auto"), wg.javaToGpuCertifiedBlock());
        org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu") && precision.equals("fp64"), wg.javaToGpuBlock());
        org.junit.jupiter.api.Assertions.assertTrue(exactness(s, wg, "lithostitched " + backend + " " + precision) > 0);
        } finally {
            closeMigratedWorld(wg);
            LithostitchedInternalHooks.WORLD_SEED = oldSeed;
            if (oldBackend == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", oldBackend);
        }
    }

    /**
     * Lithostitched's biome injectors over the GPU's biomes ({@code compat.lithostitched.LithostitchedGpuBiomes}), on a stand-in of
     * the injector source. The GPU gives each quart's base biome and climate point. The stand-in's own code then replaces target
     * biomes by the point. The chunks must be GA2's CPU chunks, where the stand-in samples and searches by itself.
     */
    @ParameterizedTest
    @ValueSource(strings = { "manual", "javatogpu" })
    void lithostitchedInjectors(String backend) throws Exception {
        String previous = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", backend);
        GpuWorldgen wg = null;
        try {
            var reg = HarnessWorld.registries();
            var noises = reg.lookup.lookupOrThrow(Registries.NOISE);
            var settings = reg.lookup.lookupOrThrow(Registries.NOISE_SETTINGS)
                .getOrThrow(NoiseGeneratorSettings.OVERWORLD);
            var dim = reg.lookup.lookupOrThrow(Registries.DIMENSION_TYPE)
                .getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
            var multi = MultiNoiseBiomeSource.createFromPreset(Holder.direct(
                new MultiNoiseBiomeSourceParameterList(MultiNoiseBiomeSourceParameterList.Preset.OVERWORLD,
                    reg.biomes.asLookup())));
            var targets = Set.<Holder<Biome>>of(
                reg.biomes.getHolderOrThrow(Biomes.PLAINS), reg.biomes.getHolderOrThrow(Biomes.FOREST),
                reg.biomes.getHolderOrThrow(Biomes.OCEAN), reg.biomes.getHolderOrThrow(Biomes.TAIGA),
                reg.biomes.getHolderOrThrow(Biomes.DEEP_OCEAN));
            var injector = new InjectorBiomeSource(multi, targets,
                reg.biomes.getHolderOrThrow(Biomes.CHERRY_GROVE));
            var world = new TerrainHarness.World(reg, settings, injector, noises, dim, 1234567L);
            GpuProbe.Setup s = new GpuProbe.Setup(world);
            wg = open(s, "test-injectors-" + backend, "auto", "");
            if (!wg.decidesBiomes() || wg.biomeInjector() != injector) {
                throw new AssertionError("the injectors are not over the GPU's biomes: " + wg.status());
            }
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu"), wg.javaToGpuClimate());
            long handed = LithostitchedGpuBiomes.HANDED_POINTS.sum();
            exactness(s, wg, "injectors");
            handed = LithostitchedGpuBiomes.HANDED_POINTS.sum() - handed;
            // the replacement must happen somewhere, or the test proves nothing about the handed points
            int replaced = 0;
            var cherry = reg.biomes.getHolderOrThrow(Biomes.CHERRY_GROVE);
            for (int cx = 0; cx < 8; cx++) {
                for (int cz = 0; cz < 8; cz++) {
                    ProtoChunk c = s.world.emptyChunk(cx * 37, cz * 37);
                    GpuWorldgen.BiomeResult b = wg.biomes(c.getPos()).get(120, TimeUnit.SECONDS);
                    Apply.biomes(wg, c, b, tieSampler(s, c, Structures.none(cx * 37, cz * 37, 1, 1).beardifierFor(cx * 37, cz * 37)));
                    for (var section : c.getSections()) {
                        for (int q = 0; q < 64; q++) {
                            replaced += section.getNoiseBiome(q & 3, q >> 4, (q >> 2) & 3) == cherry ? 1 : 0;
                        }
                    }
                }
            }
            log("injectors: %d climate points handed from the GPU, %d replaced quarts in 64 more chunks", handed, replaced);
            if (handed == 0 || replaced == 0) {
                throw new AssertionError("the injectors were not exercised");
            }

        } finally {
            GpuWorldgen.testRegions = null; GpuWorldgen.testHand = false;
            if (previous == null) System.clearProperty("generatoraccelerator2.gpu.codegen"); else System.setProperty("generatoraccelerator2.gpu.codegen", previous);
            closeMigratedWorld(wg);
        }
    }

    /** Vanilla's {@code RTree.Node.distance}, which is protected: the squared distances of the seven parameters. */
    private static final Climate.DistanceMetric<Holder<Biome>> DISTANCE =
        (node, values) -> {
            long d = 0;
            for (int i = 0; i < 7; i++) {
                long p = node.parameterSpace[i].distance(values[i]);
                d += p * p;
            }
            return d;
        };

    /**
     * Regions that pick a climate tree per quart column, as TerraBlender's do, against the same lookup on the CPU. Region 0 is a copy of
     * the dimension's tree. Region 1 has placeholder leaves (the quart goes to region 0's tree) and other biomes. Region 2 is a single
     * leaf. The region of a quart column changes inside chunks. Biomes and every tree's last result after each chunk must match.
     */
    @ParameterizedTest
    @ValueSource(strings = { "manual", "javatogpu" })
    @SuppressWarnings("unchecked")
    void biomeRegions(String backend) throws Exception {
        String previous = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", backend);
        GpuWorldgen wg = null;
        try {
            GpuProbe.Setup s = setup();
            var list = ((GpuBiomeSourceInspectMixin) s.world.biomeSource).ga2$gpuParameters();
            var values = list.values();
            var placeholder = Holder.direct(values.get(0).getSecond().value());
            List<Pair<Climate.ParameterPoint, Holder<Biome>>> region1 =
                new ArrayList<>();
            for (int k = 0; k < values.size(); k++) {
                var p = values.get(k);
                region1.add(k % 3 == 0 ? p.mapSecond(b -> placeholder) : k % 3 == 1 ? p.mapSecond(b -> values.get((p.getFirst().hashCode() & 0x7fffffff) % values.size()).getSecond()) : p);
            }
            Climate.RTree<Holder<Biome>>[] trees = new Climate.RTree[] {
                Climate.RTree.create(values), Climate.RTree.create(region1),
                Climate.RTree.create(List.of(values.get(5))) };
            BiomeRegions regions = new BiomeRegions() {
                @Override
                public Climate.RTree<Holder<Biome>>[] trees() {
                    return trees;
                }

                @Override
                public int region(int qx, int qz) {
                    return Math.floorMod(Math.floorDiv(qx, 5) + 3 * Math.floorDiv(qz, 7), 3);
                }

                @Override
                public Holder<Biome> find(Climate.TargetPoint target, int x, int y, int z) {
                    // TerraBlender's findValuePositional
                    var biome = trees[region(x, z)].search(target, DISTANCE);
                    return deferred(biome) ? trees[0].search(target, DISTANCE) : biome;
                }

                @Override
                public boolean deferred(Holder<Biome> biome) {
                    return biome == placeholder;
                }
            };
            GpuWorldgen.testRegions = l -> regions;

            try {
                wg = open("test-regions-" + backend, "auto", "");
            } finally {
                GpuWorldgen.testRegions = null;
            }
            if (!wg.decidesBiomes() || !wg.biomeRegions()) {
                throw new AssertionError("regions not on the GPU: " + wg.status());
            }
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu"), wg.javaToGpuClimate());
            int[][] origins = { { -2, -2 }, { 13, 14 }, { -1953, 771 }, { 117187, -117187 } };
            long chunks = 0, ties = 0, deferred = 0;
            long[] perRegion = new long[trees.length];
            for (int[] o : origins) {
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        int cx = o[0] + i, cz = o[1] + j;
                        Beardifier beard = Structures.none(cx, cz, 1, 1).beardifierFor(cx, cz);
                        GpuWorldgen.BiomeResult b = wg.biomes(new ChunkPos(cx, cz)).get(120, TimeUnit.SECONDS);
                        if (b == null || b.fallbacks() == null) {
                            throw new AssertionError("chunk " + cx + "," + cz + ": no region answers");
                        }
                        ties += b.ties();
                        for (int q = 0; q < b.quarts().length; q++) {
                            if (b.quarts()[q] >= 0 && wg.deferred(b.quarts()[q])) {
                                deferred++;
                            }
                        }
                        for (int lx = 0; lx < 4; lx++) {
                            for (int lz = 0; lz < 4; lz++) {
                                perRegion[regions.region(cx * 4 + lx, cz * 4 + lz)]++;
                            }
                        }
                        var start = wg.lastResults();
                        ProtoChunk gpu = s.world.emptyChunk(cx, cz);
                        if (!Apply.biomes(wg, gpu, b, tieSampler(gpu, beard))) {
                            throw new AssertionError("biomes not applicable");
                        }
                        var afterGpu = wg.lastResults();
                        wg.setLastResults(start);
                        ProtoChunk cpu = s.world.emptyChunk(cx, cz);
                        cpu.fillBiomesFromNoise((x, y, z, sampler) -> regions.find(sampler.sample(x, y, z), x, y, z), tieSampler(cpu, beard).get());
                        String diff = ChunkCompare.biomes(cpu, gpu, q -> false);
                        if (diff == null && !Arrays.equals(afterGpu, wg.lastResults())) {
                            diff = "the trees' last results after the fill differ";
                        }
                        if (diff != null) {
                            throw new AssertionError("regions: chunk " + cx + "," + cz + ": " + diff + " (CPU vs GPU)");
                        }
                        chunks++;
                    }
                }
            }
            if (deferred == 0 || perRegion[0] == 0 || perRegion[1] == 0 || perRegion[2] == 0) {
                throw new AssertionError("the regions were not all met: " + Arrays.toString(perRegion) + " quart columns, " + deferred + " placeholders");
            }
            log("EXACT (regions): %d chunks identical to the regions' CPU lookup (biomes and last results); quart columns per region %s; %d placeholder quarts; %d ties",
                chunks, Arrays.toString(perRegion), deferred, ties);

        } finally {
            GpuWorldgen.testRegions = null; GpuWorldgen.testHand = false;
            if (previous == null) System.clearProperty("generatoraccelerator2.gpu.codegen"); else System.setProperty("generatoraccelerator2.gpu.codegen", previous);
            closeMigratedWorld(wg);
        }
    }

    /**
     * The GPU's answers handed to the CPU's own lookups ({@code gpu.runtime.BiomeHand}), as for Biolith or Alex's Caves: the same regions
     * as {@link #biomeRegions}, the GPU not deciding the biomes. The chunk's fill runs a lookup of its own through GA2's searches, once
     * with the GPU's points and nearest leaves handed to it and once without, from the same last results. Biomes and last results must
     * match. Every handed pair of leaves (the nearest and the nearest of another biome) must be what Biolith's walk
     * ({@code FlatClimateTree.searchFittest}) finds from random last answers of two biomes.
     */
    @ParameterizedTest
    @ValueSource(strings = { "manual", "javatogpu" })
    @SuppressWarnings("unchecked")
    void handedBiomes(String backend) throws Exception {
        String previous = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", backend);
        GpuWorldgen wg = null;
        try {
            GpuProbe.Setup s = setup();
            var list = ((GpuBiomeSourceInspectMixin) s.world.biomeSource).ga2$gpuParameters();
            var values = list.values();
            var placeholder = Holder.direct(values.get(0).getSecond().value());
            List<Pair<Climate.ParameterPoint, Holder<Biome>>> region1 =
                new ArrayList<>();
            for (int k = 0; k < values.size(); k++) {
                var p = values.get(k);
                region1.add(k % 3 == 0 ? p.mapSecond(b -> placeholder) : k % 3 == 1 ? p.mapSecond(b -> values.get((p.getFirst().hashCode() & 0x7fffffff) % values.size()).getSecond()) : p);
            }
            Climate.RTree<Holder<Biome>>[] trees = new Climate.RTree[] {
                Climate.RTree.create(values), Climate.RTree.create(region1),
                Climate.RTree.create(List.of(values.get(5))) };
            BiomeRegions regions = new BiomeRegions() {
                @Override
                public Climate.RTree<Holder<Biome>>[] trees() {
                    return trees;
                }

                @Override
                public int region(int qx, int qz) {
                    return Math.floorMod(Math.floorDiv(qx, 5) + 3 * Math.floorDiv(qz, 7), 3);
                }

                @Override
                public Holder<Biome> find(Climate.TargetPoint target, int x, int y, int z) {
                    var biome = ClimateSearch.search(trees[region(x, z)], target);
                    return deferred(biome) ? ClimateSearch.search(trees[0], target) : biome;
                }

                @Override
                public boolean deferred(Holder<Biome> biome) {
                    return biome == placeholder;
                }
            };
            GpuWorldgen.testRegions = l -> regions;
            GpuWorldgen.testHand = true;

            try {
                wg = open("test-hand-" + backend, "auto", "");
            } finally {
                GpuWorldgen.testRegions = null;
                GpuWorldgen.testHand = false;
            }
            if (wg.decidesBiomes() || !wg.handsBiomes()) {
                throw new AssertionError("answers not handed: " + wg.status());
            }
            BiomeResolver lookup = (x, y, z, sampler) -> regions.find(sampler.sample(x, y, z), x, y, z);
            long points0 = BiomeHand.POINTS.sum();
            long nearest0 = BiomeHand.NEAREST.sum();
            Random rnd = new Random(20261023L);
            org.junit.jupiter.api.Assertions.assertEquals(backend.equals("javatogpu"), wg.javaToGpuClimate());
            int[][] origins = { { -2, -2 }, { 13, 14 }, { -1953, 771 }, { 117187, -117187 } };
            long chunks = 0, pairs = 0, walks = 0, unknown = 0, second = 0;
            for (int[] o : origins) {
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        int cx = o[0] + i, cz = o[1] + j;
                        Beardifier beard = Structures.none(cx, cz, 1, 1).beardifierFor(cx, cz);
                        GpuWorldgen.BiomeResult b = wg.biomes(new ChunkPos(cx, cz)).get(120, TimeUnit.SECONDS);
                        if (b == null || b.hand() == null || b.targets() == null) {
                            throw new AssertionError("chunk " + cx + "," + cz + ": no handed answers");
                        }
                        int[] hand = b.hand();
                        for (int q = 0; q < b.quarts().length; q++) {
                            Climate.TargetPoint t = wg.target(b, q);
                            for (int k = 0; k < 4; k += 2) {
                                int u = hand[q * 4 + k], p = hand[q * 4 + k + 1];
                                if (k == 0 && u == -1) {
                                    unknown++;
                                }
                                if (u < 0 || p == -1 || t == null) {
                                    continue;
                                }
                                second += k / 2;
                                pairs++;
                                walks += checkFittest(wg, u, p, t, rnd);
                            }
                        }
                        Object[] start = GpuVerify.handState(wg);
                        ProtoChunk gpu = s.world.emptyChunk(cx, cz);
                        var gpuSampler = tieSampler(gpu, beard).get();
                        BiomeHand.fill(wg, gpu, b, () -> {
                            gpu.fillBiomesFromNoise(lookup, gpuSampler);
                            return null;
                        });
                        var afterGpu = wg.lastResults();
                        GpuVerify.restoreHandState(wg, start);
                        ProtoChunk cpu = s.world.emptyChunk(cx, cz);
                        cpu.fillBiomesFromNoise(lookup, tieSampler(cpu, beard).get());
                        String diff = ChunkCompare.biomes(cpu, gpu, q -> false);
                        if (diff == null && !Arrays.equals(afterGpu, wg.lastResults())) {
                            diff = "the trees' last results after the fill differ";
                        }
                        if (diff != null) {
                            throw new AssertionError("handed biomes: chunk " + cx + "," + cz + ": " + diff + " (CPU vs handed)");
                        }
                        chunks++;
                    }
                }
            }
            long points = BiomeHand.POINTS.sum() - points0;
            long nearest = BiomeHand.NEAREST.sum() - nearest0;
            if (points == 0 || nearest == 0 || pairs == 0 || second == 0) {
                throw new AssertionError("nothing handed: " + points + " points, " + nearest + " searches, " + pairs + " pairs (" + second + " in region 0 after a placeholder)");
            }
            log("EXACT (handed biomes): %d chunks identical to the CPU's own lookup (biomes and last results); %,d points and %,d searches handed;"
                + " %,d leaf pairs (%,d after a placeholder) equal to the walk from %,d random last answers; %,d quarts left to the CPU", chunks, points, nearest, pairs,
                second, walks, unknown);

        } finally {
            GpuWorldgen.testRegions = null; GpuWorldgen.testHand = false;
            if (previous == null) System.clearProperty("generatoraccelerator2.gpu.codegen"); else System.setProperty("generatoraccelerator2.gpu.codegen", previous);
            closeMigratedWorld(wg);
        }
    }

    /** Biolith's walk on the tree of GPU node {@code u} at {@code t} from random last answers of two biomes must end on {@code u} and {@code p}. */
    @SuppressWarnings("unchecked")
    private static int checkFittest(GpuWorldgen wg, int u, int p, Climate.TargetPoint t, Random rnd) {
        var tree = wg.biomeTree(wg.treeOf(u));
        FlatClimateTree flat = ((Ga2ClimateTree) (Object) tree).ga2$flat();
        if (!flat.hasSubtrees()) {
            return 0; // a tree of one leaf: Biolith's own search answers it (BiolithSearch), so nothing is handed there
        }
        int n = flat.nodes();
        int[] keys = new int[n + 1];
        Map<Object, Integer> numbers = new HashMap<>();
        numbers.put("none", 0);
        List<Integer> leafIds = new ArrayList<>();
        for (int id = 0; id < n; id++) {
            var leaf = flat.leaf(id);
            if (leaf != null) {
                var h = (Holder<Biome>) leaf.value;
                keys[id] = numbers.computeIfAbsent(h.unwrapKey().<Object>map(k -> k.location()).orElse(h), k -> numbers.size());
                leafIds.add(id);
            }
        }
        int fu = ((Ga2ClimateLeaf) (Object) wg.leaf(u)).ga2$index();
        int fp = p < 0 ? -1 : ((Ga2ClimateLeaf) (Object) wg.leaf(p)).ga2$index();
        int walks = 0;
        for (int k = 0; k < 4; k++) {
            int su = -1, sp = -1;
            if (k > 0) {
                su = leafIds.get(rnd.nextInt(leafIds.size()));
                if (k > 1) {
                    for (int tries = 0; tries < 32; tries++) {
                        int c = leafIds.get(rnd.nextInt(leafIds.size()));
                        if (keys[c] != keys[su]) {
                            sp = c;
                            break;
                        }
                    }
                }
            }
            int[] ids = new int[2];
            long[] d = new long[2];
            flat.searchFittest(t.temperature(), t.humidity(), t.continentalness(), t.erosion(), t.depth(), t.weirdness(), keys, su, sp, ids, d);
            if (ids[0] != fu || ids[1] != fp) {
                throw new AssertionError("handed leaves " + fu + "," + fp + " but the walk from " + su + "," + sp + " ends on " + ids[0] + "," + ids[1] + " at " + t);
            }
            walks++;
        }
        return walks;
    }

    /**
     * Certified fp32's bounds against the exact densities: one batch of chunks through the certified kernels and through the double
     * kernels, each block's float density within its bound of the double one.
     */
    @Test
    void certifiedBounds() throws Exception { checkCertifiedBounds(false); }

    /** Checks migrated corner bounds at six extreme origins and perturbs downstream density to its bound's edge. */
    @Test
    void javaToGpuCertifiedBoundsAndPerturbation_preserveExactBlocks() throws Exception {
        String previous = System.getProperty("generatoraccelerator2.gpu.codegen");
        System.setProperty("generatoraccelerator2.gpu.codegen", "javatogpu");
        GpuWorldgen perturbed = null;
        try {
            checkCertifiedBounds(true);
            perturbed = open("javatogpu-perturbed", "auto", " -D PERTURB");
            org.junit.jupiter.api.Assertions.assertTrue(perturbed.javaToGpuCertifiedCorner());
            org.junit.jupiter.api.Assertions.assertTrue(perturbed.javaToGpuCertifiedBlock());
            exactness(perturbed, "JavaToGpu corners/blocks, density perturbed within bounds");
        } finally {
            closeMigratedWorld(perturbed);
            if (previous == null) System.clearProperty("generatoraccelerator2.gpu.codegen");
            else System.setProperty("generatoraccelerator2.gpu.codegen", previous);
        }
    }

    /** @param migrated whether migrated certified corners must be active @throws Exception on GPU/oracle failure */
    private void checkCertifiedBounds(boolean migrated) throws Exception {
        GpuWorldgen c = open("bounds-fp32", "auto", " -D WRITE_DENSITY");
        if (migrated) { org.junit.jupiter.api.Assertions.assertTrue(c.javaToGpuCertifiedCorner()); org.junit.jupiter.api.Assertions.assertTrue(c.javaToGpuCertifiedBlock()); }
        if (!c.certified) {
            log("certified fp32 not available for this router: %s", c.certifiedOff);
            return;
        }
        GpuWorldgen d = open("bounds-fp64", "fp64", " -D WRITE_DENSITY");
        try {
            // the debug densities are indexed by the chunk's place in its region (side x side chunks)
            int side = c.side;
            int regionChunks = side * side;
            long perChunk = 256L * c.height;
            long blocks = regionChunks * perChunk;
            ClApi cl = device.cl;
            long bufC = cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, blocks * 12);
            long bufD = cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, blocks * 8);
            c.densBuffer = bufC;
            d.densBuffer = bufD;
            long total = 0, violations = 0, close = 0, uncertain = 0; long[] reasons = new long[ClEmitter.RECHECK_REASONS.length];
            double worst = 0, sumBound = 0;
            // near the origin, far out, across the 2^24 wrap of octaves with input factor 1 (block 16,777,216), at the world border
            int[][] origins = { { 0, 0 }, { -1953, 771 }, { 117187, -117187 }, { 4000, -4000 }, { 1048570, 1048570 }, { 1874990, -1874990 } };
            for (int[] o : origins) {
                Structures st = Structures.synthetic(7L + o[0], o[0], o[1], 4, 4, 64);
                List<CompletableFuture<GpuWorldgen.NoiseResult>> fc = new ArrayList<>(), fd = new ArrayList<>();
                // one region-aligned 4x4 block of chunks: one batch each (batches hold up to batchChunks chunks of one region)
                int bx = Math.floorDiv(o[0], side) * side, bz = Math.floorDiv(o[1], side) * side;
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        ChunkPos pos = new ChunkPos(bx + i, bz + j);
                        fc.add(c.noise(pos, beard(c, st, pos.x, pos.z)));
                    }
                }
                CompletableFuture.allOf(fc.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
                ByteBuffer hc = readOnGpuThread(bufC, blocks * 12);
                for (int i = 0; i < 4; i++) {
                    for (int j = 0; j < 4; j++) {
                        ChunkPos pos = new ChunkPos(bx + i, bz + j);
                        fd.add(d.noise(pos, beard(d, st, pos.x, pos.z)));
                    }
                }
                CompletableFuture.allOf(fd.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
                ByteBuffer hd = readOnGpuThread(bufD, blocks * 8);
                var fcv = hc.asFloatBuffer();
                var fdv = hd.asDoubleBuffer();
                for (int ch = 0; ch < 16; ch++) {
                  long b0 = (long) ((ch / 4) * side + ch % 4) * perChunk;
                  for (long gi = 0; gi < perChunk; gi++) {
                    int g = (int) (b0 + gi);
                    float v = fcv.get(3 * g), e = fcv.get(3 * g + 1); int why = Float.floatToRawIntBits(fcv.get(3 * g + 2)); for (int bit = 0; bit < reasons.length; bit++) { if ((why >> bit & 1) != 0) reasons[bit]++; }
                    double exact = fdv.get(g);
                    double err = Math.abs((double) v - exact);
                    if (e == Float.POSITIVE_INFINITY) {
                        uncertain++; // a discontinuity near its inputs: the cell is rechecked, the float value never used
                        continue;
                    }
                    total++;
                    sumBound += e;
                    if (Math.abs(exact) <= e) {
                        close++;
                    }
                    if (e > 0) {
                        worst = Math.max(worst, err / e);
                    }
                    if (!(err <= e)) {
                        if (violations++ < 10) {
                            log("  BOUND VIOLATED at block %d: float %s, error bound %s, exact %s (off by %s)", g, v, e, exact, err);
                        }
                    }
                  }
                }
            }
            cl.releaseMem(bufC);
            cl.releaseMem(bufD);
            c.densBuffer = 0;
            d.densBuffer = 0;
            log("CERTIFIED BOUNDS: %,d block densities, %d outside their bounds; largest error/bound %.3f; mean bound %.3g; %.4f%% of blocks within their bound of 0;"
                + " %,d blocks uncertain from a discontinuity", total, violations, worst, sumBound / total, 100.0 * close / total, uncertain);
            StringBuilder sb = new StringBuilder();
            for (int bit = 0; bit < reasons.length; bit++) {
                sb.append(String.format(Locale.ROOT, " %s %,d;", ClEmitter.RECHECK_REASONS[bit], reasons[bit]));
            }
            log("blocks flagged per reason:%s", sb);
            if (violations > 0) {
                throw new AssertionError(violations + " certified bounds violated");
            }
        } finally {
            closeMigratedWorld(c); closeMigratedWorld(d);
        }
    }

    /** Decisions on densities moved to 0.999 of their bounds (either way) must still be exact: what could flip is rechecked. */
    @Test
    void certifiedPerturbed() throws Exception {
        GpuWorldgen wg = open("perturbed", "auto", " -D PERTURB");
        if (!wg.certified) {
            log("certified fp32 not available for this router: %s", wg.certifiedOff);
            return;
        }
        exactness(wg, "densities perturbed within their bounds");
    }

    private static ByteBuffer readOnGpuThread(long mem, long bytes) throws Exception {
        ByteBuffer out = ByteBuffer.allocateDirect((int) bytes).order(ByteOrder.nativeOrder());
        CompletableFuture<Void> done = new CompletableFuture<>();
        device.submit(() -> {
            try {
                device.cl.read(device.queue, mem, true, 0, out);
                done.complete(null);
            } catch (Throwable t) {
                done.completeExceptionally(t);
            }
        });
        done.get(60, TimeUnit.SECONDS);
        return out;
    }
}
