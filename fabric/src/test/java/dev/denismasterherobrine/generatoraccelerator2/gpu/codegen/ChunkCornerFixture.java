package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.beardifier.BeardifierFastPath;
import dev.denismasterherobrine.generatoraccelerator2.beardifier.EnhancedBeard;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter;
import dev.denismasterherobrine.generatoraccelerator2.mixin.gpu.BeardKernelAccessor;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

/** Listed-chunk oracle with different structures on shared borders, reordered region indices and enhanced adaptations. */
public final class ChunkCornerFixture {
    /** Square region width, cell geometry and first corner Y, in chunks/blocks/blocks/blocks. */
    public static final int SIDE = 2, CW = 4, CH = 8, MIN_Y = -16;
    /** Region block origin and flat quart extent. */
    public static final int BX = -32, BZ = -32, QX = -8, QZ = -8, NQ = 9;
    /** Density-corner Z extent, vertical corner count and local corner-column count. */
    public static final int NCZ = 9, NCY = 5, PC = 25;

    /** Prevents construction of a static fixture. */
    private ChunkCornerFixture() {}

    /**
     * Creates a shuffled unique sparse list, leaving inactive slots invalid so speculative reads are detectable.
     * @param active number of selected corners, from zero through SIDE squared times PC times NCY
     * @param capacity allocated sparse-list elements, at least active
     * @return selected indices followed by -1 sentinels
     */
    public static int[] sparseCorners(int active, int capacity) {
        int total = SIDE * SIDE * PC * NCY;
        if (active < 0 || active > total || capacity < active) throw new IllegalArgumentException("Invalid sparse test shape");
        int[] list = new int[capacity]; Arrays.fill(list, -1);
        for (int i = 0; i < active; i++) list[i] = (i * 137 + total - 1) % total;
        return list;
    }

