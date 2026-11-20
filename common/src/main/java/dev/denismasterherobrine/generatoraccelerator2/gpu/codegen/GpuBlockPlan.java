package dev.denismasterherobrine.generatoraccelerator2.gpu.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Immutable FP64 block/vein roots and decision settings captured after the existing graph analysis. */
public final class GpuBlockPlan {
    /** Region cache and density-cell layout, shared with corner producers. */
    public final GpuGraphPlan region;
    /** Final density and aquifer barrier roots, in callback order. */
    public final List<Node> blockRoots;
    /** Vein toggle/ridged/gap roots, in callback order. */
    public final List<Node> veinRoots;
    /** Marker identity to corner plane mapping. */
    private final Map<Node.Marker, Integer> interpolators;
    /** Block-hoisted expression identity to interleaved column index. */
    private final Map<Node, Integer> blockHoists;
    /** Dimension height, aquifer grid size and lowest grid Y, in blocks/cells/twelve-block rows. */
    public final int height, cellsPerChunk, minGridY;
    /** Decision and corner-buffer policies. */
    public final boolean perChunkCorners, aquifers, veins, fluidLava, liquidRegions;
    /** Global fluid-picker triples and canonical output state ids, copied at preparation time. */
    private final int[] picker, canonical;

    /**
     * Captures the finalized planner's primitive settings and graph identities without retaining its generated CL.
     * @param region immutable shared cache layout
     * @param emitter finalized legacy planner, after source analysis
     */
    public GpuBlockPlan(GpuGraphPlan region, ClEmitter emitter) {
        this.region = region;
        blockRoots = List.of(emitter.cellRoot, emitter.router.getOrDefault("barrier", new Node.Const(0)));
        veinRoots = List.of(emitter.router.getOrDefault("vein_toggle", new Node.Const(0)),
            emitter.router.getOrDefault("vein_ridged", new Node.Const(0)), emitter.router.getOrDefault("vein_gap", new Node.Const(0)));
        interpolators = Collections.unmodifiableMap(new IdentityHashMap<>(emitter.lerpIndex));
        Map<Node, Integer> hoists = new IdentityHashMap<>();
        for (int i = 0; i < region.blockHoisted().size(); i++) hoists.put(region.blockHoisted().get(i), i);
        blockHoists = Collections.unmodifiableMap(hoists);
        height = emitter.height; cellsPerChunk = emitter.cellsPerChunk; minGridY = emitter.minGridY();
        perChunkCorners = emitter.perChunkCorners; aquifers = emitter.aquifers; veins = emitter.veins;
        fluidLava = emitter.fluidLava; liquidRegions = emitter.liquidRegions;
        if (emitter.pickerIntervals == null) {
            picker = new int[]{Integer.MIN_VALUE, -54, 3, Math.min(-54, emitter.seaLevel), emitter.seaLevel, 2};
        } else {
            picker = new int[emitter.pickerIntervals.size() * 3];
            for (int i = 0; i < emitter.pickerIntervals.size(); i++) System.arraycopy(emitter.pickerIntervals.get(i), 0, picker, i * 3, 3);
        }
        canonical = emitter.canonicalIds == null ? new int[16] : emitter.canonicalIds.clone();
        if (emitter.canonicalIds == null) for (int i = 0; i < canonical.length; i++) canonical[i] = i;
    }

    /** @param plan shared backend-independent analysis, with no emitted source required */
    public GpuBlockPlan(GpuGraphPlanner.Plan plan) {
        region = plan.region; blockRoots = plan.blockRoots; veinRoots = plan.veinRoots;
        interpolators = plan.interpolators;
        Map<Node, Integer> hoists = new IdentityHashMap<>();
        for (int i = 0; i < region.blockHoisted().size(); i++) hoists.put(region.blockHoisted().get(i), i);
        blockHoists = Collections.unmodifiableMap(hoists);
        height = plan.height; cellsPerChunk = plan.cellsPerChunk; minGridY = plan.minGridY;
        perChunkCorners = plan.perChunkCorners; aquifers = plan.options.aquifers(); veins = plan.options.veins();
        fluidLava = plan.options.fluidLava(); liquidRegions = plan.options.liquidRegions();
        picker = plan.options.picker(plan.seaLevel); canonical = plan.options.canonical();
    }

    /** @return independent fluid-picker triples for Bindings.table */
    public int[] picker() { return picker.clone(); }

    /** @return independent canonical state ids for Bindings.table */
    public int[] canonical() { return canonical.clone(); }

    /**
     * Resolves an interpolator's previously produced corner plane by identity.
     * @param marker interpolated marker
     * @return root plane index
     * @throws IllegalArgumentException if no corner producer owns this marker
     */
    public int interpolationIndex(Node.Marker marker) {
        Integer index = interpolators.get(marker);
        if (index == null) throw new IllegalArgumentException("Unplanned GPU block interpolator");
        return index;
    }

    /**
     * Resolves a block-hoisted expression by identity.
     * @param node expression identity
     * @return block-column offset, or -1 when evaluated normally
     */
    public int blockHoistIndex(Node node) { return blockHoists.getOrDefault(node, -1); }
}
