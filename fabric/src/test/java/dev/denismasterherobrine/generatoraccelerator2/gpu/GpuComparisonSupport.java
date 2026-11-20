package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.GsonBuilder;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.LiquidRegions;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.LiquidRegionsTest;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithostitched.LithostitchedFunctions;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.*;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.NoiseChunkSamplerInvoker;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import dev.worldgen.lithostitched.impl.LithostitchedInternalHooks;
import dev.worldgen.lithostitched.impl.worldgen.densityfunction.CellularDensityFunction;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.levelgen.*;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.junit.jupiter.params.provider.Arguments;

/** Shared bounded scenarios for correctness and alternating production GPU measurements. */
final class GpuComparisonSupport implements AutoCloseable {
    /** Stable case names accepted by -PgpuScenario and recorded in every report. */
    static final List<String> SCENARIOS = List.of("vanilla", "perChunk", "liquids", "extern", "empty", "surface");
    /** Precision pipelines accepted by -PgpuPrecision. */
    static final List<String> PRECISIONS = List.of("fp64", "auto");
    /** Selected case, retaining no mutable generator state. */
    final String scenario;
    /** Deterministic CPU world shared by both GPU backends. */
    final GpuProbe.Setup setup;
    /** Properties temporarily changed by this fixture, with null for absent values. */
    private final Map<String, String> properties = new LinkedHashMap<>();
    /** Original liquid hook restored when the fixture closes. */
    private final java.util.function.Function<ChunkPos, LiquidRegions.Table> oldLiquids = LiquidRegions.testTables;
    /** Original Lithostitched seed restored when the fixture closes. */
    private final long oldSeed = LithostitchedInternalHooks.WORLD_SEED;

    /**
     * Builds the same CPU descriptors for old/new runs; synthetic hooks stay scoped to this fixture.
     * @param scenario stable scenario name
     * @throws Exception if game bootstrap or lowering fails
     */
    GpuComparisonSupport(String scenario) throws Exception {
        if (!SCENARIOS.contains(scenario)) throw new IllegalArgumentException("Unknown scenario " + scenario);
        this.scenario = scenario;
        long seed = Long.getLong("ga2.gpu.seed", 1234567L);
        try {
        if (scenario.equals("liquids")) LiquidRegions.testTables = LiquidRegionsTest::table;
        if (scenario.equals("extern")) { LithostitchedFunctions.register(); LithostitchedInternalHooks.WORLD_SEED = seed; }
        var base = GpuDatapack.setup(seed);
        if (scenario.equals("perChunk") || scenario.equals("extern") || scenario.equals("empty")) {
            var w = base.world; var settings = w.settings; var r = settings.noiseRouter();
            var noises = w.registries.lookup.lookupOrThrow(Registries.NOISE);
            DensityFunction density = r.finalDensity();
            if (scenario.equals("perChunk")) density = DensityFunctions.add(density, DensityFunctions.add(
                DensityFunctions.mul(DensityFunctions.constant(0.02), DensityFunctions.noise(noises.getOrThrow(Noises.TEMPERATURE), 0.5, 0)),
                DensityFunctions.interpolated(DensityFunctions.mul(DensityFunctions.constant(0.1), DensityFunctions.BeardifierMarker.INSTANCE))));
            if (scenario.equals("extern")) density = DensityFunctions.add(density, DensityFunctions.mul(DensityFunctions.constant(-0.004),
                new CellularDensityFunction(Optional.empty(), new CellularDensityFunction.GridDimensions(48, 0), 0.75f,
                    CellularDensityFunction.ReturnType.DISTANCE_2_SUB, 17)));
            if (scenario.equals("empty")) density = DensityFunctions.interpolated(DensityFunctions.yClampedGradient(-64, 320, 1, -1));
            DensityFunction zero = DensityFunctions.constant(0);
            var router = scenario.equals("empty") ? new NoiseRouter(zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, zero, density, zero, zero, zero)
                : new NoiseRouter(r.barrierNoise(), r.fluidLevelFloodednessNoise(), r.fluidLevelSpreadNoise(), r.lavaNoise(), r.temperature(),
                    r.vegetation(), r.continents(), r.erosion(), r.depth(), r.ridges(), r.initialDensityWithoutJaggedness(), density,
                    r.veinToggle(), r.veinRidged(), r.veinGap());
            var changed = new NoiseGeneratorSettings(settings.noiseSettings(), settings.defaultBlock(), settings.defaultFluid(), router,
                settings.surfaceRule(), settings.spawnTarget(), settings.seaLevel(), settings.disableMobGeneration(),
                !scenario.equals("empty") && settings.aquifersEnabled(), !scenario.equals("empty") && settings.oreVeinsEnabled(), settings.useLegacyRandomSource());
            var dimension = w.registries.lookup.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(BuiltinDimensionTypes.OVERWORLD).value();
            setup = new GpuProbe.Setup(new TerrainHarness.World(w.registries, Holder.direct(changed), w.biomeSource, noises, dimension, seed));
        } else setup = base;
        } catch (Exception | Error failure) { close(); throw failure; }
    }

