package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.List;

/** Immutable SinglePointContext roots and aquifer geometry, independent of emitted OpenCL text. */
public final class GpuPointPlan {
    /** Point roots in surface/erosion/depth/floodedness/spread/lava callback order. */
    private static final List<String> FIELDS = List.of("initial_density_without_jaggedness", "erosion", "depth",
        "fluid_level_floodedness", "fluid_level_spread", "lava");
    /** Shared flat-cache plane layout. */
    public final GpuGraphPlan region;
    /** Immutable point roots, including zero for absent fields. */
    public final List<Node> roots;
    /** Dimension height in blocks and aquifer grid geometry in twelve-block rows/cells. */
    public final int height, minGridY, cellsY, cellsPerChunk;
    /** Whether the walk needs each chunk's own five-by-five flat-cache view; whether water counts as lava. */
    public final boolean surfacePerChunk, fluidLava;
    /** Accepted order-sensitive cache policy, or null for ordinary point evaluation. */
    public final GpuGraphPlan.Cache2d cache2d;
    /** Fluid-picker triples: inclusive start Y, fluid level, canonical fluid id. */
    private final int[] picker;

    /**
     * Captures the finalized graph analysis without retaining its CL source.
     * @param region shared region layouts
     * @param emitter finalized legacy planner
     */
    public GpuPointPlan(GpuGraphPlan region, ClEmitter emitter) {
        this.region = region;
        roots = FIELDS.stream().map(name -> emitter.router.getOrDefault(name, new Node.Const(0))).toList();
        height = emitter.height; minGridY = emitter.minGridY(); cellsY = emitter.cellsY(); cellsPerChunk = emitter.cellsPerChunk;
        surfacePerChunk = emitter.surfacePerChunk; fluidLava = emitter.fluidLava; cache2d = emitter.c2dKind;
        if (emitter.pickerIntervals == null) {
            picker = new int[]{Integer.MIN_VALUE, -54, 3, Math.min(-54, emitter.seaLevel), emitter.seaLevel, 2};
        } else {
            picker = new int[emitter.pickerIntervals.size() * 3];
            for (int i = 0; i < emitter.pickerIntervals.size(); i++) System.arraycopy(emitter.pickerIntervals.get(i), 0, picker, i * 3, 3);
        }
    }

    /** @param plan shared graph analysis, independent of a code generator */
    public GpuPointPlan(GpuGraphPlanner.Plan plan) {
        region = plan.region; roots = FIELDS.stream().map(name -> plan.router.getOrDefault(name, new Node.Const(0))).toList();
        height = plan.height; minGridY = plan.minGridY; cellsY = plan.cellsY; cellsPerChunk = plan.cellsPerChunk;
        surfacePerChunk = plan.surfacePerChunk; fluidLava = plan.options.fluidLava(); cache2d = plan.cache2d;
        picker = plan.options.picker(plan.seaLevel);
    }

    /** @return independent picker triples for Bindings.table */
    public int[] picker() { return picker.clone(); }
}
