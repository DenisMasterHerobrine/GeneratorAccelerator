package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuJavaEmitter;

/** Owns a generated graph program, its kernels and three shared primitive read-only tables in an existing GA2 context. */
final class JavaToGpuGraphProgram implements AutoCloseable {
    /** Externally owned device binding. */
    private final ClApi cl;
    /** Compiled native program, absent after close. */
    private JavaToGpuProgram program;
    /** Prepared ABI binding, absent after close. */
    private KernelBindings kernel;
    /** Owned permutation-byte, noise-double and spline-float buffers, zero when unallocated or released. */
    private final long[] tables = new long[3];
    /** Logical primitive table lengths, in elements, shared by every entry. */
    private final int[] lengths = new int[3];

    /**
     * Validates resources, creates a kernel and uploads primitive tables, rolling back on failure.
     * @param device externally owned context, binding and queues
     * @param compiled immutable graph artifact with independent tables
     * @param entry logical kernel name
     * @throws RuntimeException if compilation, allocation or ABI preparation fails
     */
    JavaToGpuGraphProgram(GpuDevice device, GpuJavaEmitter.Compiled compiled, String entry) {
        cl = device.cl;
        try {
            program = new JavaToGpuProgram(device, compiled.program(), "", cl.limits(device.info.device()));
            kernel = program.kernel(entry);
            byte[] permutations = compiled.noiseTables().permutations();
            double[] noises = compiled.noiseTables().octaves();
            float[] splines = compiled.splineTable();
            lengths[0] = permutations.length; lengths[1] = noises.length; lengths[2] = splines.length;
            tables[0] = cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(permutations));
            tables[1] = cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(noises));
            tables[2] = cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(splines));
            kernel.buffer(0, tables[0], permutations.length);
            kernel.buffer(1, tables[1], noises.length);
            kernel.buffer(2, tables[2], splines.length);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /**
     * Returns the prepared ABI binding while the owned native objects are alive.
     * @return kernel binding
     * @throws IllegalStateException if closed
     */
    KernelBindings kernel() {
        if (program == null) throw new IllegalStateException("JavaToGpu graph program is closed");
        return kernel;
    }

    /**
     * Prepares another entry with the same three owned table buffers, once during stage construction.
     * @param name logical entry name
     * @return ABI binding with the common table arguments assigned
     * @throws IllegalStateException if closed
     */
    KernelBindings kernel(String name) {
        kernel();
        KernelBindings binding = program.kernel(name);
        for (int i = 0; i < tables.length; i++) binding.buffer(i, tables[i], lengths[i]);
        return binding;
    }

    /**
     * Validates a horizontal column grid against the flat-cache quart coverage using non-overflowing endpoint arithmetic.
     * @param qx0 first quart X
     * @param qz0 first quart Z
     * @param nqx positive flat X column count
     * @param nqz positive flat Z column count
     * @param bx0 first block X
     * @param bz0 first block Z
     * @param ncx positive evaluation X column count
     * @param ncz positive evaluation Z column count
     * @param spacing positive block spacing of evaluation columns
     * @return evaluation column count, fitting a signed int
     * @throws IllegalArgumentException for missing dimensions, overflow or uncovered coordinates
     */
    static int columns(int qx0, int qz0, int nqx, int nqz, int bx0, int bz0, int ncx, int ncz, int spacing) {
        if (nqx <= 0 || nqz <= 0 || ncx <= 0 || ncz <= 0) throw new IllegalArgumentException("Graph dimensions must be positive");
        Math.multiplyExact(nqx, nqz);
        int columns = Math.multiplyExact(ncx, ncz);
        long lastX = (long) bx0 + (long) (ncx - 1) * spacing;
        long lastZ = (long) bz0 + (long) (ncz - 1) * spacing;
        if ((bx0 >> 2) < qx0 || (bz0 >> 2) < qz0 || lastX > Integer.MAX_VALUE || lastZ > Integer.MAX_VALUE
            || (lastX >> 2) >= (long) qx0 + nqx || (lastZ >> 2) >= (long) qz0 + nqz) {
            throw new IllegalArgumentException("Graph columns lie outside the region flat-cache layout");
        }
        return columns;
    }

    /** Releases owned tables, kernel and program once; queued device work must already be finished. */
    @Override
    public void close() {
        for (int i = 0; i < tables.length; i++) {
            if (tables[i] != 0) {
                cl.releaseMem(tables[i]);
                tables[i] = 0;
            }
        }
        if (program != null) {
            program.close();
            program = null;
            kernel = null;
        }
    }
}