    /** @return selected scenario/precision cross product; invalid selectors fail instead of silently running no tests */
    static Stream<Arguments> cases() {
        var scenarios = selected("ga2.compare.scenario", SCENARIOS);
        var precisions = selected("ga2.compare.precision", PRECISIONS);
        return scenarios.stream().flatMap(s -> precisions.stream().map(p -> Arguments.of(s, p)));
    }

    /** @param key property name @param allowed allowed values @return validated requested values */
    private static List<String> selected(String key, List<String> allowed) {
        String raw = System.getProperty(key, "all");
        if (raw.equals("all")) return allowed;
        var values = Arrays.stream(raw.split(",")).map(String::trim).distinct().toList();
        if (values.isEmpty() || !allowed.containsAll(values)) throw new IllegalArgumentException(key + " must be all or " + allowed);
        return values;
    }

    /** @param key scoped property @param value new value */
    void property(String key, String value) {
        if (!properties.containsKey(key)) properties.put(key, System.getProperty(key));
        if (value == null) System.clearProperty(key); else System.setProperty(key, value);
    }

    /** @return fresh real GPU context; unavailable hardware fails an explicitly selected native suite @throws Exception on loader failure */
    static GpuDevice device() throws Exception {
        var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
        var info = loaded.api().devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
        var device = GpuRuntime.open(loaded, info);
        assertEquals("", SelfTest.arithmetic(device, Gpu.BUILD_OPTIONS));
        return device;
    }

    /**
     * Opens the production pipeline, including deferred surface when requested.
     * @param device shared native context
     * @param backend manual or javatogpu
     * @param precision fp64 or auto
     * @return ready world; caller closes on the GPU thread
     */
    GpuWorldgen open(GpuDevice device, String backend, String precision) {
        property("generatoraccelerator2.gpu.codegen", backend); property("generatoraccelerator2.gpu.precision", precision);
        var world = GpuRuntime.worldgen(device, scenario + "-" + backend + "-" + precision, setup.world.settings, setup.world.randomState);
        try {
            if (scenario.equals("surface")) world.surfaceInputs(setup.world.generator, setup.world.seed);
            world.fluidPicker = setup.world.fluidPicker; world.levelHeights = setup.world.heights;
            GpuRuntime.prepare(world, setup.world.biomeSource); device.addPump(world); GpuRuntime.ready(world);
            if (scenario.equals("surface")) { world.prepareSurface(); assertNotNull(world.surfaces, world.status()); }
            assertTrue(world.ready(), world.status());
            assertEquals(precision.equals("auto"), world.certified, world.certifiedOff);
            if (backend.equals("javatogpu")) { assertFalse(world.hasManualResources()); assertEquals(0, world.sourceChars); }
            if (scenario.equals("perChunk")) { assertTrue(world.gen.perChunkCorners); assertFalse(world.gen.blockHoisted.isEmpty()); }
            if (scenario.equals("empty")) { assertTrue(world.gen.flats.isEmpty()); assertTrue(world.gen.hoisted.isEmpty()); }
            if (scenario.equals("liquids")) assertTrue(world.liquidRegions);
            if (scenario.equals("extern")) assertFalse(world.gen.externSamplers().isEmpty());
            return world;
        } catch (Throwable failure) { GpuRuntime.close(world); throw failure; }
    }

