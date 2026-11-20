package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.Node;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import java.util.List;

/** Owns the migrated flat-cache stage and its read-only tables in GA2's existing OpenCL context. */
public final class JavaToGpuFlatProgram implements AutoCloseable {
    /** Owned graph program and primitive tables; externally supplied buffers and queues remain borrowed. */
    private final JavaToGpuGraphProgram program;
    /** Number of flat-cache planes written for every region. */
    private final int roots;

    /**
     * Compiles flat-cache children, validates the ABI and creates their tables with rollback on failure.
     * @param device world's existing device
     * @param children flat-cache children in the existing buffer order, nonempty
     * @param specs world's NormalNoise descriptors
     * @throws RuntimeException if lowering, compilation, allocation or kernel preparation fails
     */
    public JavaToGpuFlatProgram(GpuDevice device, List<Node> children, List<NoiseSpec> specs) {
        this(device, children, specs, List.of());
    }

    /**
     * Prepares a flat stage with both noise descriptor formats.
     * @param device existing device
     * @param children ordered flat children
     * @param specs normal noises
     * @param blended blended noises
     */
    public JavaToGpuFlatProgram(GpuDevice device, List<Node> children, List<NoiseSpec> specs, List<BlendedSpec> blended) {
        roots = children.size();
        var limits = device.cl.limits(device.info.device());
        var compiled = GpuJavaEmitter.compileFlat(children, specs, blended, JavaToGpuCompiler.target(device.info, limits));
        program = new JavaToGpuGraphProgram(device, compiled, "flat");
    }

    /** @return native kernel handle for the existing device profiling code; valid only before close */
    public long handle() {
        return program.kernel().handle();
    }

    /**
     * Enqueues flat-cache evaluation on the region's existing in-order queue, without host coordinate buffers.
     * @param queue region queue
     * @param output existing region buffer with at least {@code roots * nqx * nqz} doubles
     * @param qx0 first quart X coordinate
     * @param qz0 first quart Z coordinate
     * @param nqx number of quart columns in X, positive
     * @param nqz number of quart columns in Z, positive
     * @return event owned by the caller
     * @throws IllegalArgumentException if dimensions overflow the kernel's 32-bit indexing
     * @throws IllegalStateException if already closed
     */
    public long launch(long queue, long output, int qx0, int qz0, int nqx, int nqz) {
        KernelBindings kernel = program.kernel();
        if (nqx <= 0 || nqz <= 0) throw new IllegalArgumentException("Flat-cache dimensions must be positive");
        int columns = Math.multiplyExact(nqx, nqz);
        kernel.buffer(3, output, Math.multiplyExact(columns, roots));
        kernel.i32(4, qx0);
        kernel.i32(5, qz0);
        kernel.i32(6, nqx);
        kernel.i32(7, nqz);
        return kernel.launch(queue, columns, 64);
    }

    /** Releases all owned native objects once; the caller must first finish queued region work. */
    @Override
    public void close() {
        program.close();
    }
}
