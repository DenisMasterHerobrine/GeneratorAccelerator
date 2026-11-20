package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Hoist oracle with identity-distinct flat planes and negative, non-quart-aligned corner coordinates. */
public final class HoistFixture {
    /** Flat layout origin and dimensions, in quart columns. */
    public static final int QX = -4, QZ = -5, NQX = 6, NQZ = 7;
    /** Corner layout origin, in blocks, and dimensions, in corner columns. */
    public static final int BX = -11, BZ = -17, NCX = 7, NCZ = 9;
    /** Horizontal corner spacing in blocks. */
    public static final int CELL_WIDTH = 2;

    /** Prevents construction of a static test fixture. */
    private HoistFixture() {}

    /**
     * Independent primitive inputs and CPU-oracle output.
     * @param plan region graph and layouts
     * @param specs normal noises
     * @param flat two plane-major inputs
     * @param expected interleaved exact CPU values
     */
    public record Data(GpuGraphPlan plan, List<NoiseSpec> specs, double[] flat, double[] expected) {}

    /** @return fixture whose flat children are deliberately unsupported and must never be evaluated by hoist */
    public static Data create() {
        return create(false);
    }

    /**
     * Builds an oracle at density-corner or unit block spacing, while retaining the same two flat planes.
     * @param blocks whether expected values use one-block spacing
     * @return immutable layout and independent primitive inputs/output oracle
     */
    public static Data create(boolean blocks) {
        var noise = DensityFixture.create().spec();
        Node unsupported = new Node.Unsupported(null, "flat child must not run", -10, 10);
        Node.Marker first = new Node.Marker(Node.MarkerType.FLAT_CACHE, unsupported, null, -10, 10);
        Node.Marker second = new Node.Marker(Node.MarkerType.FLAT_CACHE, unsupported, null, -10, 10);
        var roots = roots(first, second, noise);
        var plan = new GpuGraphPlan(List.of(first, second), roots, List.of(), roots, CELL_WIDTH, 1, 0);
        double[] flat = new double[2 * NQX * NQZ];
        for (int i = 0; i < NQX * NQZ; i++) {
            flat[i] = (i - 20) * 0.125;
            flat[NQX * NQZ + i] = (i + 3) * -0.0625;
        }
        double[] expected = new double[NCX * NCZ * plan.hoisted().size()];
        Interpreter oracle = new Interpreter(List.of(noise), List.of());
        for (int column = 0; column < NCX * NCZ; column++) {
            int spacing = blocks ? 1 : CELL_WIDTH;
            int x = BX + column / NCZ * spacing, z = BZ + column % NCZ * spacing;
            int q = ((x >> 2) - QX) * NQZ + ((z >> 2) - QZ);
            var context = new DensityFunction.SinglePointContext(x, 0, z);
            var substituted = roots(new Node.Const(flat[q]), new Node.Const(flat[NQX * NQZ + q]), noise);
            for (int r = 0; r < substituted.size(); r++) {
                expected[column * substituted.size() + r] = oracle.eval(substituted.get(r), context);
            }
        }
        return new Data(plan, List.of(noise), flat, expected);
    }

    /**
     * Builds the same graph for device flat reads and independent constant substitution in the oracle.
     * @param a first flat value
     * @param b second flat value
     * @param noise noise bounds
     * @return roots in fixed interleaved order
     */
    private static List<Node> roots(Node a, Node b, NoiseSpec noise) {
        Node sum = new Node.Ap2(Node.Ap2Type.ADD, a, b, -20, 20);
        Node shifted = new Node.ShiftedNoise(a, new Node.Const(0), b, 0.13, 0, 0, noise.maxValue);
        Node doubled = new Node.Ap2(Node.Ap2Type.ADD, shifted, shifted, -2 * noise.maxValue, 2 * noise.maxValue);
        return List.of(sum, new Node.Marker(Node.MarkerType.CACHE_2D, doubled, null, doubled.min(), doubled.max()),
            new Node.Marker(Node.MarkerType.CACHE_ONCE, sum, null, sum.min(), sum.max()));
    }
}