    /**
     * Runs one previously unseen chunk square through noise/biomes and applies it on one CPU thread.
     * @param world selected backend
     * @param origin first chunk X/Z, equal for both backends and unique for every round
     * @param side square side in chunks
     * @param verifyCpu compare every result with the independent CPU reference outside performance measurements
     * @return request-to-ready and apply wall times in nanoseconds
     * @throws Exception on a missing GPU result or asynchronous failure
     */
    long[] noiseRound(GpuWorldgen world, int origin, int side, boolean verifyCpu) throws Exception {
        var structures = scenario.equals("perChunk") ? Structures.synthetic(99L + origin, origin, origin, side, side, 128)
            : Structures.none(origin, origin, side, side);
        var beards = new GpuWorldgen.Beard[side * side];
        for (int x = 0; x < side; x++) for (int z = 0; z < side; z++) {
            int cx = origin + x, cz = origin + z;
            var pieces = new ArrayList<Integer>(); var junctions = new ArrayList<Integer>();
            for (var rigid : structures.piecesFor(cx, cz)) { var b = rigid.box(); pieces.addAll(List.of(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ(), rigid.terrainAdjustment().ordinal(), rigid.groundLevelDelta())); }
            for (var j : structures.junctionsFor(cx, cz)) junctions.addAll(List.of(j.getSourceX(), j.getSourceGroundY(), j.getSourceZ()));
            int[] liquids = null;
            if (world.liquidRegions) { var table = LiquidRegions.table(LiquidRegions.regionsOf(setup.world.randomState), cx, cz); if (table != null) liquids = LiquidRegions.gpu(table, world.states); }
            beards[x * side + z] = new GpuWorldgen.Beard(pieces.stream().mapToInt(Integer::intValue).toArray(), junctions.stream().mapToInt(Integer::intValue).toArray(), liquids, null, -1);
        }
        var noise = new ArrayList<CompletableFuture<GpuWorldgen.NoiseResult>>(); var biomes = new ArrayList<CompletableFuture<GpuWorldgen.BiomeResult>>();
        long start = System.nanoTime();
        for (int x = 0; x < side; x++) for (int z = 0; z < side; z++) {
            var pos = new ChunkPos(origin + x, origin + z); biomes.add(world.biomes(pos)); noise.add(world.noise(pos, beards[x * side + z]));
        }
        CompletableFuture.allOf(noise.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
        CompletableFuture.allOf(biomes.toArray(CompletableFuture[]::new)).get(120, TimeUnit.SECONDS);
        long ready = System.nanoTime();
        for (int x = 0; x < side; x++) for (int z = 0; z < side; z++) {
            int i = x * side + z, cx = origin + x, cz = origin + z;
            var chunk = setup.world.emptyChunk(cx, cz); var n = noise.get(i).join(); var b = biomes.get(i).join();
            assertNotNull(n, "noise fell back to CPU"); assertNotNull(b, "biomes fell back to CPU");
            assertTrue(Apply.biomes(world, chunk, b, sampler(chunk, structures.beardifierFor(cx, cz))));
            assertTrue(Apply.noise(world, chunk, n));
            if (verifyCpu) { var cpu = GpuProbe.refChunk(setup, cx, cz, structures); assertNull(ChunkCompare.blocks(cpu, chunk)); assertNull(ChunkCompare.biomes(cpu, chunk, ignored -> false)); }
        }
        return new long[]{ready - start, System.nanoTime() - ready};
    }

    /** @param chunk receiving chunk @param beardifier CPU structure view @return vanilla cached climate sampler for ties */
    private Supplier<Climate.Sampler> sampler(ProtoChunk chunk, Beardifier beardifier) {
        return () -> ((NoiseChunkSamplerInvoker) chunk.getOrCreateNoiseChunk(c -> NoiseChunk.forChunk(c, setup.world.randomState, beardifier,
            setup.world.settings, setup.world.fluidPicker, Blender.empty()))).ga2$cachedClimateSampler(setup.world.randomState.router(), setup.world.settings.spawnTarget());
    }

    /** @param device native context @param world world to release @throws Exception on GPU-thread close failure */
    static void close(GpuDevice device, GpuWorldgen world) throws Exception {
        if (world == null) return;
        var closed = new CompletableFuture<Void>();
        device.submit(() -> { try { GpuRuntime.close(world); closed.complete(null); } catch (Throwable failure) { closed.completeExceptionally(failure); } });
        closed.get(60, TimeUnit.SECONDS);
    }

    /** @param device context to release @throws Exception if GPU thread does not finish */
    static void closeDevice(GpuDevice device) throws Exception {
        var released = new CompletableFuture<Void>(); device.close(); device.submit(() -> released.complete(null)); released.get(60, TimeUnit.SECONDS);
    }

    /** @param name report filename without extension @param value serializable measurement data @throws Exception on file failure */
    static void report(String name, Object value) throws Exception {
        Path directory = Path.of(System.getProperty("ga2.compare.output", "build/migration/comparison")); Files.createDirectories(directory);
        Files.writeString(directory.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(value));
    }

    /** Restores all process-wide fixture switches so scenario order cannot affect results. */
    @Override public void close() {
        properties.forEach((key, value) -> { if (value == null) System.clearProperty(key); else System.setProperty(key, value); });
        LiquidRegions.testTables = oldLiquids; LithostitchedInternalHooks.WORLD_SEED = oldSeed;
    }
}
