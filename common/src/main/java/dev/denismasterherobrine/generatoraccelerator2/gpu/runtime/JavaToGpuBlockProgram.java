package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuBlockPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns the generated FP64 block program and its primitive noise/spline tables, borrowing all region and batch data. */
public final class JavaToGpuBlockProgram implements AutoCloseable {
    /** Owned native graph resources. */
    private final JavaToGpuGraphProgram graph;
    /** Immutable geometry, in blocks/elements. */
    private final int height, cellWidth, cellHeight, rootCount, flatCount, hoistCount, cellsPerChunk;
    /** Corner, aquifer, liquid-region and density-probe buffer policies. */
    private final boolean perChunk, aquifers, liquids, densityProbe, recheck;

    /**
     * Compiles the block/vein callbacks and FP64 decision library in the existing device context.
     * @param device existing binding, context and queues
     * @param plan finalized graph and decision settings
     * @param specs normal noise descriptors
     * @param blended blended noise descriptors
     * @param densityProbe whether to write the existing diagnostic density buffer
     * @throws RuntimeException for unsupported graphs, device limits, compilation or allocation failures
     */
    public JavaToGpuBlockProgram(GpuDevice device, GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe) {
        this(device, plan, specs, blended, densityProbe, false);
    }

    /**
     * Creates the sparse certified FP64 block recheck over per-chunk cval planes.
     * @param device existing device
     * @param plan graph and decision settings
     * @param specs normal noises
     * @param blended blended noises
     * @return owned sparse block stage
     */
    public static JavaToGpuBlockProgram recheck(GpuDevice device, GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return new JavaToGpuBlockProgram(device, plan, specs, blended, false, true);
    }

