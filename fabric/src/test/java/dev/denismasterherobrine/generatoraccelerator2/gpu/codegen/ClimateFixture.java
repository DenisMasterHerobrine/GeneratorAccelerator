package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.ProgramParts;
import java.util.*;

/** Independent producer planes and small tree forest covering ties, deferred regions, missing roots and handed answers. */
public final class ClimateFixture {
    /** Region geometry in chunks/quarts/blocks. */
    public static final int SIDE = 2, NQ = 9, HEIGHT = 16, MIN_Y = -16, QUARTS = 4 * 16 * (HEIGHT / 4);
    /** Prevents construction. */
    private ClimateFixture() {}

    /**
     * @param plan finalized climate settings
     * @param emitter independent manual generator
     * @param source manual climate/biome entries
     * @param specs normal noises
     * @param flat independent flat producer values
     * @param bounds twelve bounds per node
     * @param offsets seventh-axis squared distances
     * @param first first child per node
     * @param counts child counts
     * @param keys biome keys per node
     * @param roots tree root indices, with missing root -1
     * @param defer placeholder flags
     * @param regions quart-column region map including out-of-range ids
     */
    public record Data(GpuClimatePlan plan, ClEmitter emitter, String source, List<NoiseSpec> specs, double[] flat,
                       long[] bounds, long[] offsets, int[] first, int[] counts, int[] keys, int[] roots, int[] defer, int[] regions) {}

