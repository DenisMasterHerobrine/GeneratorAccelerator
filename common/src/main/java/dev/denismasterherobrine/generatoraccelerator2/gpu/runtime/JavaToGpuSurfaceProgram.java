package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.GpuSurfaceEmitter;
import dev.denismasterherobrine.generatoraccelerator2.gpu.codegen.JavaToGpuCompiler;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceSectionKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceCapture;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceJavaPlan;
import java.nio.ByteBuffer;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

/** Owns five compiled surface entries and their immutable tables. All batch buffers and queues are borrowed. */
public final class JavaToGpuSurfaceProgram implements AutoCloseable {
    /** Binding for the existing device context. */
    private final ClApi cl;
    /** Owned program and kernels. */
    private final JavaToGpuProgram program;
    /** Prepared entry bindings. */
    private final KernelBindings unpack, build, pack, heights, noise;
    /** Owned read-only tables in build-parameter order, followed by heightmap flags. */
    private final long[] tables = new long[7];
    /** Dimension layout in blocks, quarts and sections. */
    private final int height, minY, window, sections;
    /** Column samples per column: the dimension's rule slots and {@link SurfaceBuildKernel#EXTRA_SLOTS}. */
    private final int columnSlots;
    /**
     * Per surface biome and column slot, whether a column of the biome read the slot. Lives as long as the program: the build walk
     * marks the slots it samples, the column noise of later batches samples them. Batches run in order on one queue.
     */
    private long seen;

    /**
     * Compiles all entries and binds seed-dependent data before publishing the surface stage.
     * @param device existing GA2 OpenCL device
     * @param plan resolved dimension rules and table data
     * @throws RuntimeException for invalid layout or compiler/driver failure
     */
    public JavaToGpuSurfaceProgram(GpuDevice device, SurfaceJavaPlan plan) {
        this(device, GpuSurfaceEmitter.rules(plan), Tables.of(plan));
    }

    /**
     * The program's primitive tables, as uploaded: noise permutations and octaves, layout, factors, the seed-dependent surface
     * table, state kinds and heightmap/fluid flags.
     */
    public record Tables(byte[] perm, double[] oct, int[] config, double[] factors, int[] table, byte[] kinds, byte[] flags,
                         boolean parallel) {
        /** @param plan resolved dimension plan
         * @return its tables
         */
        public static Tables of(SurfaceJavaPlan plan) {
            return new Tables(plan.noises.permutations(), plan.noises.octaves(), plan.config, plan.factors, plan.table, plan.kinds,
                plan.flags, plan.parallel);
        }
    }

    /** The generated rules class as class-file bytes, kept for {@code SurfaceCapture} only while one is armed, else null. */
    private final byte[] rulesClass;
    /** The uploaded tables. */
    private final Tables data;

    /**
     * Compiles a generated rules class over the tables. The plan's constructor goes through here, and so does a replay of a
     * captured program.
     * @param device existing GA2 OpenCL device
     * @param rules generated class ({@link GpuSurfaceEmitter#rules})
     * @param t tables
     * @throws RuntimeException for invalid layout or compiler/driver failure
     */
    public JavaToGpuSurfaceProgram(GpuDevice device, ClassNode rules, Tables t) {
        this(device, rules, t, false);
    }

    /** Marks in {@link #seen}; with probes on, {@link SurfaceBuildKernel#PROBES} counters follow them. */
    private final int marks;
    /** Whether the build walk counts its work. */
    private final boolean probe;

