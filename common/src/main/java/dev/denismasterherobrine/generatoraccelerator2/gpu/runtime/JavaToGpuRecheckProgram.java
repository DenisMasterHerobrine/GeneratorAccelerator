package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RecheckKernel;
import java.util.List;
import java.util.Map;

/** Owns the certified-path zeroing and atomic corner-list kernels, using GA2's existing buffers and queues. */
public final class JavaToGpuRecheckProgram implements AutoCloseable {
    /** Owned native program and both kernels. */
    private final JavaToGpuProgram program;
    /** Prepared buffer and scalar bindings for reset and marking. */
    private final KernelBindings zero, mark;
    /** Horizontal cells per chunk and vertical cells per chunk, in grid elements. */
    private final int per, cellsY;

    /**
     * Compiles the Java kernels for the current device and validates density grid geometry.
     * @param device externally owned context, binding and queues
     * @param cellWidth horizontal cell width in blocks, positive and dividing 16
     * @param cellHeight vertical cell height in blocks, positive
     * @param height dimension height in blocks, positive and divisible by cellHeight
     * @throws IllegalArgumentException for invalid geometry or unsupported device/compiler output
     */
    public JavaToGpuRecheckProgram(GpuDevice device, int cellWidth, int cellHeight, int height) {
        if (cellWidth <= 0 || 16 % cellWidth != 0 || cellHeight <= 0 || height <= 0 || height % cellHeight != 0) {
            throw new IllegalArgumentException("Invalid JavaToGpu certified grid");
        }
        per = 16 / cellWidth; cellsY = height / cellHeight;
        String owner = RecheckKernel.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(RecheckKernel.class.getClassLoader()), Map.of(), List.of(
            AsmJit.Entry.of(owner, "zero", "([I[I[I)V"), AsmJit.Entry.of(owner, "mark", "([I[I[I[IIIII)V")));
        var compiled = JavaToGpuCompiler.compileForDevice(unit, device.info, device.cl.limits(device.info.device()));
        program = new JavaToGpuProgram(device, compiled);
        zero = program.kernel("zero"); mark = program.kernel("mark");
    }

    /** @return zeroing kernel handle for the existing profiler, valid before close */
    public long zeroHandle() { program.kernel("zero"); return zero.handle(); }

    /** @return corner-marking kernel handle for the existing profiler, valid before close */
    public long markHandle() { program.kernel("mark"); return mark.handle(); }

    /**
     * Clears logical batch ranges without modifying pooled-buffer tails.
     * @param queue existing batch queue
     * @param cells cell flag buffer
     * @param cellCount logical cell count, positive
     * @param corners corner mark buffer
     * @param cornerCount logical corner count, positive
     * @param counts counter/reason buffer, with sixteen active ints
     * @return event owned by the caller
     * @throws IllegalArgumentException if dimensions are nonpositive
     * @throws IllegalStateException if closed
     */
    public long zero(long queue, long cells, int cellCount, long corners, int cornerCount, long counts) {
        zeroHandle();
        if (cellCount <= 0 || cornerCount <= 0) throw new IllegalArgumentException("Empty certified batch grid");
        zero.buffer(0, cells, cellCount); zero.buffer(1, corners, cornerCount); zero.buffer(2, counts, 16);
        return zero.launch(queue, Math.max(Math.max(cellCount, cornerCount), 16), 64);
    }

    /**
     * Atomically lists unique corners of retained uncertain cells; overflowed cell counts are capped by capacity.
     * @param queue existing batch queue
     * @param cells uncertain cell list
     * @param counts counter/reason buffer, sixteen active ints
     * @param capacity retained cell-list capacity, positive and at most Integer.MAX_VALUE/8
     * @param marks per-chunk corner marks
     * @param cornerCount logical batch corner count, positive
     * @param corners output unique corner list
     * @param cornerCapacity actual corner-list capacity, at least capacity*8
     * @return event owned by the caller, also used as the FP64 side-queue dependency
     * @throws IllegalArgumentException for incompatible capacities or overflow
     * @throws IllegalStateException if closed
     */
    public long mark(long queue, long cells, long counts, int capacity, long marks, int cornerCount, long corners, int cornerCapacity) {
        markHandle();
        int work = Math.multiplyExact(capacity, 8);
        if (capacity <= 0 || cornerCount <= 0 || cornerCapacity < work) throw new IllegalArgumentException("Invalid certified corner-list capacity");
        mark.buffer(0, cells, capacity); mark.buffer(1, counts, 16);
        mark.buffer(2, marks, cornerCount); mark.buffer(3, corners, cornerCapacity);
        mark.i32(4, capacity); mark.i32(5, Math.addExact(cellsY, 1)); mark.i32(6, per); mark.i32(7, cellsY);
        return mark.launch(queue, work, 64);
    }

    /** Releases both kernels and the program once, after all queued consumers have completed. */
    @Override
    public void close() { program.close(); }
}
