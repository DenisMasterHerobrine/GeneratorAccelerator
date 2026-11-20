package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuClimatePlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns two climate entries and three noise/spline tables; tree, region and host-transfer buffers remain borrowed. */
public final class JavaToGpuClimateProgram implements AutoCloseable {
    /** Owned program/kernel/table resources. */
    private final JavaToGpuGraphProgram graph;
    /** Prepared entries with their common three tables bound. */
    private final KernelBindings climate, biome;
    /** Primitive layout counts, in planes/quarts/tree nodes/tree roots. */
    private final int flats, quartHeight, quartParameters, nodes, trees;
    /** Optional output policies. */
    private final boolean regions, targets, hand;
    /** Whether borrowed tree arguments have been assigned. */
    private boolean treesBound;

    /**
     * Compiles climate callbacks and both library entries, retaining primitive settings only.
     * @param device existing context and queues
     * @param plan graph and output policies
     * @param specs normal noises
     * @param blended blended noises
     * @param nodes positive number of packed tree nodes
     * @param trees positive number of tree roots, including missing roots
     * @throws IllegalArgumentException for empty tree layouts
     * @throws RuntimeException for compilation or allocation failures
     */
    public JavaToGpuClimateProgram(GpuDevice device, GpuClimatePlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, int nodes, int trees) {
        if (nodes <= 0 || trees <= 0) throw new IllegalArgumentException("Empty climate tree layout");
        Math.multiplyExact(nodes, 12);
        this.nodes = nodes; this.trees = trees; flats = plan.region.flats().size(); quartHeight = plan.height / 4; quartParameters = plan.quartParameters();
        regions = plan.regions; targets = plan.targets; hand = plan.hand;
        graph = new JavaToGpuGraphProgram(device, GpuJavaEmitter.compileClimate(plan, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device()))), "climate");
        try { climate = graph.kernel(); biome = graph.kernel("biome"); }
        catch (RuntimeException | Error failure) { graph.close(); throw failure; }
    }

    /** @return column entry handle, valid until close */
    public long climateHandle() { graph.kernel(); return climate.handle(); }

    /** @return biome entry handle, valid until close */
    public long biomeHandle() { graph.kernel(); return biome.handle(); }

    /**
     * Assigns externally owned tree buffers once during preparation; no tree buffers are allocated by this wrapper.
     * @param bounds twelve bounds per node
     * @param offsets squared seventh-axis terms
     * @param first first child ids
     * @param counts child counts
     * @param keys per-node biome keys, or a live dummy when handed lookup is disabled
     * @param roots root ids, or a live dummy outside region mode
     * @param defer placeholder flags, or a live dummy outside region mode
     */
    public void bindTrees(long bounds, long offsets, long first, long counts, long keys, long roots, long defer) {
        graph.kernel(); biome.buffer(5, bounds, Math.multiplyExact(nodes, 12)); biome.buffer(6, offsets, nodes);
        biome.buffer(7, first, nodes); biome.buffer(8, counts, nodes); biome.buffer(9, keys, hand ? nodes : 1);
        biome.buffer(10, roots, regions ? trees : 1); biome.buffer(11, defer, regions ? nodes : 1); treesBound = true;
    }

    /**
     * Validates complete square-region coverage and binds logical flat lengths plus the common scalars.
     * @param kernel selected entry
     * @param flat borrowed flat planes
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat width
     * @param nqz flat depth
     * @param cx0 region chunk X origin
     * @param cz0 region chunk Z origin
     * @param side positive square region side
     * @param scalar first scalar argument index
     * @return active region chunk count
     */
    private int geometry(KernelBindings kernel, long flat, int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, int scalar) {
        graph.kernel(); if (side <= 0) throw new IllegalArgumentException("Empty climate region");
        int chunks = Math.multiplyExact(side, side), width = Math.multiplyExact(side, 4);
        JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, Math.multiplyExact(cx0, 16), Math.multiplyExact(cz0, 16), width, width, 4);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(flats, Math.multiplyExact(nqx, nqz))));
        kernel.i32(scalar, qx0); kernel.i32(scalar + 1, qz0); kernel.i32(scalar + 2, nqx); kernel.i32(scalar + 3, nqz);
        kernel.i32(scalar + 4, cx0); kernel.i32(scalar + 5, cz0); kernel.i32(scalar + 6, side); kernel.i32(scalar + 7, chunks);
        return chunks;
    }

    /**
     * Enqueues column sampling and tie-counter reset after the borrowed producer event.
     * @param queue producer queue
     * @param flat flat planes
     * @param columns six doubles per region quart column
     * @param tieCount borrowed tie counter
     * @param qx0 flat quart X
     * @param qz0 flat quart Z
     * @param nqx flat width
     * @param nqz flat depth
     * @param cx0 region chunk X
     * @param cz0 region chunk Z
     * @param side square region side
     * @param dependency borrowed event, or zero for the same queue
     * @return caller-owned completion event
     */
    public long climate(long queue, long flat, long columns, long tieCount, int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, long dependency) {
        int chunks = geometry(climate, flat, qx0, qz0, nqx, nqz, cx0, cz0, side, 6);
        climate.buffer(4, columns, Math.multiplyExact(chunks, 96)); climate.buffer(5, tieCount, 1);
        return climate.launch(queue, Math.multiplyExact(chunks, 16), 64, dependency);
    }

    /**
     * Enqueues biome search over borrowed column/tree buffers, preserving optional output layouts and bounded tie records.
     * @param queue execution queue
     * @param flat flat planes
     * @param columns column roots
     * @param regionMap per-column region ids or live dummy
     * @param output biome leaf ids
     * @param fallbacks region-zero leaves or live dummy
     * @param targetBuffer packed targets or live dummy
     * @param handBuffer handed answers or live dummy
     * @param tieList seven-long records, with at least one allocated long when capacity is zero
     * @param tieCount tie counter
     * @param capacity nonnegative logical tie-record capacity
     * @param qx0 flat quart X
     * @param qz0 flat quart Z
     * @param nqx flat width
     * @param nqz flat depth
     * @param cx0 region chunk X
     * @param cz0 region chunk Z
     * @param side square region side
     * @param dependency borrowed producer event or zero
     * @return caller-owned completion event
     * @throws IllegalStateException when closed or trees have not been bound
     * @throws IllegalArgumentException for negative capacity or inconsistent geometry
     */
    public long biome(long queue, long flat, long columns, long regionMap, long output, long fallbacks, long targetBuffer, long handBuffer,
                      long tieList, long tieCount, int capacity, int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, long dependency) {
        graph.kernel(); if (!treesBound) throw new IllegalStateException("Climate trees have not been bound");
        if (capacity < 0) throw new IllegalArgumentException("Negative climate tie capacity");
        int chunks = geometry(biome, flat, qx0, qz0, nqx, nqz, cx0, cz0, side, 19), quarts = Math.multiplyExact(Math.multiplyExact(chunks, 16), quartHeight);
        biome.buffer(4, columns, Math.multiplyExact(chunks, 96)); biome.buffer(12, regionMap, regions ? Math.multiplyExact(chunks, 16) : 1);
        biome.buffer(13, output, quarts); biome.buffer(14, fallbacks, regions ? quarts : 1);
        biome.buffer(15, targetBuffer, targets ? Math.addExact(Math.multiplyExact(chunks, 96), Math.multiplyExact(quarts, quartParameters)) : 1);
        biome.buffer(16, handBuffer, hand ? Math.multiplyExact(quarts, 4) : 1); biome.buffer(17, tieList, Math.max(1, Math.multiplyExact(capacity, 7))); biome.buffer(18, tieCount, 1);
        biome.i32(27, trees); biome.i32(28, capacity); return biome.launch(queue, quarts, 64, dependency);
    }

    /** Releases only the owned program, both kernels and three primitive tables after queued work completes. */
    @Override public void close() { graph.close(); treesBound = false; }
}