    /**
     * Compiles a generated rules class over the tables, optionally with the build walk's work counters (replay bench).
     * @param device existing GA2 OpenCL device
     * @param rules generated class ({@link GpuSurfaceEmitter#rules})
     * @param t tables
     * @param probe whether {@code build} counts its work, read back by {@link #probes}
     * @throws RuntimeException for invalid layout or compiler/driver failure
     */
    public JavaToGpuSurfaceProgram(GpuDevice device, ClassNode rules, Tables t, boolean probe) {
        this.cl = device.cl;
        this.probe = probe;
        this.data = t;
        this.height = t.config[0]; this.minY = t.config[1]; this.window = t.config[3]; this.sections = height / 16;
        this.columnSlots = t.config[16] + SurfaceBuildKernel.EXTRA_SLOTS;
        if (SurfaceCapture.ARMED) {
            // before the compiler sees the tree
            ClassWriter writer = new ClassWriter(0);
            rules.accept(writer);
            rulesClass = writer.toByteArray();
        } else {
            rulesClass = null;
        }
        var limits = cl.limits(device.info.device());
        var artifact = JavaToGpuCompiler.compileForDevice(GpuSurfaceEmitter.unit(rules, t.config[16], probe), device.info, limits);
        this.marks = Math.multiplyExact(Math.max(1, t.config[17]), columnSlots);
        program = new JavaToGpuProgram(device, artifact, "", limits);
        try {
            unpack = program.kernel("unpack"); build = program.kernel("build"); pack = program.kernel("pack"); heights = program.kernel("heights");
            noise = program.kernel("noise");
            int words = marks + (probe ? SurfaceBuildKernel.PROBES : 0);
            seen = cl.createBuffer(device.context, ClApi.MEM_READ_WRITE, GpuWorldgen.ints(new int[words]));
            noise.buffer(8, seen, words); build.buffer(12, seen, words);
            upload(device.context, 0, GpuWorldgen.bytes(t.perm), t.perm.length);
            upload(device.context, 1, GpuWorldgen.doubles(t.oct), t.oct.length);
            upload(device.context, 2, GpuWorldgen.ints(t.config), t.config.length);
            upload(device.context, 3, GpuWorldgen.doubles(t.factors), t.factors.length);
            upload(device.context, 4, GpuWorldgen.ints(t.table), t.table.length);
            upload(device.context, 5, GpuWorldgen.bytes(t.kinds), t.kinds.length);
            tables[6] = cl.createBuffer(device.context, ClApi.MEM_READ_ONLY, GpuWorldgen.bytes(t.flags));
            pack.buffer(3, tables[6], t.flags.length); heights.buffer(1, tables[6], t.flags.length);
            pack.i32(7, height); pack.i32(8, t.parallel ? 1 : 0);
            unpack.i32(5, height); heights.i32(4, height); heights.i32(5, minY);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    /** @param context OpenCL context
     * @param index table/parameter index
     * @param data primitive data in native order
     * @param elements logical array length
     */
    private void upload(long context, int index, ByteBuffer data, int elements) {
        tables[index] = cl.createBuffer(context, ClApi.MEM_READ_ONLY, data);
        build.buffer(index, tables[index], elements);
        if (index <= 4) noise.buffer(index, tables[index], elements);
    }

    /** @param chunks batch capacity in chunks
     * @return bytes of the column-sample buffer {@link #noise} fills and {@link #build} reads
     */
    public long columnNoiseBytes(int chunks) { return (long) chunks * 256 * columnSlots * 8; }

    /** @return the generated rules class bytes while a capture is armed, else null */
    public byte[] rulesClass() { return rulesClass; }

    /** @return the uploaded tables */
    public Tables data() { return data; }

    /**
     * Reads the build walk's work counters and zeroes them (a program compiled with probes only).
     * @param queue the batch queue, drained by this call
     * @return {@link SurfaceBuildKernel#PROBES} counts since the last read
     */
    public int[] probes(long queue) {
        if (!probe) throw new IllegalStateException("surface program compiled without probes");
        ByteBuffer out = ByteBuffer.allocateDirect(SurfaceBuildKernel.PROBES * 4).order(java.nio.ByteOrder.nativeOrder());
        cl.releaseEvent(cl.read(queue, seen, true, (long) marks * 4, out));
        int[] counts = new int[SurfaceBuildKernel.PROBES];
        out.asIntBuffer().get(counts);
        ByteBuffer zeros = ByteBuffer.allocateDirect(SurfaceBuildKernel.PROBES * 4).order(java.nio.ByteOrder.nativeOrder());
        cl.releaseEvent(cl.write(queue, seen, true, (long) marks * 4, zeros));
        return counts;
    }

    /**
     * Samples every column noise of the batch; launch before {@link #build} on the same in-order queue.
     * @param queue batch queue
     * @param chunks active chunk count
     * @param tops input heightmap
     * @param win biome windows
     * @param cpar chunk coordinates and preliminary heights
     * @param samples column-sample buffer of at least {@link #columnNoiseBytes} bytes
     * @return owned completion event
     */
    public long noise(long queue, int chunks, long tops, long win, long cpar, long samples) {
        entries(chunks);
        int n = Math.multiplyExact(chunks * 256, columnSlots);
        noise.buffer(5, tops, chunks * 256); noise.buffer(6, win, chunks * window); noise.buffer(7, cpar, chunks * 8);
        noise.buffer(9, samples, n); noise.i32(10, chunks);
        return noise.launch(queue, n, 64);
    }

    /** @param queue batch queue
     * @param chunks active chunk count
     * @param packed noise section words
     * @param meta noise section metadata
     * @param blocks live surface blocks
     * @param before original ids
     * @return owned completion event
     */
    public long unpack(long queue, int chunks, long packed, long meta, long blocks, long before) {
        int entries = entries(chunks), n = chunks * sections;
        unpack.buffer(0, packed, n * 256); unpack.buffer(1, meta, n * SurfaceSectionKernel.INPUT_META);
        unpack.buffer(2, blocks, entries); unpack.buffer(3, before, entries); unpack.i32(4, chunks);
        return unpack.launch(queue, entries, 128);
    }

    /** @param queue batch queue
     * @param chunks active chunk count
     * @param blocks live ids
     * @param tops input heightmap
     * @param win biome windows
     * @param cpar chunk coordinates and preliminary heights
     * @param fallback chunk status
     * @param samples column samples {@link #noise} filled
     * @return owned completion event
     */
    public long build(long queue, int chunks, long blocks, long tops, long win, long cpar, long fallback, long samples) {
        int entries = entries(chunks);
        build.buffer(6, blocks, entries); build.buffer(7, tops, chunks * 256); build.buffer(8, win, chunks * window);
        build.buffer(9, cpar, chunks * 8); build.buffer(10, fallback, chunks);
        build.buffer(11, samples, chunks * 256 * columnSlots); build.i32(13, chunks);
        return build.launch(queue, chunks * 256, 64);
    }

    /** @param queue batch queue
     * @param chunks active chunk count
     * @param before original ids
     * @param blocks live ids
     * @param meta original palette metadata
     * @param storage output packed words
     * @param output output palettes and histograms
     * @param marks output changed fluid marks
     * @return owned completion event
     */
    public long pack(long queue, int chunks, long before, long blocks, long meta, long storage, long output, long marks) {
        int entries = entries(chunks), n = chunks * sections;
        pack.buffer(0, before, entries); pack.buffer(1, blocks, entries); pack.buffer(2, meta, n * SurfaceSectionKernel.INPUT_META);
        pack.buffer(4, storage, n * 512); pack.buffer(5, output, n * SurfaceSectionKernel.OUTPUT_META); pack.buffer(6, marks, n * 64);
        return pack.launch(queue, n * 256, 256);
    }

    /** @param queue batch queue
     * @param chunks active chunk count
     * @param blocks live ids
     * @param stops two output heights per column
     * @return owned completion event
     */
    public long heights(long queue, int chunks, long blocks, long stops) {
        entries(chunks);
        int cols = chunks * 256;
        heights.buffer(0, blocks, cols * height); heights.buffer(2, stops, cols * 2); heights.i32(3, chunks);
        return heights.launch(queue, cols, 64);
    }

    /**
     * Validates every batch-index range before binding buffers, including the largest per-section metadata layout.
     * @param chunks positive active chunk count
     * @return logical number of 16-bit block entries
     * @throws IllegalArgumentException for empty batches
     * @throws ArithmeticException for an index range exceeding a signed int
     * @throws IllegalStateException when the program has been closed
     */
    private int entries(int chunks) {
        program.kernel("build");
        if (chunks <= 0) throw new IllegalArgumentException("Empty surface batch");
        Math.multiplyExact(chunks, window);
        Math.multiplyExact(Math.multiplyExact(chunks, sections), SurfaceSectionKernel.OUTPUT_META);
        return Math.multiplyExact(Math.multiplyExact(chunks, 256), height);
    }

    /** Releases the compiled program and its tables; callers drain queued work before closing. */
    @Override public void close() {
        try { program.close(); }
        finally {
            if (seen != 0) { cl.releaseMem(seen); seen = 0; }
            for (int i = tables.length - 1; i >= 0; i--) if (tables[i] != 0) {
                cl.releaseMem(tables[i]); tables[i] = 0;
            }
        }
    }
}
