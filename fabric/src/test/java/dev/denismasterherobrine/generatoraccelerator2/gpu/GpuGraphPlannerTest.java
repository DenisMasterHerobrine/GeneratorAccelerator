package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.analysis.CoordDeps;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlanner;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ClEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.DensityFixture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ExternFixture;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Shared planning must preserve the previous OpenCL analysis order without depending on code generation. */
class GpuGraphPlannerTest {
    /** A representative graph with nested flat markers, interpolators, structures and expensive X/Z work. */
    private record Fixture(List<Node.Marker> markers, Node cell, Map<String, Node> router) {}

    /** Extern preflight discovers shared slots in producer order and excludes disabled biome-only roots. */
    @Test void externSamplers_collectsReachableSlotsWithoutLegacyTables() {
        var cornerCall = ExternFixture.call(17);
        var corner = new Node.Marker(Node.MarkerType.INTERPOLATED, cornerCall, null, -1, 1);
        Node cell = new Node.Ap2(Node.Ap2Type.ADD, corner, ExternFixture.call(23), -2, 2);
        Map<String, Node> router = new LinkedHashMap<>(fixture(0).router());
        router.replaceAll((name, root) -> new Node.Const(0));
        router.put("final_density", cell);
        router.put("vein_gap", cornerCall);
        router.put("initial_density_without_jaggedness", ExternFixture.call(31));
        router.put("temperature", ExternFixture.call(37));
        Fixture fixture = new Fixture(List.of(corner), cell, router);
        var withoutBiomes = analyze(fixture, router, options(false, false, false, null, null)).externSamplers();
        var withBiomes = analyze(fixture, router, options(true, false, false, null, null)).externSamplers();
        assertEquals(List.of(17, 23, 31), List.copyOf(withoutBiomes));
        assertEquals(List.of(17, 23, 31, 37), List.copyOf(withBiomes));
        assertThrows(UnsupportedOperationException.class, () -> withBiomes.add(99));
    }

    /**
     * The independently copied legacy planner and shared planner must agree on marker plane order and both hoist layouts.
     * @throws Exception if a source builder or comparison fixture fails
     */
    @Test void analyze_matchesPreviousTraversalOrderAndProducerPolicies() throws Exception {
        for (int scenario = 0; scenario < 4; scenario++) {
            Fixture fixture = fixture(scenario);
            var legacy = new ClGen(ClGen.Prec.F64, true, List.of(DensityFixture.create().spec()), List.of(), fixture.markers(), fixture.cell(),
                fixture.router(), 4, 8, -16, 32, 60);
            legacy.source();
            var plan = GpuGraphPlanner.analyze(fixture.markers(), fixture.cell(), fixture.router(), 4, 8, -16, 32, 60,
                options(true, true, false, null, null));

            assertIdentityList(legacy.flats, plan.region.flats(), "flat marker order, scenario=" + scenario);
            assertIdentityList(legacy.hoisted, plan.region.hoisted(), "corner hoists, scenario=" + scenario);
            assertIdentityList(legacy.blockHoisted, plan.region.blockHoisted(), "block hoists, scenario=" + scenario);
            assertEquals(legacy.perChunkCorners, plan.perChunkCorners);
            assertEquals(legacy.surfacePerChunk, plan.surfacePerChunk);
            var dependencies = new CoordDeps(false); boolean[] columns = new boolean[6];
            String[] climate = {"temperature", "vegetation", "continents", "erosion", "depth", "ridges"};
            for (int i = 0; i < climate.length; i++) columns[i] = dependencies.of(fixture.router().get(climate[i])).isXzOrConst();
            assertArrayEquals(columns, plan.climateColumns());
            assertEquals(legacy.cellsPerChunk, plan.cellsPerChunk);
            assertEquals(legacy.minGridY, plan.minGridY);
            assertEquals(2 * legacy.cellsPerChunk + 26, plan.terrainInts());
            assertEquals(fixture.markers().size(), plan.interpolators.size());
            for (int i = 0; i < fixture.markers().size(); i++) assertSame(fixture.markers().get(i).child(), plan.region.corners().get(i));
        }
    }

