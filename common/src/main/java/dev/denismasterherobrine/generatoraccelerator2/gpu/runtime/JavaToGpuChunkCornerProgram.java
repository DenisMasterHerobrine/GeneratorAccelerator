package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** FP64 corner evaluation with each listed chunk's vanilla and enhanced structure adaptation. */
public final class JavaToGpuChunkCornerProgram implements AutoCloseable {
    /** Owned generated program and its primitive tables. */
    private final JavaToGpuGraphProgram program;
    /** Counts of flat planes, hoisted roots and corner planes per sample. */
    private final int flats, hoisted, roots;
    /** Cell dimensions and lowest corner Y, in blocks. */
    private final int cellWidth, cellHeight, minY;
    /** Whether the entry consumes a device-side sparse corner list and one work-item per root/sample. */
    private final boolean sparse;

    /**
     * Borrowed structure buffers and their logical element counts, independent of pooled capacity.
     * @param pieces packed piece buffer
     * @param pieceInts logical piece ints, including enhanced entries
     * @param junctions packed junction buffer
     * @param junctionInts logical junction ints
     * @param index eight-int per-listed-chunk metadata buffer
     * @param kernel vanilla float kernel buffer
     * @param kernelFloats logical kernel floats, at least 24 cubed
     * @param enhanced packed enhanced adaptation buffer
     * @param enhancedInts logical enhanced ints
     */
    public record Structures(long pieces, int pieceInts, long junctions, int junctionInts, long index,
                             long kernel, int kernelFloats, long enhanced, int enhancedInts) {
        /** Rejects malformed layouts before any driver argument binding. */
        public Structures {
            if (pieceInts < 0 || pieceInts % 8 != 0 || junctionInts < 0 || junctionInts % 3 != 0
                || kernelFloats < 24 * 24 * 24 || enhancedInts < 0) {
                throw new IllegalArgumentException("Invalid JavaToGpu structure buffer layout");
            }
        }
    }