    /**
     * Creates six mixed point/column parameters and an independently authored forest.
     * @param options bits 0=regions, 1=targets, 2=hand
     * @return test fixture
     */
    public static Data create(int options) {
        var noise = DensityFixture.create(); var specs = List.of(noise.spec());
        Node y = new Node.YGradient(MIN_Y, 0, -0.25, 0.25);
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, y, null, -1, 1);
        Node x = new Node.IntToDouble(new INode.IntCoord(0)), z = new Node.IntToDouble(new INode.IntCoord(2));
        Node spline = new Node.Spline(new Node.SplineMulti(x, new float[]{-1, 1}, List.of(new Node.SplineConst(-0.1f), new Node.SplineConst(0.1f)), new float[]{0.00001f, 0.00001f}), -1000, 1000);
        Map<String, Node> router = new LinkedHashMap<>();
        for (String field : List.of("initial_density_without_jaggedness", "fluid_level_floodedness", "fluid_level_spread", "lava", "barrier", "vein_toggle", "vein_ridged", "vein_gap")) router.put(field, new Node.Const(0));
        router.put("temperature", flat); router.put("vegetation", new Node.Noise(0, 0.125, 0.0, noise.spec().maxValue));
        router.put("continents", new Node.Const(300000)); router.put("erosion", spline);
        router.put("depth", new Node.Marker(Node.MarkerType.INTERPOLATED, new Node.Marker(Node.MarkerType.CACHE_ALL_IN_CELL, y, null, -1, 1), null, -1, 1));
        router.put("ridges", new Node.StaticCall("$op", "dsub", "(DD)D", List.of(x, z)));
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, specs, List.of(), List.of(), new Node.Const(1), router, 4, 8, MIN_Y, HEIGHT, 4);
        emitter.aquifers = false; emitter.veins = false; emitter.biomeRegions = (options & 1) != 0; emitter.biomeTargets = (options & 2) != 0; emitter.biomeHand = (options & 4) != 0;
        String source = ProgramParts.only(emitter.source(), List.of("k_climate", "k_biome"));
        var region = new GpuGraphPlan(emitter.flats, emitter.hoisted, emitter.roots, 4, 8, MIN_Y); var plan = new GpuClimatePlan(region, emitter);
        double[] producer = new double[NQ * NQ]; double[] values = {-0.10005, 0, 0.10005, 0.3};
        for (int i = 0; i < producer.length; i++) producer[i] = values[i % 4];
        int[] first = {1, 0, 0, 0, 5, 0, 0, 0}, counts = {3, 0, 0, 0, 2, 0, 0, 0};
        int[] keys = {0, 10, 11, 11, 0, 99, 12, 10}, roots = {0, 4, 7, -1}, defer = {0, 0, 0, 0, 0, 1, 0, 0};
        long[] bounds = new long[8 * 12], offsets = new long[8];
        for (int node = 0; node < 8; node++) for (int d = 0; d < 6; d++) { bounds[node * 12 + d * 2] = -1000000000000L; bounds[node * 12 + d * 2 + 1] = 1000000000000L; }
        long[] lo = {-1000, -1000, 1000, 1000, 0, 0, 2000, 0}, hi = {1000, -1000, 1000, 1000, 2000, 0, 2000, 0};
        for (int node = 0; node < 8; node++) { bounds[node * 12] = lo[node]; bounds[node * 12 + 1] = hi[node]; }
        offsets[6] = 17 * 17;
        int[] regions = new int[64]; int[] ids = {0, 1, 2, 3, -1, 9, 1, 0};
        for (int i = 0; i < regions.length; i++) regions[i] = ids[i % ids.length];
        return new Data(plan, emitter, source, specs, producer, bounds, offsets, first, counts, keys, roots, defer, regions);
    }

    /**
     * Enumerates this small forest's leaves in DFS order; this oracle does not use the device walk's pruning or stack.
     * @param data forest
     * @param root tree root
     * @param excluded biome key, or Integer.MIN_VALUE for ordinary search
     * @param query climate point
     * @return selected node and number of leaves at its distance
     */
    public static int[] search(Data data, int root, int excluded, long[] query) {
        List<Integer> leaves = new ArrayList<>(); leaves(data, root, leaves);
        long best = Long.MAX_VALUE; int selected = -1, ties = 0;
        for (int leaf : leaves) {
            if (data.keys()[leaf] == excluded) continue;
            long distance = data.offsets()[leaf];
            for (int d = 0; d < 6; d++) { long q = new net.minecraft.world.level.biome.Climate.Parameter(data.bounds()[leaf * 12 + d * 2], data.bounds()[leaf * 12 + d * 2 + 1]).distance(query[d]); distance += q * q; }
            if (distance < best) { best = distance; selected = leaf; ties = 1; } else if (distance == best) ties++;
        }
        return new int[]{selected, ties};
    }

    /** @param data forest @param root subtree @param result independent DFS leaf list */
    private static void leaves(Data data, int root, List<Integer> result) {
        if (data.counts()[root] == 0) result.add(root);
        else for (int i = data.first()[root]; i < data.first()[root] + data.counts()[root]; i++) leaves(data, i, result);
    }

    /**
     * @param columns independent sampled column values
     * @param biomes leaf ids/tie flags
     * @param fallbacks region-zero answers
     * @param targets packed climate targets
     * @param hand handed answer tuples
     * @param queries six quantized values for each output quart
     * @param ties total number of tie-flagged quarts
     */
    public record Expected(double[] columns, int[] biomes, int[] fallbacks, int[] targets, int[] hand, long[][] queries, int ties) {}

    /**
     * Computes the complete expected output through the DFC JVM interpreter and exhaustive leaf enumeration.
     * @param data independent fixture
     * @param origin aligned block X/Z origin
     * @return expected arrays including untouched entries and three-element pooled tails
     */
    public static Expected expected(Data data, int origin) {
        var interpreter = new dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter(data.specs(), List.of());
        int[] columnsPolicy = data.plan().columns(); double[] columns = new double[64 * 6 + 3]; Arrays.fill(columns, 999.0);
        int[] output = new int[QUARTS + 3], fallbacks = new int[QUARTS + 3], targets = new int[4 * 96 + QUARTS * data.plan().quartParameters() + 3], hand = new int[QUARTS * 4 + 3];
        Arrays.fill(output, 999); Arrays.fill(fallbacks, 999); Arrays.fill(targets, 999); Arrays.fill(hand, 999);
        long[][] queries = new long[QUARTS][]; int ties = 0;
        for (int chunk = 0; chunk < 4; chunk++) for (int qx = 0; qx < 4; qx++) for (int qz = 0; qz < 4; qz++) for (int qy = 0; qy < HEIGHT / 4; qy++) {
            int x = origin + chunk / SIDE * 16 + qx * 4, z = origin + chunk % SIDE * 16 + qz * 4;
            int col = chunk * 16 + qx * 4 + qz, g = chunk * 16 * (HEIGHT / 4) + qy * 16 + qx * 4 + qz;
            long[] query = new long[6]; queries[g] = query;
            for (int root = 0; root < 6; root++) {
                int y = columnsPolicy[root] != 0 ? MIN_Y : MIN_Y + qy * 4;
                double v = root == 0 ? data.flat()[((x - origin) >> 2) * NQ + ((z - origin) >> 2)]
                    : interpreter.eval(data.plan().roots.get(root), new net.minecraft.world.level.levelgen.DensityFunction.SinglePointContext(x, y, z));
                if (columnsPolicy[root] != 0) columns[col * 6 + root] = v;
                query[root] = net.minecraft.world.level.biome.Climate.quantizeCoord((float) v);
            }
            int root = 0, leaf = 0, n = 2, fallback = 0, hu1 = -1, hp1 = -1, hu2 = -3, hp2 = -3;
            if (data.plan().regions) { int region = data.regions()[col]; root = region >= 0 && region < data.roots().length ? data.roots()[region] : -1; }
            if (root >= 0) {
                int[] found = search(data, root, Integer.MIN_VALUE, query); leaf = found[0]; n = found[1];
                if (data.plan().hand && n == 1) { hu1 = leaf; hp1 = other(data, root, leaf, query); }
                if (data.plan().regions && n <= 1 && data.defer()[leaf] != 0) {
                    int root0 = data.roots()[0];
                    if (root0 < 0) n = 2;
                    else {
                        int[] found0 = search(data, root0, Integer.MIN_VALUE, query); fallback = found0[0];
                        if (data.plan().hand) { hu2 = -1; if (found0[1] == 1) { hu2 = fallback; hp2 = other(data, root0, fallback, query); } }
                        if (found0[1] > 1) n = found0[1];
                    }
                }
            }
            output[g] = leaf | (n > 1 ? Integer.MIN_VALUE : 0); if (n > 1) ties++;
            if (data.plan().regions) fallbacks[g] = fallback;
            if (data.plan().hand) { hand[g * 4] = hu1; hand[g * 4 + 1] = hp1; hand[g * 4 + 2] = hu2; hand[g * 4 + 3] = hp2; }
            if (data.plan().targets) {
                int rank = 0;
                for (int i = 0; i < 6; i++) {
                    int value = query[i] >= -2147483647L && query[i] <= 2147483647L ? (int) query[i] : Integer.MIN_VALUE;
                    if (columnsPolicy[i] != 0) { if (qy == 0) targets[col * 6 + i] = value; }
                    else targets[4 * 96 + g * data.plan().quartParameters() + rank++] = value;
                }
            }
        }
        return new Expected(columns, output, fallbacks, targets, hand, queries, ties);
    }

    /** @param data forest @param root tree root @param leaf unique nearest leaf @param query query @return exhaustive other-biome hand result */
    private static int other(Data data, int root, int leaf, long[] query) { int[] other = search(data, root, data.keys()[leaf], query); return other[0] < 0 ? -2 : other[1] == 1 ? other[0] : -1; }

    /**
     * Checks unordered bounded tie records without depending on work-item scheduling.
     * @param expected independent expected results
     * @param records complete tie-list storage followed by three sentinels
     * @param count total tie count
     * @param capacity logical record capacity
     */
    public static void verifyTies(Expected expected, long[] records, int count, int capacity) {
        org.junit.jupiter.api.Assertions.assertEquals(expected.ties(), count);
        Set<Integer> seen = new HashSet<>();
        for (int at = 0; at < Math.min(capacity, count); at++) {
            int g = (int) records[at * 7]; org.junit.jupiter.api.Assertions.assertTrue(g >= 0 && g < QUARTS && expected.biomes()[g] < 0 && seen.add(g));
            for (int d = 0; d < 6; d++) org.junit.jupiter.api.Assertions.assertEquals(expected.queries()[g][d], records[at * 7 + d + 1]);
        }
        for (int at = Math.min(count, capacity) * 7; at < records.length; at++) org.junit.jupiter.api.Assertions.assertEquals(999L, records[at]);
    }
}