    /** WALK/FLOODED recognition and rejection match their documented reachable-field contracts. */
    @Test void cache2d_classificationDistinguishesWalkFloodedAndMixedFields() {
        Fixture walk = fixture(0);
        Map<String, Node> walkRouter = new LinkedHashMap<>(walk.router());
        walkRouter.put("initial_density_without_jaggedness", new Node.Ap2(Node.Ap2Type.ADD, new Node.Const(0),
            cache(new Node.YGradient(-16, 16, -1, 1)), -1, 1));
        var walkPlan = analyze(walk, walkRouter, options(false, false, false, null, null));
        assertEquals(GpuGraphPlan.Cache2d.WALK, walkPlan.cache2d);
        assertTrue(walkPlan.cacheFields.contains("initial_density_without_jaggedness"));
        assertTrue(walkPlan.cachePaths.contains("cache_2d"));

        Map<String, Node> floodedRouter = new LinkedHashMap<>(walk.router());
        floodedRouter.put("fluid_level_floodedness", cache(new Node.YGradient(-16, 16, -1, 1)));
        assertEquals(GpuGraphPlan.Cache2d.FLOODED, analyze(walk, floodedRouter, options(false, false, false, null, null)).cache2d);

        floodedRouter.put("temperature", cache(new Node.YGradient(-16, 16, 0, 1)));
        assertNull(analyze(walk, floodedRouter, options(false, false, false, null, null)).cache2d,
            "a cache used by another point field is order-sensitive and unsupported");

        Map<String, Node> inside = new LinkedHashMap<>(walk.router());
        inside.put("final_density", new Node.Marker(Node.MarkerType.FLAT_CACHE, cache(new Node.YGradient(-16, 16, -1, 1)), null, -1, 1));
        assertNull(analyze(walk, inside, options(false, false, false, null, null)).cache2d,
            "a cache_2d hidden below the in-chunk flat cache does not create a WALK policy");
    }

    /** Layout validation, optional tables and returned mappings must not expose planner-owned mutable data. */
    @Test void plan_isImmutableAndRejectsInvalidGeometry() {
        Fixture fixture = fixture(2);
        int[][] intervals = {{Integer.MIN_VALUE, -54, 3}, {-64, 60, 2}};
        int[] canonical = {0, 1, 1};
        var options = options(true, true, false, Arrays.asList(intervals), canonical);
        intervals[0][1] = 500; canonical[1] = 2;
        var plan = analyze(fixture, fixture.router(), options);
        assertEquals(-54, plan.options.pickerIntervals().getFirst()[1]);
        assertEquals(1, plan.options.canonical()[1]);
        int[] returned = plan.options.canonical(); returned[1] = 99;
        assertEquals(1, plan.options.canonical()[1]);
        assertThrows(UnsupportedOperationException.class, () -> plan.region.flats().clear());
        assertThrows(IllegalArgumentException.class, () -> GpuGraphPlanner.analyze(fixture.markers(), fixture.cell(), fixture.router(), 3, 8, -16, 32, 60,
            options(true, true, false, null, null)));
    }

    /** Planning must happen before the emitter constructs even its first source fragment. */
    @Test void emitterPlan_isAvailableWithoutCallingSource() {
        Fixture fixture = fixture(1);
        ClEmitter emitter = new ClEmitter(ClEmitter.Prec.F64, true, List.of(DensityFixture.create().spec()), List.of(), fixture.markers(),
            fixture.cell(), fixture.router(), 4, 8, -16, 32, 60);
        var plan = emitter.plan();
        assertEquals(plan.region.flats(), emitter.flats);
        assertEquals(plan.region.hoisted(), emitter.hoisted);
        assertEquals(plan.region.blockHoisted(), emitter.blockHoisted);
        assertTrue(emitter.source().contains("__kernel void k_flat"));
        assertSame(plan, emitter.plan());
    }

    /** The planner accepts graph metadata even when the legacy text backend cannot emit an expression. */
    @Test void analyze_doesNotInvokeAnyCodeGenerator() {
        Fixture fixture = fixture(0);
        Node unknown = new Node.StaticCall("fixture/NoDeviceImplementation", "value", "()D", List.of());
        var plan = GpuGraphPlanner.analyze(fixture.markers(), unknown, fixture.router(), 4, 8, -16, 32, 60,
            options(false, false, false, null, null));
        assertSame(unknown, plan.blockRoots.getFirst());
        assertTrue(plan.region.hoisted().isEmpty());
        assertTrue(plan.region.blockHoisted().isEmpty());
        assertEquals(6, plan.pointRoots.size());

        var emitter = new ClEmitter(ClEmitter.Prec.F64, false, List.of(DensityFixture.create().spec()), List.of(), fixture.markers(),
            unknown, fixture.router(), 4, 8, -16, 32, 60);
        emitter.biomes = false;
        assertSame(unknown, emitter.plan().blockRoots.getFirst());
        assertThrows(ClEmitter.Unsupported.class, emitter::source);
    }

