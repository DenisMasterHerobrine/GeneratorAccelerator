package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.program.Interpreter;
import java.util.List;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Shared corner oracle with deliberately independent flat and hoist producer buffers. */
public final class CornerFixture {
    /** First corner Y, vertical spacing and number of Y corners, in blocks/blocks/elements respectively. */
    public static final int MIN_Y = -32, CELL_HEIGHT = 8, NCY = 9;

    /** Prevents construction of a static fixture. */
    private CornerFixture() {}

    /**
     * Primitive corner inputs and plane-major CPU oracle values.
     * @param plan immutable region layout
     * @param specs normal noises
     * @param flat flat input planes
     * @param hoist interleaved hoist input
     * @param expected corner output planes
     */
    public record Data(GpuGraphPlan plan, List<NoiseSpec> specs, double[] flat, double[] hoist, double[] expected) {}

    /** @return fixture whose hoist input intentionally differs from recomputing its graph */
    public static Data create() {
        var columns = HoistFixture.create();
        var hoisted = columns.plan().hoisted();
        List<Node> corners = roots(hoisted.get(0), hoisted.get(1), hoisted.get(2), columns.plan().flats().getFirst(), columns.specs().getFirst());
        GpuGraphPlan plan = new GpuGraphPlan(columns.plan().flats(), hoisted, corners,
            HoistFixture.CELL_WIDTH, CELL_HEIGHT, MIN_Y);
        double[] hoist = new double[columns.expected().length];
        for (int i = 0; i < hoist.length; i++) hoist[i] = 100 + i * 0.125;
        int count = HoistFixture.NCX * HoistFixture.NCZ * NCY;
        double[] expected = new double[count * corners.size()];
        Interpreter oracle = new Interpreter(columns.specs(), List.of());
        for (int g = 0; g < count; g++) {
            int col = g / NCY;
            int x = HoistFixture.BX + col / HoistFixture.NCZ * HoistFixture.CELL_WIDTH;
            int z = HoistFixture.BZ + col % HoistFixture.NCZ * HoistFixture.CELL_WIDTH;
            int q = ((x >> 2) - HoistFixture.QX) * HoistFixture.NQZ + ((z >> 2) - HoistFixture.QZ);
            var context = new DensityFunction.SinglePointContext(x, MIN_Y + g % NCY * CELL_HEIGHT, z);
            var substituted = roots(new Node.Const(hoist[col * hoisted.size()]), new Node.Const(hoist[col * hoisted.size() + 1]),
                new Node.Const(hoist[col * hoisted.size() + 2]), new Node.Const(columns.flat()[q]), columns.specs().getFirst());
            for (int r = 0; r < corners.size(); r++) expected[r * count + g] = oracle.eval(substituted.get(r), context);
        }
        return new Data(plan, columns.specs(), columns.flat(), hoist, expected);
    }

    /**
     * Builds equivalent roots for buffered device reads and constant-substituted oracle evaluation.
     * @param a first hoist input
     * @param b second hoist input
     * @param c third hoist input
     * @param flat first flat input
     * @param spec normal noise bounds
     * @return corner planes in fixed order
     */
    private static List<Node> roots(Node a, Node b, Node c, Node flat, NoiseSpec spec) {
        Node y = new Node.YGradient(MIN_Y, MIN_Y + (NCY - 1) * CELL_HEIGHT, -2, 2);
        return List.of(new Node.Ap2(Node.Ap2Type.ADD, a, y, -1000, 1000),
            new Node.Ap2(Node.Ap2Type.MUL, b, y, -1000, 1000),
            new Node.Ap2(Node.Ap2Type.ADD, flat, c, -1000, 1000),
            new Node.Noise(0, 0.13, 0.19, spec.maxValue));
    }
}