    /**
     * Compiles listed-chunk roots and uploads independent primitive noise/spline tables.
     * @param device externally owned device/context/queues
     * @param plan immutable corner layout
     * @param specs normal noises
     * @param blended blended noises
     * @throws RuntimeException if compilation or native preparation fails
     */
    public JavaToGpuChunkCornerProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        this(device, plan, specs, blended, false);
    }

    /**
     * Compiles the sparse FP64 variant used after certified corner-list construction.
     * @param device existing device/context/queues
     * @param plan immutable geometry and corner roots
     * @param specs normal noises
     * @param blended blended noises
     * @return owned sparse stage using the existing cval layout
     */
    public static JavaToGpuChunkCornerProgram recheck(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return new JavaToGpuChunkCornerProgram(device, plan, specs, blended, true);
    }

    /**
     * Prepares either full or sparse per-chunk corner evaluation without retaining compiler trees.
     * @param device existing device
     * @param plan immutable geometry and buffer layouts
     * @param specs normal noises
     * @param blended blended noises
     * @param sparse whether to consume a sparse device corner list
     */
    private JavaToGpuChunkCornerProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean sparse) {
        flats = plan.flats().size(); hoisted = plan.hoisted().size(); roots = plan.corners().size();
        cellWidth = plan.cellWidth(); cellHeight = plan.cellHeight(); minY = plan.minY();
        this.sparse = sparse;
        var target = JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device()));
        var compiled = sparse ? GpuJavaEmitter.compileRecheckCorner(plan, specs, blended, target)
            : GpuJavaEmitter.compileChunkCorner(plan, specs, blended, target);
        program = new JavaToGpuGraphProgram(device, compiled, sparse ? "recheck_corners" : "corner_pc");
    }

    /** @return native kernel handle for the existing profiler, valid before close */
    public long handle() { return program.kernel().handle(); }

    /**
     * Enqueues independent corners for a list of chunks in a square region.
     * The list must contain indices in [0,hchunks²); batch metadata is in list order, irrespective of region indices.
     * @param queue existing batch queue
     * @param flat borrowed plane-major flat input
     * @param hoist borrowed interleaved hoist input
     * @param output borrowed output, laid out [listed chunk][root][local X/Z column][Y]
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx positive flat X count
     * @param nqz positive flat Z count
     * @param bx0 region block X origin
     * @param bz0 region block Z origin
     * @param ncz region density-corner Z count, equal to (16/cellWidth)*hchunks+1
     * @param ncy positive vertical corner count
     * @param hchunks positive region width in chunks
     * @param count positive listed chunk count
     * @param list borrowed region-index list buffer with at least count ints
     * @param structures borrowed structure buffers for these listed chunks
     * @param dependency producer event from the region queue, or zero; remains externally owned
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for incompatible geometry or overflowing indices
     * @throws IllegalStateException if closed
     */
    public long launch(long queue, long flat, long hoist, long output, int qx0, int qz0, int nqx, int nqz,
                       int bx0, int bz0, int ncz, int ncy, int hchunks, int count, long list,
                       Structures structures, long dependency) {
        if (sparse) throw new IllegalStateException("Sparse corner program requires launchRecheck");
        int samples = prepare(flat, hoist, output, qx0, qz0, nqx, nqz, bx0, bz0, ncz, ncy, hchunks, count, list, structures);
        return program.kernel().launch(queue, samples, 64, dependency);
    }

    /**
     * Recomputes only device-listed corners and leaves all other cval values unchanged.
     * Corner indices encode [listed chunk][local X/Z column][Y]; counts[1] is their active count.
     * @param queue FP64 side queue
     * @param flat borrowed flat planes
     * @param hoist borrowed interleaved region hoists
     * @param output borrowed cval buffer with the full chunk/root/column/Y layout
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx positive flat X count
     * @param nqz positive flat Z count
     * @param bx0 region block X origin
     * @param bz0 region block Z origin
     * @param ncz region density-corner Z count
     * @param ncy positive vertical corner count
     * @param hchunks positive region side in chunks
     * @param count positive listed chunk count
     * @param list borrowed region-index list in batch order
     * @param structures borrowed batch structure buffers
     * @param corners borrowed sparse corner list
     * @param capacity positive corner-list capacity, independently of active count
     * @param counts borrowed sixteen-int counter/reason buffer; counts[1] must be in [0,capacity]
     * @param dependency completed corner-marking event from the batch queue, or zero; ownership stays with the caller
     * @return event owned by the caller
     * @throws IllegalArgumentException for invalid geometry, capacities or index overflow
     * @throws IllegalStateException if closed or this is a full-grid stage
     */
    public long launchRecheck(long queue, long flat, long hoist, long output, int qx0, int qz0, int nqx, int nqz,
                             int bx0, int bz0, int ncz, int ncy, int hchunks, int count, long list, Structures structures,
                             long corners, int capacity, long counts, long dependency) {
        if (!sparse) throw new IllegalStateException("Full corner program requires launch");
        if (capacity <= 0) throw new IllegalArgumentException("Empty sparse corner capacity");
        int work = Math.multiplyExact(capacity, roots);
        prepare(flat, hoist, output, qx0, qz0, nqx, nqz, bx0, bz0, ncz, ncy, hchunks, count, list, structures);
        KernelBindings kernel = program.kernel();
        kernel.i32(15, capacity);
        kernel.buffer(22, corners, capacity); kernel.buffer(23, counts, 16);
        return kernel.launch(queue, work, 64, dependency);
    }

    /**
     * Validates and binds buffers shared by full and sparse corner evaluation.
     * @param flat borrowed flat input
     * @param hoist borrowed hoist input
     * @param output borrowed full corner-layout output
     * @param qx0 flat quart origin X
     * @param qz0 flat quart origin Z
     * @param nqx flat X shape
     * @param nqz flat Z shape
     * @param bx0 block origin X
     * @param bz0 block origin Z
     * @param ncz density-corner Z shape
     * @param ncy density-corner Y shape
     * @param hchunks region side in chunks
     * @param count listed chunk count
     * @param list region-index list buffer
     * @param structures packed structure buffers with logical lengths
     * @return full sample count, excluding the number of roots
     */
    private int prepare(long flat, long hoist, long output, int qx0, int qz0, int nqx, int nqz,
                        int bx0, int bz0, int ncz, int ncy, int hchunks, int count, long list, Structures structures) {
        KernelBindings kernel = program.kernel();
        if (hchunks <= 0 || count <= 0 || count > (long) hchunks * hchunks || ncy <= 0
            || ncz != (long) (16 / cellWidth) * hchunks + 1
            || (long) minY + (long) (ncy - 1) * cellHeight > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid JavaToGpu listed-chunk corner geometry");
        }
        int regionColumns = JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, ncz, ncz, cellWidth);
        int width = 16 / cellWidth + 1;
        int samples = Math.multiplyExact(Math.multiplyExact(count, width * width), ncy);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(Math.multiplyExact(nqx, nqz), flats)));
        kernel.buffer(4, hoist, Math.max(1, Math.multiplyExact(regionColumns, hoisted)));
        kernel.buffer(5, output, Math.multiplyExact(samples, roots));
        kernel.i32(6, qx0); kernel.i32(7, qz0); kernel.i32(8, nqx); kernel.i32(9, nqz);
        kernel.i32(10, bx0); kernel.i32(11, bz0); kernel.i32(12, ncz); kernel.i32(13, ncy);
        kernel.i32(14, hchunks); kernel.i32(15, count);
        kernel.buffer(16, list, count);
        kernel.buffer(17, structures.pieces(), structures.pieceInts());
        kernel.buffer(18, structures.junctions(), structures.junctionInts());
        kernel.buffer(19, structures.index(), Math.multiplyExact(count, 8));
        kernel.buffer(20, structures.kernel(), structures.kernelFloats());
        kernel.buffer(21, structures.enhanced(), structures.enhancedInts());
        return samples;
    }

    /** Releases only owned tables, program and kernel after all queued work has completed. */
    @Override
    public void close() { program.close(); }
}
