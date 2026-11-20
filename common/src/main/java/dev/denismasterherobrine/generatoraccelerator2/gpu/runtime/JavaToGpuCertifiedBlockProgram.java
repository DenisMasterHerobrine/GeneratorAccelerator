package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuBlockPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuCertifiedEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns certified block code and three primitive tables; all region/batch buffers and producer events remain borrowed. */
public final class JavaToGpuCertifiedBlockProgram implements AutoCloseable {
    /** Owned program/kernel/tables. */
    private final JavaToGpuGraphProgram graph;
    /** Primitive geometry and producer plane counts, in blocks/elements. */
    private final int height, cw, ch, roots, flats, hoists, cells;
    /** Compile-time buffer policies. */
    private final boolean perChunk, aquifers, liquids, densityProbe;

    /**
     * Compiles certified BLOCK/VEIN helpers and uploads tables in the existing device context.
     *
     * @param device existing device
     * @param plan finalized plan
     * @param specs normal noises
     * @param blended blended noises
     *
     * @param densityProbe whether to write diagnostic triples
     * @param perturb whether to perturb density within its bound for tests
     */
    public JavaToGpuCertifiedBlockProgram(GpuDevice device, GpuBlockPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean densityProbe, boolean perturb) {
        height = plan.height; cw = plan.region.cellWidth(); ch = plan.region.cellHeight(); roots = plan.region.corners().size();
        flats = plan.region.flats().size(); hoists = plan.region.blockHoisted().size(); cells = plan.cellsPerChunk;
        perChunk = plan.perChunkCorners; aquifers = plan.aquifers; liquids = plan.liquidRegions; this.densityProbe = densityProbe;
        graph = new JavaToGpuGraphProgram(device, GpuCertifiedEmitter.compileBlock(plan, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device())), densityProbe, perturb), "block");
    }

    /**
     * @return native handle for profiling, valid until close */
    public long handle() { return graph.kernel().handle(); }

    /**
     * Enqueues certified decisions and CAS-listing, with logical lengths independent of pooled capacities.
     *
     * @param queue batch queue
     * @param flat region flat planes
     * @param corners shared or per-chunk corner values
     * @param errors corner bounds/masks
     *
     * @param hoist block hoists
     * @param output decided bytes
     * @param density diagnostic triples or live dummy
     * @param list listed region indices
     *
     * @param cellData region aquifer statuses
     * @param liquid liquid-region entries or dummy
     * @param structures borrowed structure ranges
     *
     * @param flags cell flags
     * @param recheck bounded cell list
     * @param counts twelve counters
     * @param levels per-region-chunk maximum fluid levels
     *
     * @param capacity positive cell-list capacity
     * @param qx0 flat quart X
     * @param qz0 flat quart Z
     * @param nqx flat width
     * @param nqz flat depth
     *
     * @param bx0 aligned region block X
     * @param bz0 aligned region block Z
     * @param ncz shared corner depth
     * @param ncy vertical corner count
     *
     * @param side square region width
     * @param count active listed chunks
     * @param oreLo ore seed low
     * @param oreHi ore seed high
     *
     * @param dependency borrowed producer event or zero
     *
     * @return caller-owned completion event
     * @throws IllegalArgumentException for inconsistent geometry or capacity
     * @throws ArithmeticException for logical indexing overflow
     */
    public long launch(long queue, long flat, long corners, long errors, long hoist, long output, long density, long list, long cellData, long liquid,
                       JavaToGpuChunkCornerProgram.Structures structures, long flags, long recheck, long counts, long levels, int capacity,
                       int qx0, int qz0, int nqx, int nqz, int bx0, int bz0, int ncz, int ncy, int side, int count, long oreLo, long oreHi, long dependency) {
        var kernel = graph.kernel();
        if (side <= 0 || count <= 0 || count > (long) side * side || capacity <= 0 || structures == null
            || (bx0 & 15) != 0 || (bz0 & 15) != 0 || ncz != (long) side * (16 / cw) + 1 || ncy != height / ch + 1) {
            throw new IllegalArgumentException("Invalid JavaToGpu certified block geometry/capacity");
        }
        int blockSide = Math.multiplyExact(side, 16), regionChunks = Math.multiplyExact(side, side);
        JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, blockSide, blockSide, 1);
        int blocks = Math.multiplyExact(Math.multiplyExact(count, 256), height);
        int cornerColumns = perChunk ? Math.multiplyExact(count, (16 / cw + 1) * (16 / cw + 1)) : Math.multiplyExact(ncz, ncz);
        int cornerLength = Math.max(1, Math.multiplyExact(Math.multiplyExact(cornerColumns, ncy), roots));
        int cellCount = Math.multiplyExact(Math.multiplyExact(count, (16 / cw) * (16 / cw)), height / ch);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(Math.multiplyExact(nqx, nqz), flats)));
        kernel.buffer(4, corners, cornerLength); kernel.buffer(5, errors, cornerLength);
        kernel.buffer(6, hoist, Math.max(1, Math.multiplyExact(Math.multiplyExact(blockSide, blockSide), hoists)));
        kernel.buffer(7, output, blocks); kernel.buffer(8, density, densityProbe ? Math.multiplyExact(Math.multiplyExact(regionChunks, 256 * height), 3) : 1);
        kernel.buffer(9, list, count); kernel.buffer(10, cellData, aquifers ? Math.multiplyExact(Math.multiplyExact(regionChunks, cells), 5) : 1);
        kernel.buffer(11, structures.pieces(), Math.max(1, structures.pieceInts())); kernel.buffer(12, structures.junctions(), Math.max(1, structures.junctionInts()));
        kernel.buffer(13, structures.index(), Math.multiplyExact(count, 8)); kernel.buffer(14, structures.kernel(), structures.kernelFloats());
        kernel.buffer(15, structures.enhanced(), Math.max(1, structures.enhancedInts())); kernel.buffer(16, liquid, liquids ? Math.multiplyExact(count, 257) : 1);
        kernel.buffer(17, flags, cellCount); kernel.buffer(18, recheck, capacity); kernel.buffer(19, counts, 12); kernel.buffer(20, levels, aquifers ? regionChunks : 1);
        kernel.i32(21, qx0); kernel.i32(22, qz0); kernel.i32(23, nqx); kernel.i32(24, nqz); kernel.i32(25, bx0); kernel.i32(26, bz0);
        kernel.i32(27, ncz); kernel.i32(28, ncy); kernel.i32(29, side); kernel.i32(30, count); kernel.i64(31, oreLo); kernel.i64(32, oreHi); kernel.i32(33, capacity);
        return kernel.launch(queue, blocks, 128, dependency);
    }

    /** Releases only owned program/kernel/tables after queued work has finished. */
    @Override public void close() { graph.close(); }
}
