package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.PackKernel;
import java.util.List;
import java.util.Map;

/** Owns JavaToGpu section packing and heightmap kernels; all batch input/output buffers remain externally owned. */
public final class JavaToGpuPackProgram implements AutoCloseable {
    /** Owned native program and its two kernel handles. */
    private final JavaToGpuProgram program;
    /** Prepared kernel ABI bindings. */
    private final KernelBindings pack, heights;
    /** Dimension height, minimum block Y and horizontal cell width, in blocks. */
    private final int height, minY, cellWidth;
    /** State predicates, one bit per id in [0,15]. */
    private final int fluidMask, nonAirMask, motionMask;

    /**
     * Compiles both integer-only kernels and validates their local memory and work-group requirements.
     * @param device existing context, binding and queues
     * @param height dimension height in blocks, positive and divisible by 16
     * @param minY lowest dimension block Y
     * @param cellWidth horizontal density cell width, positive and dividing 16
     * @param fluidMask fluid predicate bits by state id
     * @param nonAirMask world-surface predicate bits by state id
     * @param motionMask ocean-floor predicate bits by state id
     * @throws IllegalArgumentException for invalid geometry, masks or unsupported device resources
     */
    public JavaToGpuPackProgram(GpuDevice device, int height, int minY, int cellWidth, int fluidMask, int nonAirMask, int motionMask) {
        if (height <= 0 || height % 16 != 0 || cellWidth <= 0 || 16 % cellWidth != 0
            || (long) minY + height - 1 > Integer.MAX_VALUE || ((fluidMask | nonAirMask | motionMask) & ~65535) != 0) {
            throw new IllegalArgumentException("Invalid JavaToGpu packing geometry or masks");
        }
        this.height = height; this.minY = minY; this.cellWidth = cellWidth;
        this.fluidMask = fluidMask; this.nonAirMask = nonAirMask; this.motionMask = motionMask;
        String owner = PackKernel.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(PackKernel.class.getClassLoader()), Map.of(), List.of(
            AsmJit.Entry.of(owner, "pack", "([B[J[I[JIII)V"), AsmJit.Entry.of(owner, "heights", "([B[IIIIII)V")));
        var compiled = JavaToGpuCompiler.compileForDevice(unit, device.info, device.cl.limits(device.info.device()));
        program = new JavaToGpuProgram(device, compiled);
        pack = program.kernel("pack"); heights = program.kernel("heights");
    }

    /** @return packing kernel handle for the existing profiler, valid before close */
    public long packHandle() { program.kernel("pack"); return pack.handle(); }

    /** @return heightmap kernel handle for the existing profiler, valid before close */
    public long heightsHandle() { program.kernel("heights"); return heights.handle(); }

    /**
     * Packs complete active sections on the existing producer/side queue using exactly 256 work-items per section.
     * @param queue batch queue
     * @param input borrowed decided block bytes
     * @param storage borrowed packed section words
     * @param meta borrowed palette metadata
     * @param marks borrowed fluid-update masks
     * @param chunks positive active chunk count
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for invalid counts or index overflow
     * @throws IllegalStateException if closed
     */
    public long pack(long queue, long input, long storage, long meta, long marks, int chunks) {
        packHandle();
        int blocks = blocks(chunks), sections = Math.multiplyExact(chunks, height / 16);
        int words = Math.multiplyExact(sections, 256), metadata = Math.multiplyExact(sections, 32), maskWords = Math.multiplyExact(sections, 64);
        pack.buffer(0, input, blocks); pack.buffer(1, storage, words); pack.buffer(2, meta, metadata); pack.buffer(3, marks, maskWords);
        pack.i32(4, height); pack.i32(5, cellWidth); pack.i32(6, fluidMask);
        return pack.launch(queue, words, 256);
    }

    /**
     * Builds the two worldgen heightmaps for active columns without touching pooled tails.
     * @param queue batch queue after decided block production
     * @param input borrowed decided block bytes
     * @param tops borrowed surface/ocean-floor pairs
     * @param chunks positive active chunk count
     * @return completion event owned by the caller
     * @throws IllegalArgumentException for invalid counts or index overflow
     * @throws IllegalStateException if closed
     */
    public long heights(long queue, long input, long tops, int chunks) {
        heightsHandle();
        int blocks = blocks(chunks), columns = Math.multiplyExact(chunks, 256), outputs = Math.multiplyExact(columns, 2);
        heights.buffer(0, input, blocks); heights.buffer(1, tops, outputs);
        heights.i32(2, chunks); heights.i32(3, height); heights.i32(4, minY);
        heights.i32(5, nonAirMask); heights.i32(6, motionMask);
        return heights.launch(queue, columns, 64);
    }

    /**
     * Validates the logical decided-byte range shared by both kernels.
     * @param chunks active chunk count
     * @return block byte count, fitting a signed int
     * @throws IllegalArgumentException for empty dimensions or overflow
     */
    private int blocks(int chunks) {
        if (chunks <= 0) throw new IllegalArgumentException("Empty JavaToGpu packing batch");
        return Math.multiplyExact(Math.multiplyExact(chunks, 256), height);
    }

    /** Releases both kernels and their program once after queued work has completed. */
    @Override
    public void close() { program.close(); }
}
