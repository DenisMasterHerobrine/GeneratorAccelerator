package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import com.sixik.gpu.frontend.asm.AsmJit;
import com.sixik.gpu.frontend.asm.ClassSource;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuExternTables;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.ClEmitter;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ExternSamplers;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.ExternKernel;
import java.nio.ByteBuffer;
import java.util.*;

/** Owns the JavaToGpu sampler preflight program and its one packed table; sampling buffers live only during a check. */
public final class JavaToGpuExternProgram implements AutoCloseable {
    /** Existing context and queues, never closed here. */
    private final GpuDevice device;
    /** Owned native program and probe kernel. */
    private final JavaToGpuProgram program;
    /** Probe ABI. */
    private final KernelBindings probe;
    /** Primitive sampler descriptors; preparation builder and mod objects are not retained. */
    private final Map<Integer, GpuExternTables.Entry> entries = new LinkedHashMap<>();
    /** Owned packed float buffer, zero after close. */
    private long records;

    /** @param device existing OpenCL context
     * @param samplers slots to validate on this device
     * @throws RuntimeException for invalid forms, compiler/driver failure or allocation failure
     */
    public JavaToGpuExternProgram(GpuDevice device, Collection<Integer> samplers) {
        this.device = device;
        List<Float> values = new ArrayList<>(); var builder = new GpuExternTables(values, 0);
        for (int index : samplers) entries.put(index, builder.collect(index));
        if (entries.isEmpty()) throw new IllegalArgumentException("No GPU extern samplers");
        float[] data = new float[Math.max(1, values.size())]; for (int i = 0; i < values.size(); i++) data[i] = values.get(i);
        String owner = ExternKernel.class.getName().replace('.', '/');
        var unit = new AsmJit.Unit(ClassSource.of(ExternKernel.class.getClassLoader()), Map.of(),
            List.of(AsmJit.Entry.of(owner, "probe", "([F[D[DIIIII)V")));
        var artifact = JavaToGpuCompiler.compileForDevice(unit, device.info, device.cl.limits(device.info.device()));
        program = new JavaToGpuProgram(device, artifact);
        try {
            probe = program.kernel("probe");
            records = device.cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.floats(data));
            probe.buffer(0, records, data.length);
        } catch (RuntimeException | Error failure) { close(); throw failure; }
    }

    /** @param sampler registered slot from construction
     * @param coordinates XYZ triples, in the sampler's input units
     * @return sampled values, FNL widened from float
     * @throws IllegalArgumentException for empty/misaligned points or an unknown sampler
     * @throws IllegalStateException after close
     * @throws ArithmeticException if the input or output cannot fit a direct byte buffer
     */
    public double[] sample(int sampler, double[] coordinates) {
        program.kernel("probe");
        var entry = entries.get(sampler);
        if (entry == null || coordinates.length == 0 || coordinates.length % 3 != 0) throw new IllegalArgumentException("Invalid extern probe input");
        int n = coordinates.length / 3;
        int bytes = Math.multiplyExact(n, Double.BYTES);
        Math.multiplyExact(coordinates.length, Double.BYTES);
        long in = 0, out = 0;
        var cl = device.cl;
        try {
            in = cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.doubles(coordinates));
            out = cl.createBuffer(device.context, ClApi.MEM_WRITE_ONLY, bytes);
            probe.buffer(1, in, coordinates.length); probe.buffer(2, out, n);
            probe.i32(3, entry.kind()); probe.i32(4, entry.ints()); probe.i32(5, entry.floats()); probe.i32(6, entry.vectors()); probe.i32(7, n);
            cl.releaseEvent(probe.launch(device.queue, ((long) n + 63) / 64 * 64, 64));
            ByteBuffer result = GpuWorldgen.direct(bytes);
            cl.releaseEvent(cl.read(device.queue, out, true, 0, result));
            double[] data = new double[n]; result.asDoubleBuffer().get(data); return data;
        } finally {
            if (out != 0) cl.releaseMem(out); if (in != 0) cl.releaseMem(in);
        }
    }

    /**
     * Checks the compiled sampler against the registered CPU object before publishing a world's GPU backend.
     * @param sampler registered sampler slot from construction
     * @param coordinates nonempty XYZ triples covering the preflight input spread
     * @throws ClEmitter.Unsupported if any result differs by a single bit
     */
    void verify(int sampler, double[] coordinates) {
        double[] actual = sample(sampler, coordinates);
        boolean fnl = entries.get(sampler).kind() == ExternSamplers.GpuForm.FNL_CELLULAR;
        for (int i = 0; i < actual.length; i++) {
            double expected = ExternSamplers.sample(sampler, coordinates[i * 3], coordinates[i * 3 + 1], coordinates[i * 3 + 2]);
            if (fnl) expected = (double) (float) expected;
            if (Double.doubleToRawLongBits(expected) != Double.doubleToRawLongBits(actual[i])) {
                throw new ClEmitter.Unsupported("another mod's noise (extern " + sampler + ") differs through JavaToGpu at "
                    + coordinates[i * 3] + ", " + coordinates[i * 3 + 1] + ", " + coordinates[i * 3 + 2] + ": " + expected + " vs " + actual[i]);
            }
        }
    }

    /** Releases the sole packed table, probe kernel and native program once. */
    @Override public void close() {
        if (records != 0) { device.cl.releaseMem(records); records = 0; }
        program.close();
    }
}
