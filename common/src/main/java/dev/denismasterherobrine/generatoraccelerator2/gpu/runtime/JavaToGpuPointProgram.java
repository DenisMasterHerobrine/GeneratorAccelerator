package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuPointPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns the shared surface/status program and noise tables, borrowing the region's flat and aquifer buffers. */
public final class JavaToGpuPointProgram implements AutoCloseable {
    /** Owned graph program and its three common primitive tables. */
    private final JavaToGpuGraphProgram graph;
    /** Prepared entry bindings, including common table arguments. */
    private final KernelBindings surface, surfaceIn, status;
    /** Number of flat planes and aquifer cells per region chunk. */
    private final int flats, cells;
    /** Surface view and conflict-output policies. */
    private final boolean perChunk, flooded;

    /**
     * Compiles all point entries together and prepares their shared table bindings.
     * @param device existing context, binding and queues
     * @param plan finalized point roots and layout
     * @param specs normal noises
     * @param blended blended noises
     * @throws RuntimeException for unsupported graphs, device resources, compilation or allocation failures
     */
    public JavaToGpuPointProgram(GpuDevice device, GpuPointPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        flats = plan.region.flats().size(); cells = plan.cellsPerChunk;
        perChunk = plan.surfacePerChunk; flooded = plan.cache2d == GpuGraphPlan.Cache2d.FLOODED;
        graph = new JavaToGpuGraphProgram(device, GpuJavaEmitter.compilePoint(plan, specs, blended,
            JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device()))), "surface");
        try { surface = graph.kernel(); surfaceIn = graph.kernel("surfaceIn"); status = graph.kernel("status"); }
        catch (RuntimeException | Error failure) { graph.close(); throw failure; }
    }

    /** @return shared surface kernel handle, valid before close */
    public long surfaceHandle() { graph.kernel(); return surface.handle(); }

    /** @return per-chunk surface kernel handle, valid before close */
    public long surfaceInHandle() { graph.kernel(); return surfaceIn.handle(); }

    /** @return aquifer status kernel handle, valid before close */
    public long statusHandle() { graph.kernel(); return status.handle(); }

    /**
     * Binds borrowed flat planes with logical lengths and their private-layout geometry.
     * @param binding entry receiving the common point inputs
     * @param flat borrowed flat buffer, or a one-element dummy
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx positive flat width
     * @param nqz positive flat depth
     * @param scalar first scalar parameter index
     */
    private void flat(KernelBindings binding, long flat, int qx0, int qz0, int nqx, int nqz, int scalar) {
        graph.kernel();
        if (nqx <= 0 || nqz <= 0) throw new IllegalArgumentException("Empty point flat layout");
        binding.buffer(3, flat, Math.max(1, Math.multiplyExact(flats, Math.multiplyExact(nqx, nqz))));
        binding.i32(scalar, qx0); binding.i32(scalar + 1, qz0); binding.i32(scalar + 2, nqx); binding.i32(scalar + 3, nqz);
    }

    /**
     * Enqueues shared preliminary surfaces on the flat producer's queue.
     * @param queue producer queue
     * @param flat borrowed region flat planes
     * @param output borrowed shared surface buffer
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx positive flat width
     * @param nqz positive flat depth
     * @param sx shared surface quart X origin
     * @param sz shared surface quart Z origin
     * @param nx positive shared surface width
     * @param nz positive shared surface depth
     * @return caller-owned completion event
     */
    public long surface(long queue, long flat, long output, int qx0, int qz0, int nqx, int nqz, int sx, int sz, int nx, int nz) {
        if (nx <= 0 || nz <= 0) throw new IllegalArgumentException("Empty shared surface layout");
        int count = Math.multiplyExact(nx, nz);
        flat(surface, flat, qx0, qz0, nqx, nqz, 5); surface.buffer(4, output, count);
        surface.i32(9, sx); surface.i32(10, sz); surface.i32(11, nx); surface.i32(12, nz);
        return surface.launch(queue, count, 64);
    }

    /**
     * Enqueues five-by-five surfaces for every region chunk using its own flat-cache range.
     * @param queue producer queue
     * @param flat borrowed flat planes
     * @param output borrowed per-chunk surfaces
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx positive flat width
     * @param nqz positive flat depth
     * @param cx first region chunk X
     * @param cz first region chunk Z
     * @param side positive square region side in chunks
     * @return caller-owned completion event
     */
    public long surfaceIn(long queue, long flat, long output, int qx0, int qz0, int nqx, int nqz, int cx, int cz, int side) {
        int chunks = chunks(side), count = Math.multiplyExact(chunks, 25);
        JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, cx * 16, cz * 16, side * 4 + 1, side * 4 + 1, 4);
        flat(surfaceIn, flat, qx0, qz0, nqx, nqz, 5); surfaceIn.buffer(4, output, count);
        surfaceIn.i32(9, cx); surfaceIn.i32(10, cz); surfaceIn.i32(11, side); surfaceIn.i32(12, chunks);
        return surfaceIn.launch(queue, count, 64);
    }

    /**
     * Enqueues aquifer centres/statuses and optional conflicts after both surface views on the same queue.
     * @param queue producer queue
     * @param flat borrowed region flat planes
     * @param shared borrowed shared surfaces, with the existing GA2 quart halo
     * @param own borrowed per-chunk surfaces, or a one-element dummy
     * @param output borrowed packed aquifer cells
     * @param conflicts borrowed per-cell conflict masks, or a one-element dummy
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx positive flat width
     * @param nqz positive flat depth
     * @param cx first region chunk X
     * @param cz first region chunk Z
     * @param side positive square region side in chunks
     * @param aqLo aquifer positional factory low seed
     * @param aqHi aquifer positional factory high seed
     * @return caller-owned completion event
     */
    public long status(long queue, long flat, long shared, long own, long output, long conflicts, int qx0, int qz0, int nqx, int nqz,
                       int cx, int cz, int side, long aqLo, long aqHi) {
        int chunks = chunks(side), count = Math.multiplyExact(chunks, cells);
        int sx = Math.addExact(Math.multiplyExact(side, 4), 23), sz = Math.addExact(Math.multiplyExact(side, 4), 15);
        flat(status, flat, qx0, qz0, nqx, nqz, 8);
        status.buffer(4, shared, Math.multiplyExact(sx, sz)); status.buffer(5, own, perChunk ? Math.multiplyExact(chunks, 25) : 1);
        status.buffer(6, output, Math.multiplyExact(count, 5)); status.buffer(7, conflicts, flooded ? count : 1);
        status.i32(12, cx * 4 - 16); status.i32(13, cz * 4 - 8); status.i32(14, sz);
        status.i32(15, cx); status.i32(16, cz); status.i32(17, side); status.i32(18, chunks);
        status.i64(19, aqLo); status.i64(20, aqHi);
        return status.launch(queue, count, 64);
    }

    /**
     * Validates a square region without overflowing signed indexing.
     * @param side positive side in chunks
     * @return positive region chunk count
     */
    private static int chunks(int side) {
        if (side <= 0) throw new IllegalArgumentException("Empty point region");
        return Math.multiplyExact(side, side);
    }

    /** Releases the shared tables and all three kernels once, after queued work is finished. */
    @Override
    public void close() { graph.close(); }
}
