package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuGraphPlan;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Evaluates density-corner or block-column X/Z roots using the region's already computed flat-cache planes. */
public final class JavaToGpuHoistProgram implements AutoCloseable {
    /** Owned native program and tables. */
    private final JavaToGpuGraphProgram program;
    /** Number of flat-cache planes consumed, in elements per quart column. */
    private final int flats;
    /** Number of interleaved output doubles per corner column. */
    private final int roots;
    /** Horizontal evaluation spacing in blocks; one for block columns. */
    private final int cellWidth;

    /**
     * Compiles the region hoist stage and uploads its primitive tables.
     * @param device externally owned device/context/queues
     * @param plan immutable flat/hoist layout with at least one hoisted root
     * @param specs normal noises
     * @param blended blended noises
     * @throws RuntimeException if lowering, compilation, allocation or binding fails
     */
    public JavaToGpuHoistProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        this(device, plan, specs, blended, false);
    }

    /**
     * Compiles the block-column variant at unit block spacing.
     * @param device existing context, binding and queues
     * @param plan flat layout and nonempty block-hoist roots
     * @param specs normal noises
     * @param blended blended noises
     * @return owned stage with the same buffer ABI as corner-column hoisting
     */
    public static JavaToGpuHoistProgram blockColumns(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        return new JavaToGpuHoistProgram(device, plan, specs, blended, true);
    }

    /**
     * Prepares one hoisting variant without retaining its graph.
     * @param device existing device
     * @param plan immutable region layout
     * @param specs normal noises
     * @param blended blended noises
     * @param blocks whether to evaluate at unit block spacing
     */
    private JavaToGpuHoistProgram(GpuDevice device, GpuGraphPlan plan, List<NoiseSpec> specs, List<BlendedSpec> blended, boolean blocks) {
        flats = plan.flats().size();
        roots = blocks ? plan.blockHoisted().size() : plan.hoisted().size();
        cellWidth = blocks ? 1 : plan.cellWidth();
        var target = JavaToGpuCompiler.target(device.info, device.cl.limits(device.info.device()));
        var compiled = blocks ? GpuJavaEmitter.compileBlockHoist(plan, specs, blended, target)
            : GpuJavaEmitter.compileHoist(plan, specs, blended, target);
        program = new JavaToGpuGraphProgram(device, compiled, blocks ? "bhoist" : "hoist");
    }

    /** @return native kernel handle for the existing profiler, valid before close */
    public long handle() { return program.kernel().handle(); }

    /**
     * Enqueues hoisted columns on the same in-order queue as the flat producer.
     * @param queue region queue
     * @param flat borrowed flat input buffer, plane-major
     * @param output borrowed hoist output buffer, column-major and root-interleaved
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx positive number of flat quart columns in X
     * @param nqz positive number of flat quart columns in Z
     * @param bx0 first corner X in blocks
     * @param bz0 first corner Z in blocks
     * @param ncx positive number of corner columns in X
     * @param ncz positive number of corner columns in Z
     * @return event owned by the caller
     * @throws IllegalArgumentException if dimensions overflow or corners fall outside the flat input
     * @throws IllegalStateException if closed
     */
    public long launch(long queue, long flat, long output, int qx0, int qz0, int nqx, int nqz,
                       int bx0, int bz0, int ncx, int ncz) {
        KernelBindings kernel = program.kernel();
        int columns = JavaToGpuGraphProgram.columns(qx0, qz0, nqx, nqz, bx0, bz0, ncx, ncz, cellWidth);
        int flatColumns = Math.multiplyExact(nqx, nqz);
        kernel.buffer(3, flat, Math.max(1, Math.multiplyExact(flatColumns, flats)));
        kernel.buffer(4, output, Math.multiplyExact(columns, roots));
        kernel.i32(5, qx0); kernel.i32(6, qz0); kernel.i32(7, nqx); kernel.i32(8, nqz);
        kernel.i32(9, bx0); kernel.i32(10, bz0); kernel.i32(11, ncx); kernel.i32(12, ncz);
        return kernel.launch(queue, columns, 64);
    }

    /** Releases owned tables/program/kernel once; queued region work must already be finished. */
    @Override
    public void close() { program.close(); }
}
