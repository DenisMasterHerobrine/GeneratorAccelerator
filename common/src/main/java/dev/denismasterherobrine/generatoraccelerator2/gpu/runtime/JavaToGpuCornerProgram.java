package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Evaluates shared FP64 density corners from existing flat and hoisted buffers, without per-chunk beardifier state. */
public final class JavaToGpuCornerProgram implements AutoCloseable {
    /** Owned generated program and read-only primitive tables. */
    private final JavaToGpuGraphProgram program;
    /** Counts of flat planes, hoisted roots and corner planes respectively, in doubles per sample. */
    private final int flats, hoisted, roots;
    /** Horizontal and vertical density-corner spacing and lowest corner Y, in blocks. */
    private final int cellWidth, cellHeight, minY;

    /**
     * Compiles corner roots, validates resources and uploads independent primitive tables.
     * @param device existing device/context/queues
     * @param plan immutable flat, hoist and shared corner layout
     * @param specs normal noises
     * @param blended blended noises
     * @throws RuntimeException if lowering, compilation, allocation or binding fails
     */
    public JavaToGpuCornerProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        flats = plan.flats().size(); hoisted = plan.hoisted().size(); roots = plan.corners().size();
        cellWidth = plan.cellWidth(); cellHeight = plan.cellHeight(); minY = plan.minY();
        var target = JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device()));
        program = new JavaToGpuGraphProgram(device, GpuJavaEmitter.compileCorner(plan, specs, blended, target), "corner");
    }

    /** @return native handle for the existing device profiler, valid before close */
    public long handle() { return program.kernel().handle(); }

    /**
     * Enqueues shared corners on the same in-order region queue as their producers.
     * @param queue region queue
     * @param flat borrowed plane-major flat input
     * @param hoist borrowed column-major/root-interleaved hoist input
     * @param output borrowed root-major corner output
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx positive flat X count
     * @param nqz positive flat Z count
     * @param bx0 first corner X in blocks
     * @param bz0 first corner Z in blocks
     * @param ncx positive corner X count
     * @param ncz positive corner Z count
     * @param ncy positive corner Y count
     * @return event owned by the caller
     * @throws IllegalArgumentException for overflow, invalid dimensions or uncovered flat coordinates
     * @throws IllegalStateException if closed
     */
    public long launch(long queue, long flat, long hoist, long output, int qx0, int qz0, int nqx, int nqz,
                       int bx0, int bz0, int ncx, int ncz, int ncy) {
        KernelBindings kernel = program.kernel();
        int columns = JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, ncx, ncz, cellWidth);
        if (ncy <= 0 || (long) minY + (long) (ncy - 1) * cellHeight > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid GPU vertical corner range");
        }
        int samples = Math.multiplyExact(columns, ncy);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(Math.multiplyExact(nqx, nqz), flats)));
        kernel.buffer(4, hoist, Math.max(1, Math.multiplyExact(columns, hoisted)));
        kernel.buffer(5, output, Math.multiplyExact(samples, roots));
        kernel.i32(6, qx0); kernel.i32(7, qz0); kernel.i32(8, nqx); kernel.i32(9, nqz);
        kernel.i32(10, bx0); kernel.i32(11, bz0); kernel.i32(12, ncx); kernel.i32(13, ncz); kernel.i32(14, ncy);
        return kernel.launch(queue, samples, 64);
    }

    /** Releases tables, program and kernel once, after queued region work has finished. */
    @Override
    public void close() { program.close(); }
}
