package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClDeviceLimits;
import java.util.LinkedHashMap;
import java.util.Map;

/** Owns one JavaToGpu driver program and its prepared kernel bindings in GA2's existing context and cache. */
public final class JavaToGpuProgram implements AutoCloseable {
    /** Existing GA2 device; this object never closes its queues or context. */
    private final GpuDevice device;
    /** Owned OpenCL program handle. */
    private final long program;
    /** Logical entry names mapped to owned kernels and their prepared ABI. */
    private final Map<String, KernelBindings> kernels = new LinkedHashMap<>();
    /** Whether native objects have already been released. */
    private boolean closed;

    /**
     * Validates and builds one part through GA2's binary cache. Call on the same preparation/GPU thread as other CL operations.
     * @param device existing device and context
     * @param artifact compiler output
     * @throws IllegalArgumentException if features, resources or ABI are incompatible
     * @throws RuntimeException if the driver rejects the program or a kernel
     */
    public JavaToGpuProgram(GpuDevice device, JavaToGpuCompiler.Artifact artifact) {
        this(device, artifact, "", device.cl.limits(device.info.device()));
    }

    /**
     * Builds with additional GA2 options after validating the compiler's resources.
     * @param device existing device and context
     * @param artifact compiler output
     * @param extraOptions additional driver options, which must preserve the kernel's arithmetic contract
     * @throws RuntimeException if validation, build or kernel creation fails
     */
    public JavaToGpuProgram(GpuDevice device, JavaToGpuCompiler.Artifact artifact, String extraOptions) {
        this(device, artifact, extraOptions, device.cl.limits(device.info.device()));
    }

    /**
     * Builds after validating limits and ABI against an existing OpenCL context.
     * @param device existing device and context
     * @param artifact compiler output
     * @param extraOptions additional driver options preserving the arithmetic contract
     * @param limits selected device limits, captured before code generation
     */
    public JavaToGpuProgram(GpuDevice device, JavaToGpuCompiler.Artifact artifact, String extraOptions, ClDeviceLimits limits) {
        this.device = device;
        var source = artifact.program();
        JavaToGpuCompiler.validate(source, device.info, limits);
        for (String diagnostic : artifact.diagnostics()) {
            GpuDevice.LOGGER.warn("{}", diagnostic);
        }
        String options = (source.buildOptions() + " " + extraOptions).trim();
        program = ProgramCache.build(device, source.source(), options, new StringBuilder());
        try {
            for (var entry : artifact.kernels().entrySet()) {
                long handle = device.cl.createKernel(program, entry.getValue().name());
                try {
                    kernels.put(entry.getKey(), new KernelBindings(device.cl, handle, entry.getValue(), limits));
                } catch (RuntimeException | Error failure) {
                    device.cl.releaseKernel(handle);
                    throw failure;
                }
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /**
     * Looks up a prepared entry by its original Java name.
     * @param name unique method name in this program
     * @return binding owned by this program, valid until close
     * @throws IllegalStateException if already closed
     * @throws IllegalArgumentException if the entry does not exist
     */
    public KernelBindings kernel(String name) {
        if (closed) {
            throw new IllegalStateException("JavaToGpu program is closed");
        }
        var kernel = kernels.get(name);
        if (kernel == null) {
            throw new IllegalArgumentException("No JavaToGpu entry " + name);
        }
        return kernel;
    }

    /** Releases kernels and the driver program once; queued work must finish before callers close its buffers/context. */
    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                for (var kernel : kernels.values()) {
                    device.cl.releaseKernel(kernel.handle());
                }
            } finally {
                kernels.clear();
                device.cl.releaseProgram(program);
            }
        }
    }
}