    /**
     * Compiles one corner-buffer and work-list variant, retaining only primitive launch geometry.
     * @param device existing context and queues
     * @param plan finalized graph settings
     * @param specs normal noises
     * @param blended blended noises
     * @param densityProbe whether to write region-indexed density diagnostics
     * @param recheck whether to consume a sparse cell list
     */
    private JavaToGpuBlockProgram(GpuDevice device, GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe, boolean recheck) {
        height = plan.height; cellWidth = plan.region.cellWidth(); cellHeight = plan.region.cellHeight();
        rootCount = plan.region.corners().size(); flatCount = plan.region.flats().size(); hoistCount = plan.region.blockHoisted().size();
        cellsPerChunk = plan.cellsPerChunk; perChunk = plan.perChunkCorners || recheck; aquifers = plan.aquifers; liquids = plan.liquidRegions;
        this.densityProbe = densityProbe; this.recheck = recheck;
        graph = new JavaToGpuGraphProgram(device, GpuJavaEmitter.compileBlock(plan, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device())), densityProbe, recheck), "block");
    }

    /** @return native block kernel handle for profiling, valid before close */
    public long handle() { return graph.kernel().handle(); }

    /**
     * Binds the previous pipeline's buffers and enqueues a complete batch after the region or per-chunk-corner producer event.
     * All lengths describe logical active data, independent of pooled capacity. The caller owns the returned event and dependency.
     * @param queue producer queue
     * @param flat borrowed flat planes
     * @param corners borrowed shared or per-chunk corner planes
     * @param hoist borrowed block-column values
     * @param output borrowed decided bytes
     * @param density borrowed region-indexed density probe, or output when the probe is disabled
     * @param list borrowed active region chunk indices
     * @param cells borrowed region aquifer cells
     * @param liquid borrowed liquid-region table, or an existing nonempty dummy
     * @param structures borrowed structure buffers and logical ranges
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param bx0 first region block X, aligned to 16
     * @param bz0 first region block Z, aligned to 16
     * @param ncz shared density-corner Z count
     * @param ncy vertical density-corner count
     * @param side square region width/depth in chunks
     * @param count positive active listed chunk count
     * @param oreLo ore positional factory low seed
     * @param oreHi ore positional factory high seed
     * @param dependency borrowed producer event, or zero
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for inconsistent geometry or missing structure ranges
     * @throws ArithmeticException if logical indexing would overflow
     * @throws IllegalStateException if closed
     */
    public long launch(long queue, long flat, long corners, long hoist, long output, long density, long list, long cells, long liquid,
                       JavaToGpuChunkCornerProgram.Structures structures, int qx0, int qz0, int nqx, int nqz, int bx0, int bz0,
                       int ncz, int ncy, int side, int count, long oreLo, long oreHi, long dependency) {
        if (recheck) throw new IllegalStateException("Sparse block program requires launchRecheck");
        return launchRecheck(queue, flat, corners, hoist, output, density, list, cells, liquid, structures,
            qx0, qz0, nqx, nqz, bx0, bz0, ncz, ncy, side, count, oreLo, oreHi, list, list, 0, dependency);
    }

    /**
     * Runs the prepared variant; sparse launches evaluate up to min(counts[0],capacity) cells and retain all other block bytes.
     * The full entry uses capacity zero and ignores the list/count buffers.
     * @param queue batch or side queue
     * @param flat borrowed flat planes
     * @param corners borrowed full or cval corner planes
     * @param hoist borrowed block-column values
     * @param output borrowed decided bytes
     * @param density borrowed density probe or unused dummy
     * @param list borrowed region chunk indices
     * @param cells borrowed region aquifer cells
     * @param liquid borrowed liquid-region entries or unused dummy
     * @param structures borrowed structure buffers and ranges
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param bx0 first region block X
     * @param bz0 first region block Z
     * @param ncz shared corner Z count
     * @param ncy vertical corner count
     * @param side region width/depth in chunks
     * @param count active listed chunk count
     * @param oreLo ore factory low seed
     * @param oreHi ore factory high seed
     * @param recheckList borrowed uncertain cell indices
     * @param counts borrowed certified counters, at least two ints for sparse mode
     * @param capacity positive sparse-list capacity, zero for the full entry
     * @param dependency borrowed producer event, or zero
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for inconsistent dimensions or capacity
     * @throws ArithmeticException for index overflow
     * @throws IllegalStateException if closed
     */
    public long launchRecheck(long queue, long flat, long corners, long hoist, long output, long density, long list, long cells, long liquid,
                              JavaToGpuChunkCornerProgram.Structures structures, int qx0, int qz0, int nqx, int nqz, int bx0, int bz0,
                              int ncz, int ncy, int side, int count, long oreLo, long oreHi, long recheckList, long counts, int capacity, long dependency) {
        KernelBindings kernel = graph.kernel();
        if (recheck ? capacity <= 0 : capacity != 0) throw new IllegalArgumentException("Invalid JavaToGpu block-list capacity");
        if (side <= 0 || count <= 0 || count > (long) side * side || (bx0 & 15) != 0 || (bz0 & 15) != 0
            || ncz != (long) side * (16 / cellWidth) + 1 || ncy != height / cellHeight + 1) {
            throw new IllegalArgumentException("Invalid JavaToGpu block geometry");
        }
        int blocksPerSide = Math.multiplyExact(side, 16), regionChunks = Math.multiplyExact(side, side);
        JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, nqx, nqz, 4);
        int plane = Math.multiplyExact(nqx, nqz), blockColumns = Math.multiplyExact(blocksPerSide, blocksPerSide);
        int blocks = Math.multiplyExact(Math.multiplyExact(count, 256), height);
        int cornerColumns = perChunk ? Math.multiplyExact(count, (16 / cellWidth + 1) * (16 / cellWidth + 1)) : Math.multiplyExact(ncz, ncz);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(plane, flatCount)));
        kernel.buffer(4, corners, Math.max(1, Math.multiplyExact(Math.multiplyExact(cornerColumns, ncy), rootCount)));
        kernel.buffer(5, hoist, Math.max(1, Math.multiplyExact(blockColumns, hoistCount)));
        kernel.buffer(6, output, blocks);
        kernel.buffer(7, density, densityProbe ? Math.multiplyExact(Math.multiplyExact(regionChunks, 256), height) : 1);
        kernel.buffer(8, list, count);
        kernel.buffer(9, cells, aquifers ? Math.multiplyExact(Math.multiplyExact(regionChunks, cellsPerChunk), 5) : 1);
        kernel.buffer(10, structures.pieces(), Math.max(1, structures.pieceInts()));
        kernel.buffer(11, structures.junctions(), Math.max(1, structures.junctionInts()));
        kernel.buffer(12, structures.index(), Math.multiplyExact(count, 8));
        kernel.buffer(13, structures.kernel(), structures.kernelFloats());
        kernel.buffer(14, structures.enhanced(), Math.max(1, structures.enhancedInts()));
        kernel.buffer(15, liquid, liquids ? Math.multiplyExact(count, 257) : 1);
        kernel.i32(16, qx0); kernel.i32(17, qz0); kernel.i32(18, nqx); kernel.i32(19, nqz);
        kernel.i32(20, bx0); kernel.i32(21, bz0); kernel.i32(22, ncz); kernel.i32(23, ncy);
        kernel.i32(24, side); kernel.i32(25, count); kernel.i64(26, oreLo); kernel.i64(27, oreHi);
        kernel.buffer(28, recheckList, recheck ? capacity : count); kernel.buffer(29, counts, recheck ? 2 : count); kernel.i32(30, capacity);
        int work = recheck ? Math.multiplyExact(capacity, Math.multiplyExact(cellWidth * cellWidth, cellHeight)) : blocks;
        return kernel.launch(queue, work, 128, dependency);
    }

    /** Releases only the program, kernel and three owned primitive tables, after queued work completes. */
    @Override
    public void close() { graph.close(); }
}