    /** @param fixture graph fixture @param router roots @param options flags @return backend-independent analysis */
    private static GpuGraphPlanner.Plan analyze(Fixture fixture, Map<String, Node> router, GpuGraphPlanner.Options options) {
        return GpuGraphPlanner.analyze(fixture.markers(), fixture.cell(), router, 4, 8, -16, 32, 60, options);
    }

    /** @param biomes include climate-only roots @param hoist enable X/Z producer columns @param forceCorners force per-chunk
     * @param intervals optional picker @param canonical optional state map @return deterministic planner settings
     */
    private static GpuGraphPlanner.Options options(boolean biomes, boolean hoist, boolean forceCorners, List<int[]> intervals, int[] canonical) {
        return new GpuGraphPlanner.Options(hoist, biomes, forceCorners, false, true, true, false, true,
            true, true, false, intervals, canonical);
    }

    /** @param scenario deterministic graph variant @return a graph containing shared/nested caches and XZ work */
    private static Fixture fixture(int scenario) {
        double max = DensityFixture.create().spec().maxValue;
        Node xz = new Node.Noise(0, 0.25, 0, max), y = new Node.YGradient(-16, 16, -0.25, 0.25);
        Node.Marker inner = new Node.Marker(Node.MarkerType.FLAT_CACHE, scenario == 3 ? y : xz, null, -1, 1);
        Node flatChild = scenario == 1 ? xz : new Node.Ap2(Node.Ap2Type.ADD, xz, y, -10, 10);
        Node.Marker second = new Node.Marker(Node.MarkerType.FLAT_CACHE, flatChild, null, -10, 10);
        Node.Marker outer = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.Ap2(Node.Ap2Type.ADD, inner, second, -10, 10), null, -10, 10);
        Node cornerBody = new Node.Ap2(Node.Ap2Type.ADD, outer, new Node.Ap2(Node.Ap2Type.ADD, xz, y, -10, 10), -20, 20);
        if (scenario == 2) cornerBody = new Node.Ap2(Node.Ap2Type.ADD, cornerBody, new Node.Beardifier(null, -2, 2), -22, 22);
        Node.Marker corner = new Node.Marker(Node.MarkerType.INTERPOLATED, cornerBody, null, -22, 22);
        Node cellBody = scenario == 1 ? xz : new Node.Ap2(Node.Ap2Type.ADD, new Node.Beardifier(null, -2, 2), xz, -20, 20);
        Node cell = new Node.Ap2(Node.Ap2Type.ADD, corner, cellBody, -40, 40);
        Map<String, Node> router = new LinkedHashMap<>();
        for (String name : List.of("initial_density_without_jaggedness", "erosion", "depth", "fluid_level_floodedness", "fluid_level_spread",
            "lava", "temperature", "vegetation", "continents", "ridges", "barrier", "vein_toggle", "vein_ridged", "vein_gap")) {
            router.put(name, new Node.Const(0));
        }
        router.put("final_density", cell);
        router.put("barrier", xz);
        router.put("vein_toggle", xz);
        router.put("vein_ridged", new Node.Ap2(Node.Ap2Type.ADD, xz, y, -10, 10));
        router.put("vein_gap", new Node.Const(0));
        if (scenario == 2) router.put("temperature", xz);
        if (scenario == 3) router.put("erosion", y);
        if (scenario == 3) router.put("temperature", outer);
        return new Fixture(List.of(corner), cell, router);
    }

    /** @param child y-dependent child @return primitive cache marker with no live vanilla object */
    private static Node.Marker cache(Node child) { return new Node.Marker(Node.MarkerType.CACHE_2D, child, null, child.min(), child.max()); }

    /** @param expected previous root order @param actual planned roots @param message assertion context */
    private static void assertIdentityList(List<?> expected, List<?> actual, String message) {
        assertEquals(expected.size(), actual.size(), message);
        for (int i = 0; i < expected.size(); i++) assertSame(expected.get(i), actual.get(i), message + " index=" + i);
    }
}
