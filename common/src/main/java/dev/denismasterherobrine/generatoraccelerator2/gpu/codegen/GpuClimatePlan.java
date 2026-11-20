package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.List;

/** Immutable climate roots and output policies, captured after the existing planner's analysis. */
public final class GpuClimatePlan {
    /** Vanilla climate parameter order, matching packed targets and climate tree dimensions. */
    private static final List<String> FIELDS = List.of("temperature", "vegetation", "continents", "erosion", "depth", "ridges");
    /** Region flat-cache layout. */
    public final GpuGraphPlan region;
    /** Six SinglePointContext roots. */
    public final List<Node> roots;
    /** Dimension height in blocks, divisible by four. */
    public final int height;
    /** TerraBlender regions, Lithostitched targets and handed lookup output policies. */
    public final boolean regions, targets, hand;
    /** Per-root zero/one column policy; the remaining roots are evaluated once per quart. */
    private final int[] columns;

    /**
     * Captures finalized graph settings without retaining emitted CL or biome objects.
     * @param region region cache layouts
     * @param emitter finalized legacy analysis
     */
    public GpuClimatePlan(GpuGraphPlan region, ClEmitter emitter) {
        this.region = region; height = emitter.height;
        roots = FIELDS.stream().map(field -> emitter.router.getOrDefault(field, new Node.Const(0))).toList();
        boolean[] xz = emitter.climateColumns(); columns = new int[xz.length];
        for (int i = 0; i < xz.length; i++) columns[i] = xz[i] ? 1 : 0;
        regions = emitter.biomeRegions; targets = emitter.biomeTargets; hand = emitter.biomeHand;
        if (height <= 0 || height % 4 != 0) throw new IllegalArgumentException("Invalid climate height");
    }

    /** @param plan shared graph analysis, independent of emitted OpenCL and biome objects */
    public GpuClimatePlan(GpuGraphPlanner.Plan plan) {
        region = plan.region; height = plan.height;
        roots = FIELDS.stream().map(field -> plan.router.getOrDefault(field, new Node.Const(0))).toList();
        boolean[] xz = plan.climateColumns(); columns = new int[xz.length];
        for (int i = 0; i < xz.length; i++) columns[i] = xz[i] ? 1 : 0;
        regions = plan.options.biomeRegions(); targets = plan.options.biomeTargets(); hand = plan.options.biomeHand();
        if (height <= 0 || height % 4 != 0) throw new IllegalArgumentException("Invalid climate height");
    }

    /** @return independent column-policy constants for Bindings.table */
    public int[] columns() { return columns.clone(); }

    /** @return number of target parameters stored once per quart rather than once per column */
    public int quartParameters() { int n = 0; for (int column : columns) n += column == 0 ? 1 : 0; return n; }
}
