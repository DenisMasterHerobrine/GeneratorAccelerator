package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;

/** Closed-form aquifer status cases with vanilla RNG centres and independent column-conflict detection. */
public final class PointFixture {
    /** Negative square region origin and shape, in chunks/quarts. */
    public static final int CX = -2, CZ = -3, SIDE = 2, NQ = SIDE * 4 + 1, SX = SIDE * 4 + 23, SZ = SIDE * 4 + 15;
    /** Aquifer positional factory seeds. */
    public static final long LOW = 1234567, HIGH = -7654321;

    /** Prevents construction of the static fixture. */
    private PointFixture() {}

    /**
     * Independent inputs and expected outputs, excluding sentinel tails.
     * @param plan point roots and geometry
     * @param surface synthetic preliminary heights
     * @param flat prefilled region flat planes, or a one-element dummy
     * @param cells expected x/y/z/level/type records
     * @param conflicts expected bitwise capture conflicts
     */
    public record Data(GpuPointPlan plan, int[] surface, double[] flat, int[] cells, int[] conflicts) {}

    /**
     * Builds uniform high-surface cases whose fluid decision has a closed form, or overflow/early-return cases.
     * @param scenario 0=global, 1=randomized+lava, 2=dry, 3=deep-dark, 4=Y capture,
     *                 5=skipped capture, 6=signed-zero capture, 7=missing surface overflow, 8=flat boundaries, 9=NaN capture
     * @return independent oracle and point plan
     */
    public static Data create(int scenario) {
        Node y = new Node.YGradient(-1000, 1000, -0.1, 0.1);
        Node child = scenario == 6 || scenario == 9 ? new Node.RangeChoice(y, -100, 0,
            new Node.Const(scenario == 6 ? -0.0 : Double.NaN), new Node.Const(0.0), -1, 1) : y;
        Node marker = new Node.Marker(Node.MarkerType.CACHE_2D, child, null, -1, 1);
        Node.Marker flatMarker = new Node.Marker(Node.MarkerType.FLAT_CACHE, new Node.Const(1), null, -1, 1);
        Node flooded = switch (scenario) {
            case 0, 7 -> new Node.Const(1);
            case 1 -> new Node.Const(0.6);
            case 4, 6, 9 -> marker;
            case 8 -> flatMarker;
            case 3 -> marker;
            case 5 -> new Node.RangeChoice(new Node.Const(1), 0, 0.5, marker, new Node.Const(-1), -1, 1);
            default -> new Node.Const(-1);
        };
        var emitter = new ClEmitter(ClEmitter.Prec.F64, true, List.of(), List.of(), List.of(), new Node.Const(1),
            Map.of("initial_density_without_jaggedness", new Node.Const(0), "erosion", new Node.Const(scenario == 3 ? -1 : 0),
                "depth", new Node.Const(1), "fluid_level_floodedness", flooded, "fluid_level_spread", new Node.Const(-0.91),
                "lava", new Node.Const(0.31)), 4, 8, -64, 128, 60);
        if (scenario >= 3 && scenario <= 6 || scenario == 9) emitter.c2dKind = GpuGraphPlan.Cache2d.FLOODED;
        var plan = new GpuPointPlan(new GpuGraphPlan(scenario == 8 ? List.of(flatMarker) : List.of(), List.of(), List.of(), 4, 8, -64), emitter);
        int count = SIDE * SIDE * plan.cellsPerChunk;
        int[] cells = new int[count * 5], conflicts = new int[count], surfaces = new int[SX * SZ];
        Arrays.fill(surfaces, scenario == 7 ? Integer.MAX_VALUE : 200);
        double[] captured = new double[count];
        double[] flat = new double[scenario == 8 ? NQ * NQ : 1];
        for (int i = 0; i < flat.length; i++) flat[i] = i % 3 == 0 ? -1 : 1;
        var factory = new XoroshiroRandomSource.XoroshiroPositionalRandomFactory(LOW, HIGH);
        for (int g = 0; g < count; g++) {
            int b = g / plan.cellsPerChunk, ci = g % plan.cellsPerChunk;
            var random = factory.at(CX + b / SIDE - 1 + ci % 3, plan.minGridY + ci / 9, CZ + b % SIDE - 1 + (ci / 3) % 3);
            int x = (CX + b / SIDE - 1 + ci % 3) * 16 + random.nextInt(10);
            int yBlock = (plan.minGridY + ci / 9) * 12 + random.nextInt(9);
            int z = (CZ + b % SIDE - 1 + (ci / 3) % 3) * 16 + random.nextInt(10);
            int level = scenario == 0 || scenario == 7 ? (yBlock < -54 ? -54 : 60)
                : scenario == 1 ? Math.floorDiv(yBlock, 40) * 40 + 8 : -32512;
            if (scenario == 8) {
                int dx = (x >> 2) - (CX + b / SIDE) * 4, dz = (z >> 2) - (CZ + b % SIDE) * 4;
                boolean inside = dx >= 0 && dx < 5 && dz >= 0 && dz < 5;
                int index = ((x >> 2) - CX * 4) * NQ + ((z >> 2) - CZ * 4);
                level = !inside || flat[index] > 0 ? (yBlock < -54 ? -54 : 60) : -32512;
            }
            int type = yBlock < -54 || scenario == 1 && level <= -10 ? 3 : 2;
            cells[g * 5] = x; cells[g * 5 + 1] = yBlock; cells[g * 5 + 2] = z;
            cells[g * 5 + 3] = level; cells[g * 5 + 4] = type;
            captured[g] = scenario == 6 || scenario == 9 ? (yBlock < 0 ? (scenario == 6 ? -0.0 : Double.NaN) : 0.0)
                : Mth.clampedMap(yBlock, -1000, 1000, -0.1, 0.1);
        }
        if (scenario == 4 || scenario == 6 || scenario == 9) {
            for (int g = 0; g < count; g++) for (int j = g / plan.cellsPerChunk * plan.cellsPerChunk; j < (g / plan.cellsPerChunk + 1) * plan.cellsPerChunk; j++) {
                if (cells[g * 5] == cells[j * 5] && cells[g * 5 + 2] == cells[j * 5 + 2]
                    && Double.doubleToRawLongBits(captured[g]) != Double.doubleToRawLongBits(captured[j])) conflicts[g] = 1;
            }
        }
        return new Data(plan, surfaces, flat, cells, conflicts);
    }
}
