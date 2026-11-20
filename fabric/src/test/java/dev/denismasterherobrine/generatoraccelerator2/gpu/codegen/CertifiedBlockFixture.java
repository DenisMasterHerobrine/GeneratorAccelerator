package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.ProgramParts;
import java.util.*;

/** Manual k_block32 oracle with independent producer planes, aquifers, veins, liquids and shuffled chunks. */
public final class CertifiedBlockFixture {
    /** Fixed test geometry in blocks/chunks/corners. */
    public static final int HEIGHT = 32, MIN_Y = -16, CW = 4, CH = 8, SIDE = 2, NQ = 9, NCY = 5;
    /** Prevents construction. */
    private CertifiedBlockFixture() {}
    /**
     *
     * @param emitter finalized manual generator
     * @param source manual block source
     * @param plan immutable block settings
     *
     * @param specs normal noises
     * @param flat producer flats
     * @param hoist producer block hoists
     * @param corners producer values
     *
     * @param errors producer errors/masks
     * @param listed shuffled region chunks
     * @param structures structures for these chunks
     *
     * @param liquids per-listed-chunk liquid entries
     */
    public record Data(ClEmitter emitter, String source, GpuBlockPlan plan, List<NoiseSpec> specs, double[] flat, double[] hoist,
                       float[] corners, float[] errors, int[] listed, ChunkCornerFixture.Data structures, int[] liquids) {}

    /**
     * @param perChunk whether corners are chunk-local
     * @param aquifers whether to exercise aquifer decisions
     * @return independent producer fixture */
    public static Data create(boolean perChunk, boolean aquifers) {
        var noise = DensityFixture.create(); var specs = List.of(noise.spec());
        Node y = new Node.YGradient(MIN_Y, MIN_Y + HEIGHT, -0.2, 0.2);
        Node.Marker interpolation = new Node.Marker(Node.MarkerType.INTERPOLATED, y, null, -1, 1);
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.Const(0.123), null, -1, 1);
        Node xz = new Node.Noise(0, 0.125, 0, noise.spec().maxValue);
        Node root = new Node.Ap2(Node.Ap2Type.ADD, interpolation,
            new Node.Ap2(Node.Ap2Type.ADD, flat, new Node.MulOrAdd(false, xz, -0.25, -10, 10), -10, 10), -10, 10);
        Node blockSpline = new Node.Spline(new Node.SplineMulti(y, new float[]{-0.2f, 0.2f},
            List.of(new Node.SplineConst(-0.01f), new Node.SplineConst(0.02f)), new float[]{0.1f, 0}), -1, 1);
        root = new Node.Ap2(Node.Ap2Type.ADD, root, blockSpline, -100, 100);
        Node blockExtern = ExternFixture.call(ExternFixture.register(ExternFixture.fastNoise(1, 0, 4)));
        root = new Node.Ap2(Node.Ap2Type.ADD, root, new Node.MulOrAdd(false, blockExtern, 0.001, -100, 100), -100, 100);
        if (perChunk) root = new Node.Ap2(Node.Ap2Type.ADD, root, new Node.Beardifier(null, -100, 100), -100, 100);
        Map<String, Node> router = new LinkedHashMap<>();
        for (String name : List.of("initial_density_without_jaggedness", "erosion", "depth", "fluid_level_floodedness", "fluid_level_spread", "lava")) router.put(name, new Node.Const(0));
        router.put("barrier", new Node.Noise(0, 0.0625, 0.125, noise.spec().maxValue));
        Node toggle = new Node.Spline(new Node.SplineMulti(interpolation, new float[]{-1, 1},
            List.of(new Node.SplineConst(-0.55f), new Node.SplineConst(1.45f)), new float[]{1, 1}), -2, 2);
        router.put("vein_toggle", toggle);
        Node veinExtern = ExternFixture.call(ExternFixture.register(ExternFixture.litho(7, 6, 0xffc00001deadbeefL)));
        router.put("vein_toggle", new Node.Ap2(Node.Ap2Type.ADD, toggle, new Node.MulOrAdd(false, veinExtern, 0.001, -100, 100), -100, 100));
        router.put("vein_ridged", new Node.MulOrAdd(false, interpolation, -0.01, -2, 2));
        router.put("vein_gap", new Node.MulOrAdd(false, interpolation, -0.3, -2, 2));
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, specs, List.of(), List.of(interpolation), root, router, CW, CH, MIN_Y, HEIGHT, 4);
        emitter.certify = true; emitter.aquifers = aquifers; emitter.veins = true; emitter.biomes = false; emitter.liquidRegions = true;
        emitter.canonicalIds = new int[]{0, 1, 2, 3, 10, 11, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};
        String source = ProgramParts.only(emitter.source(), List.of("k_block32"));
        var region = new GpuGraphPlan(emitter.flats, emitter.hoisted, emitter.roots, emitter.blockHoisted, CW, CH, MIN_Y);
        var plan = new GpuBlockPlan(region, emitter); var structures = ChunkCornerFixture.create(); int[] listed = structures.list();
        double[] flats = new double[Math.max(1, region.flats().size() * NQ * NQ)], hoists = new double[Math.max(1, region.blockHoisted().size() * 32 * 32)];
        for (int i = 0; i < flats.length; i++) flats[i] = (i % 7 - 3) * 0.0311;
        for (int i = 0; i < hoists.length; i++) hoists[i] = (i % 19 - 9) * 0.0611;
        int columns = perChunk ? listed.length * 25 : 81;
        float[] corners = new float[Math.max(1, columns * NCY * region.corners().size())], errors = new float[corners.length];
        for (int i = 0; i < corners.length; i++) { corners[i] = (i % 23 - 11) * 0.0625f; errors[i] = (i % 9) * 0.00003f; }
        if (errors.length > 8) { errors[0] = -1.0f; errors[8] = -256.0f; }
        int[] liquids = new int[listed.length * 257];
        for (int li = 0; li < listed.length; li++) {
            liquids[li * 257] = li % 2 == 0 ? -8 : Integer.MIN_VALUE;
            for (int i = 1; i <= 256; i++) liquids[li * 257 + i] = 2 | ((i % 4) << 8);
        }
        return new Data(emitter, source, plan, specs, flats, hoists, corners, errors, listed, structures, liquids);
    }

    /**
     * Creates deterministic region aquifer centres and varied statuses, including lava/water pairs and unequal levels.
     *
     * @param data finalized fixture
     * @param origin aligned region X/Z block origin
     *
     * @return packed five-int cells in existing region order
     */
    public static int[] cells(Data data, int origin) {
        int per = data.plan().cellsPerChunk; int[] cells = new int[SIDE * SIDE * per * 5];
        for (int chunk = 0; chunk < 4; chunk++) for (int ci = 0; ci < per; ci++) {
            int at = (chunk * per + ci) * 5;
            cells[at] = (origin / 16 + chunk / 2 - 1 + ci % 3) * 16 + (ci * 7 % 10);
            cells[at + 1] = (data.plan().minGridY + ci / 9) * 12 + (ci * 5 % 9);
            cells[at + 2] = (origin / 16 + chunk % 2 - 1 + (ci / 3) % 3) * 16 + (ci * 3 % 10);
            cells[at + 3] = (ci % 7 - 3) * 4; cells[at + 4] = ci % 5 == 0 ? 3 : 2;
        }
        return cells;
    }
}
