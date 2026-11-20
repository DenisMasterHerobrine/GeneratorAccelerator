package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.ProgramParts;
import java.util.*;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;

/** Finalized legacy/native oracle covering noise, blended smear, nested splines, lifted branches and private memo sharing. */
public final class CertifiedFixture {
    /** Density geometry in blocks, and region geometry in chunks/corners. */
    public static final int CW = 4, CH = 8, MIN_Y = -16, SIDE = 2, NC = 9, NY = 5;

    /** Prevents construction. */
    private CertifiedFixture() {}

    /**
     * Primitive inputs and independent legacy code for intermediate-buffer comparison.
     * @param emitter finalized legacy generator, including its own packed tables
     * @param source legacy CL restricted to the selected corner entry
     * @param plan immutable graph layout
     * @param specs normal noise list
     * @param blended blended noise list
     * @param flat independently filled producer planes
     * @param hoist independently filled producer hoists
     * @param structures per-chunk structure fixture, null for shared mode
     */
    public record Data(ClEmitter emitter, String source, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended,
                       double[] flat, double[] hoist, ChunkCornerFixture.Data structures) {}

    /**
     * @param perChunk whether to include structures
     * @return finalized graph with production-like roots and independent producers
     */
    public static Data create(boolean perChunk) {
        var density = DensityFixture.create(); var specs = List.of(density.spec());
        var blended = List.of(BlendedSpec.of(new BlendedNoise(new XoroshiroRandomSource(43), 0.25, 0.125, 80, 160, 8)));
        var roots = new ArrayList<>(density.roots().values());
        Node y = new Node.YGradient(-16, 16, -0.1, 0.1);
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.YGradient(-16, 16, 0, 1), null, 0, 1);
        Node xz = new Node.Noise(0, 0.25, 0, density.spec().maxValue);
        roots.add(new Node.Ap2(Node.Ap2Type.ADD, flat, xz, -10, 10));
        roots.add(new Node.Blended(0, blended.getFirst().maxValue));
        roots.add(new Node.Weird(y, 0, true, 10));
        roots.add(new Node.Mapped(Node.MappedType.CUBE, y, -1, 1));
        roots.add(new Node.Select(new Node.Cond(Node.CmpKind.DCMPL, Node.JumpOp.GT, y, new Node.Const(0), null, null), new Node.Const(0.1), new Node.Const(-0.1)));
        Node knot = new Node.Spline(new Node.SplineMulti(y, new float[]{-0.1f, 0.0f, 0.1f},
            List.of(new Node.SplineConst(0.1f), new Node.SplineConst(-0.2f), new Node.SplineMulti(y,
                new float[]{-1, 1}, List.of(new Node.SplineConst(1), new Node.SplineConst(2)), new float[]{0.5f, 0})), new float[]{0.2f, -1, 1}), -10, 10);
        roots.add(knot);
        // Extern records follow certified noise records and precede spline records in the same bound float buffer.
        var fnl = ExternFixture.call(ExternFixture.register(ExternFixture.fastNoise(2, 3, 6)));
        roots.add(fnl);
        var litho = ExternFixture.call(ExternFixture.register(ExternFixture.litho(7, 4, 0xffc00001deadbeefL)));
        roots.add(litho);
        var uncertainArgs = new ArrayList<Object>(fnl.args()); uncertainArgs.set(2, y);
        roots.add(new Node.StaticCall(fnl.owner(), fnl.name(), fnl.desc(), uncertainArgs));
        Node ix = new Node.IntToDouble(new INode.IntCoord(0));
        Node scaled = new Node.StaticCall("$op", "dmul", "(DD)D", List.of(ix, new Node.Const(0.1)));
        Node shifted = new Node.StaticCall("$op", "dadd", "(DD)D", List.of(ix, y));
        roots.add(new Node.NoiseAt(0, new Node.StaticCall("$op", "dadd", "(DD)D", List.of(scaled, y)),
            new Node.IntToDouble(new INode.DoubleToInt(shifted)), new Node.Const(0), density.spec().maxValue));
        roots.add(new Node.StaticCall("java/lang/Math", "sqrt", "(D)D", List.of(new Node.Const(0.1))));
        roots.add(new Node.StaticCall("$op", "ddiv", "(DD)D", List.of(y, new Node.Const(3))));
        roots.add(new Node.Ap2(Node.Ap2Type.MUL, new Node.IntToDouble(new INode.IntConst(0)),
            new Node.StaticCall("java/lang/Math", "sqrt", "(D)D", List.of(new Node.Const(-1))), 0, 0));
        ChunkCornerFixture.Data structures = perChunk ? ChunkCornerFixture.create() : null;
        if (perChunk) roots.add(new Node.Ap2(Node.Ap2Type.ADD, y, new Node.Beardifier(null, -100, 100), -100, 100));
        var markers = roots.stream().map(n -> new Node.Marker(Node.MarkerType.INTERPOLATED, n, null, n.min(), n.max())).toList();
        Map<String, Node> router = new LinkedHashMap<>();
        for (String name : List.of("initial_density_without_jaggedness", "erosion", "depth", "fluid_level_floodedness", "fluid_level_spread", "lava", "barrier", "vein_toggle", "vein_ridged", "vein_gap")) router.put(name, new Node.Const(0));
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, specs, blended, markers, new Node.Const(1), router, CW, CH, MIN_Y, 32, 60);
        emitter.certify = true; emitter.aquifers = false; emitter.veins = false; emitter.biomes = false;
        String source = ProgramParts.only(emitter.source(), List.of(perChunk ? "k_corner32_pc" : "k_corner32"));
        var plan = new GpuGraphPlan(emitter.flats, emitter.hoisted, emitter.roots, CW, CH, MIN_Y);
        double[] flats = new double[Math.max(1, emitter.flats.size() * NC * NC)], hoists = new double[Math.max(1, emitter.hoisted.size() * NC * NC)];
        for (int i = 0; i < flats.length; i++) flats[i] = i * 0.0031 - 0.1;
        for (int i = 0; i < hoists.length; i++) hoists[i] = (i % 23 - 10) * 0.03125;
        return new Data(emitter, source, plan, specs, blended, flats, hoists, structures);
    }
}
