package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuCertifiedEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns certified shared or per-chunk corner code/tables; region and structure buffers remain borrowed. */
public final class JavaToGpuCertifiedCornerProgram implements AutoCloseable {
    /** Owned graph resources. */
    private final JavaToGpuGraphProgram graph;
    /** Immutable primitive geometry and plane counts. */
    private final int flats, hoists, roots, cw, ch, minY;
    /** Listed-chunk producer policy. */
    private final boolean perChunk;

    /**
     * Compiles certified graph helpers and uploads their primitive tables in the existing context.
     * @param device existing device
     * @param plan finalized region layout
     * @param specs normal noise descriptors
     * @param blended blended descriptors
     * @param perChunk whether to produce per-listed-chunk corners with structures
     */
    public JavaToGpuCertifiedCornerProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean perChunk) {
        flats = plan.flats().size(); hoists = plan.hoisted().size(); roots = plan.corners().size(); cw = plan.cellWidth(); ch = plan.cellHeight(); minY = plan.minY();
        this.perChunk = perChunk;
        graph = new JavaToGpuGraphProgram(device, GpuCertifiedEmitter.compile(plan, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device())), perChunk), "corner");
    }

    /** @return native certified corner handle for profiling, valid until close */
    public long handle() { return graph.kernel().handle(); }

    /**
     * Enqueues certified values/errors, preserving root-major or listed-chunk/root/column/Y layouts.
     * @param queue region or batch queue
     * @param flat borrowed flat planes
     * @param hoist borrowed interleaved hoists
     * @param output borrowed float values
     * @param errors borrowed error/mask floats
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx positive flat width
     * @param nqz positive flat depth
     * @param bx0 first region block X
     * @param bz0 first region block Z
     * @param ncx shared corner width
     * @param ncz shared corner depth
     * @param ncy positive vertical corner count
     * @param side positive region side
     * @param count positive listed chunk count, zero for shared mode
     * @param listed borrowed list, or any live dummy for shared mode
     * @param structures borrowed structures, null for shared mode
     * @param dependency externally owned producer event, zero for the same queue
     * @return caller-owned completion event
     */
    public long launch(long queue, long flat, long hoist, long output, long errors, int qx0, int qz0, int nqx, int nqz,
                       int bx0, int bz0, int ncx, int ncz, int ncy, int side, int count, long listed,
                       JavaToGpuChunkCornerProgram.Structures structures, long dependency) {
        return launch(queue, flat, hoist, output, errors, qx0, qz0, nqx, nqz, bx0, bz0, ncx, ncz, ncy, side, count, listed,
            structures, dependency, 1, null);
    }

    /**
     * {@link #launch(long, long, long, long, long, int, int, int, int, int, int, int, int, int, int, int, long,
     * JavaToGpuChunkCornerProgram.Structures, long)} in up to {@code slices} launches ({@link KernelBindings#launchSliced}).
     * @param slices at most this many launches
     * @param earlier receives every slice's event but the last's, or null with one slice
     * @return caller-owned completion event of the last slice
     */
    public long launch(long queue, long flat, long hoist, long output, long errors, int qx0, int qz0, int nqx, int nqz,
                       int bx0, int bz0, int ncx, int ncz, int ncy, int side, int count, long listed,
                       JavaToGpuChunkCornerProgram.Structures structures, long dependency, int slices, java.util.function.LongConsumer earlier) {
        KernelBindings kernel = graph.kernel();
        int columns = JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, ncx, ncz, cw);
        if (side <= 0 || ncy <= 0 || (long) minY + (long) (ncy - 1) * ch > Integer.MAX_VALUE
            || perChunk && (count <= 0 || count > (long) side * side || ncx != (long) (16 / cw) * side + 1 || ncz != ncx || structures == null)) {
            throw new IllegalArgumentException("Invalid certified corner geometry");
        }
        int width = 16 / cw + 1;
        int samples = Math.multiplyExact(perChunk ? Math.multiplyExact(count, width * width) : columns, ncy);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(flats, Math.multiplyExact(nqx, nqz))));
        kernel.buffer(4, hoist, Math.max(1, Math.multiplyExact(columns, hoists)));
        kernel.buffer(5, output, Math.multiplyExact(samples, roots)); kernel.buffer(6, errors, Math.multiplyExact(samples, roots));
        kernel.i32(7, qx0); kernel.i32(8, qz0); kernel.i32(9, nqx); kernel.i32(10, nqz);
        kernel.i32(11, bx0); kernel.i32(12, bz0); kernel.i32(13, ncx); kernel.i32(14, ncz);
        kernel.i32(15, ncy); kernel.i32(16, side); kernel.i32(17, count);
        kernel.buffer(18, listed, perChunk ? count : 1);
        kernel.buffer(19, perChunk ? structures.pieces() : listed, perChunk ? Math.max(1, structures.pieceInts()) : 1);
        kernel.buffer(20, perChunk ? structures.junctions() : listed, perChunk ? Math.max(1, structures.junctionInts()) : 1);
        kernel.buffer(21, perChunk ? structures.index() : listed, perChunk ? Math.multiplyExact(count, 8) : 1);
        kernel.buffer(22, perChunk ? structures.kernel() : listed, perChunk ? structures.kernelFloats() : 1);
        kernel.buffer(23, perChunk ? structures.enhanced() : listed, perChunk ? Math.max(1, structures.enhancedInts()) : 1);
        return slices <= 1 ? kernel.launch(queue, samples, 64, dependency) : kernel.launchSliced(queue, samples, 64, dependency, slices, earlier);
    }

    /** Releases only owned tables, program and kernel after queued work has finished. */
    @Override
    public void close() { graph.close(); }
}