    /**
     * Checks sparse writes against the independently computed complete chunk oracle, including untouched planes and pooled tails.
     * @param data independent full corner oracle
     * @param corners sparse indices, with at least active entries
     * @param active selected corner count
     * @param actual output initialized to 999 before execution
     */
    public static void verifySparse(Data data, int[] corners, int active, double[] actual) {
        boolean[] selected = new boolean[data.list().length * PC * NCY];
        for (int i = 0; i < active; i++) selected[corners[i]] = true;
        int roots = data.plan().corners().size(), samples = PC * NCY;
        for (int i = 0; i < actual.length; i++) {
            int li = i / (roots * samples), local = i % samples;
            double expected = i < data.expected().length && selected[li * samples + local] ? data.expected()[i] : 999;
            org.junit.jupiter.api.Assertions.assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual[i]), "sparse output " + i);
        }
    }

    /**
     * Primitive corner inputs plus vanilla/enhanced oracle densities and output planes.
     * @param plan immutable corner layout
     * @param specs normal noises
     * @param flat flat input
     * @param hoist hoisted input, deliberately unrelated to resampling its graph
     * @param list reordered region chunk indices
     * @param pieces packed pieces and enhanced entries
     * @param junctions vanilla junctions
     * @param index list-ordered structure metadata
     * @param kernel vanilla Gaussian table
     * @param enhanced enhanced adaptation headers and kernels
     * @param beard expected structure density per listed sample
     * @param expected complete DFC corner output in chunk/root/column/Y order
     */
    public record Data(GpuGraphPlan plan, List<NoiseSpec> specs, double[] flat, double[] hoist, int[] list,
                       int[] pieces, int[] junctions, int[] index, float[] kernel, int[] enhanced,
                       double[] beard, double[] expected) {}

    /** @return independent structure and corner oracle inputs, with empty, vanilla and enhanced chunks */
    public static Data create() {
        NoiseSpec noise = DensityFixture.create().spec();
        Node.Marker flat = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.Unsupported(null, "must read flat", -1, 1), null, -1, 1);
        Node hoisted = new Node.Noise(0, 0.1, 0, noise.maxValue);
        var plan = new GpuGraphPlan(List.of(flat), List.of(hoisted),
            roots(flat, hoisted, new Node.Beardifier(null, -10, 10)), CW, CH, MIN_Y);
        double[] flatValues = new double[NQ * NQ], hoistValues = new double[NCZ * NCZ];
        for (int i = 0; i < flatValues.length; i++) flatValues[i] = (i - 40) * 0.03125;
        for (int i = 0; i < hoistValues.length; i++) hoistValues[i] = (i + 3) * -0.0625;
        int[] list = {3, 0, 2, 1};
        int[] index = new int[list.length * 8];
        var packedPieces = new ArrayList<Integer>();
        var packedJunctions = new ArrayList<Integer>();
        var table = new EnhancedBeard.Table();
        var vanilla = new ArrayList<Beardifier>();
        var extras = new ArrayList<EnhancedBeard.Chunk>();
        for (int li = 0; li < list.length; li++) {
            int ox = BX + list[li] / SIDE * 16, oz = BZ + list[li] % SIDE * 16;
            List<Beardifier.Rigid> rigid = new ArrayList<>();
            List<JigsawJunction> junctions = new ArrayList<>();
            if (li != 0) {
                for (TerrainAdjustment adjustment : TerrainAdjustment.values()) {
                    rigid.add(new Beardifier.Rigid(new BoundingBox(ox + 3, -5, oz + 3, ox + 15, 4, oz + 15), adjustment, li - 2));
                }
                junctions.add(new JigsawJunction(ox + 15, 1, oz + 9, 0, StructureTemplatePool.Projection.RIGID));
                junctions.add(new JigsawJunction(ox + 4, -3, oz + 16, 0, StructureTemplatePool.Projection.RIGID));
            }
            Boolean previous = BeardifierFastPath.override;
            BeardifierFastPath.override = false;
            try {
                vanilla.add(new Beardifier(new ObjectArrayList<>(rigid).iterator(), new ObjectArrayList<>(junctions).iterator()));
            } finally {
                BeardifierFastPath.override = previous;
            }
            var extra = enhanced(li, ox, oz);
            extras.add(extra);
            int[] enhancedEntries = EnhancedBeard.entries(extra, table);
            int at = li * 8;
            index[at] = packedPieces.size() / 8;
            index[at + 1] = rigid.size();
            index[at + 2] = packedJunctions.size() / 3;
            index[at + 3] = junctions.size();
            index[at + 4] = enhancedEntries.length / 8;
            for (var piece : rigid) {
                var box = piece.box();
                for (int value : new int[]{box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(),
                    piece.terrainAdjustment().ordinal(), piece.groundLevelDelta()}) packedPieces.add(value);
            }
            for (int value : enhancedEntries) packedPieces.add(value);
            for (var junction : junctions) {
                packedJunctions.add(junction.getSourceX()); packedJunctions.add(junction.getSourceGroundY()); packedJunctions.add(junction.getSourceZ());
            }
        }
        int count = list.length * PC * NCY;
        double[] beard = new double[count], expected = new double[count * plan.corners().size()];
        Interpreter oracle = new Interpreter(List.of(noise), List.of());
        for (int g = 0; g < count; g++) {
            int li = g / (PC * NCY), column = g % (PC * NCY) / NCY, cy = g % NCY;
            int ix = list[li] / SIDE, iz = list[li] % SIDE;
            int lx = column / 5, lz = column % 5;
            int x = BX + ix * 16 + lx * CW, z = BZ + iz * 16 + lz * CW, y = MIN_Y + cy * CH;
            var context = new DensityFunction.SinglePointContext(x, y, z);
            double sum = vanilla.get(li).compute(context);
            // The packed implementation accumulates enhanced terms directly into vanilla's running sum.
            // Evaluate each enhanced entry separately to preserve that addition order in the independent object oracle.
            var extra = extras.get(li);
            for (var piece : extra.pieces()) sum += EnhancedBeard.density(
                new EnhancedBeard.Chunk(extra.kind(), List.of(piece), List.of(), null), x, y, z, null);
            for (var junction : extra.junctions()) sum += EnhancedBeard.density(
                new EnhancedBeard.Chunk(extra.kind(), List.of(), List.of(junction), null), x, y, z, null);
            beard[g] = sum;
            int q = ((x >> 2) - QX) * NQ + ((z >> 2) - QZ);
            int h = (ix * 4 + lx) * NCZ + iz * 4 + lz;
            var substituted = roots(new Node.Const(flatValues[q]), new Node.Const(hoistValues[h]), new Node.Const(sum));
            for (int r = 0; r < substituted.size(); r++) {
                expected[((li * substituted.size() + r) * PC + column) * NCY + cy] = oracle.eval(substituted.get(r), context);
            }
        }
        return new Data(plan, List.of(noise), flatValues, hoistValues, list,
            packedPieces.stream().mapToInt(Integer::intValue).toArray(), packedJunctions.stream().mapToInt(Integer::intValue).toArray(),
            index, BeardKernelAccessor.ga2$beardKernel().clone(), table.pack(a -> -1), beard, expected);
    }

    /**
     * Creates both enhancement kinds, inversion, exact-root/approximate-root and carve/beard gates.
     * @param listedChunk list position, with first two chunks having no enhanced entries
     * @param x chunk block origin X
     * @param z chunk block origin Z
     * @return independent enhanced object oracle
     */
    private static EnhancedBeard.Chunk enhanced(int listedChunk, int x, int z) {
        List<EnhancedBeard.Piece> pieces = new ArrayList<>();
        List<EnhancedBeard.Junction> junctions = new ArrayList<>();
        if (listedChunk >= 2) {
            int size = 24;
            float[] kernel = new float[size * size * size];
            for (int i = 0; i < kernel.length; i++) kernel[i] = 0.125f + (i % 31) * 0.015625f;
            for (var kind : EnhancedBeard.Kind.values()) {
                for (int flags = 0; flags < 8; flags++) {
                    var adaptation = new EnhancedBeard.Adaptation(kind, size, kernel, 1, -1,
                        (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0, 0, null, listedChunk == 3);
                    pieces.add(new EnhancedBeard.Piece(x + 2, -4, z + 2, x + 14, 4, z + 14, adaptation));
                    junctions.add(new EnhancedBeard.Junction(x + 16, -1, z + 8, adaptation));
                }
            }
            pieces.add(new EnhancedBeard.Piece(x, -2, z, x + 8, 3, z + 8, null));
        }
        return new EnhancedBeard.Chunk(EnhancedBeard.Kind.YUNG, pieces, junctions, null);
    }

    /**
     * Creates the same corner graph for buffer reads and constant-substituted oracle inputs.
     * @param flat flat value
     * @param hoist hoist value
     * @param beard structure value
     * @return corner roots in plane order
     */
    private static List<Node> roots(Node flat, Node hoist, Node beard) {
        Node sum = new Node.Ap2(Node.Ap2Type.ADD, flat, hoist, -100, 100);
        Node density = new Node.Ap2(Node.Ap2Type.ADD, sum, beard, -100, 100);
        return List.of(beard, density, new Node.Ap2(Node.Ap2Type.ADD, density, new Node.YGradient(-16, 16, -1, 1), -100, 100));
    }
}
