package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;

import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuDevice;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.JavaToGpuSurfaceProgram;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceCapture;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

/**
 * Replays a game's surface batches ({@link SurfaceCapture}) on the device: the game's own generated rules and tables, so the
 * mods that made them (BWG, Tectonic) need not be loaded. Each batch runs the JavaToGpu path's {@code unpack}, column
 * {@code noise} and {@code build} as {@code SurfaceBatches} launches them, timed by OpenCL profiling. The column-noise marks
 * ({@code seen}) carry over from batch to batch and pass to pass as in the game, so the first pass is cold and the last is the
 * steady state to compare. The last pass also lists the costliest batches with their first chunk, to find the biomes.
 *
 * <pre>{@code
 * gradlew :fabric:testGpuBench --tests "*SurfaceReplayBench*" --no-configuration-cache
 *     -Dga2.bench.surfaceReplay=<capture file> [-Dga2.bench.passes=4] [-Dga2.bench.top=12]
 * }</pre>
 * The game writes a capture with {@code -Dgeneratoraccelerator2.gpu.surfaceCapture=<file>}. {@code -Dga2.bench.dumpRules=<file>} writes
 * the captured rules class as bytecode text, {@code -Dga2.bench.probe=true} adds a run with the walk's work counters.
 */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.bench.surfaceReplay", matches = ".+")
@Timeout(value = 30, unit = TimeUnit.MINUTES)
class SurfaceReplayBench {
    /** {@code SurfaceBatches}' batch capacity in chunks. */
    private static final int CAP = 32;

    private static void log(String fmt, Object... args) {
        System.out.println("[SurfaceReplay] " + String.format(Locale.ROOT, fmt, args));
    }

    @Test
    void replay() throws Exception {
        assertTrue(Boolean.getBoolean("generatoraccelerator2.gpu.profile"), "needs -Dgeneratoraccelerator2.gpu.profile=true (testGpuBench sets it)");
        Path file = Path.of(System.getProperty("ga2.bench.surfaceReplay"));
        int passes = Integer.getInteger("ga2.bench.passes", 4), top = Integer.getInteger("ga2.bench.top", 12);
        var capture = SurfaceCapture.read(file);
        assertFalse(capture.batches().isEmpty(), "no batches in " + file);
        int chunks = capture.batches().stream().mapToInt(SurfaceCapture.Batch::chunks).sum();
        log("%s: %d batches, %d chunks (%.1f a batch), %d rule slots", file, capture.batches().size(), chunks,
            (double) chunks / capture.batches().size(), capture.tables().config()[16]);
        ClassNode rules = new ClassNode();
        new ClassReader(capture.rulesClass()).accept(rules, 0);
        if (!Boolean.getBoolean("ga2.bench.asCaptured")) cheap(rules);
        String dump = System.getProperty("ga2.bench.dumpRules");
        if (dump != null) {
            // the generated rules as bytecode text, to read the shape the emitter gave the game's tree
            try (var out = new java.io.PrintWriter(java.nio.file.Files.newBufferedWriter(Path.of(dump)))) {
                new ClassReader(capture.rulesClass()).accept(new org.objectweb.asm.util.TraceClassVisitor(out), 0);
            }
            log("rules class written to %s", dump);
        }
        GpuDevice device = GpuComparisonSupport.device();
        try {
            List<Timed> last;
            long built = System.nanoTime();
            try (var program = new JavaToGpuSurfaceProgram(device, rules, capture.tables())) {
                log("device %s; program built in %.1f s (CUDA_CACHE_PATH=%s)", device.describe(), (System.nanoTime() - built) / 1e9,
                    System.getenv("CUDA_CACHE_PATH"));
                last = run(device, program, capture, passes, null);
            }
            report(last, top);
            if (Boolean.getBoolean("ga2.bench.probe")) {
                // a second compile with the walk's counters: atomics slow it, so its times are not reported
                ClassNode again = new ClassNode();
                new ClassReader(capture.rulesClass()).accept(again, 0);
                try (var probed = new JavaToGpuSurfaceProgram(device, again, capture.tables(), true)) {
                    List<int[]> counts = new ArrayList<>();
                    run(device, probed, capture, 1, counts);
                    probes(last, counts, top);
                }
            }
        } finally {
            GpuComparisonSupport.closeDevice(device);
        }
    }

    /**
     * Points the captured rules' calls of {@code test} for cheap conditions at {@code SurfaceBuildKernel.cheap}, as the emitter
     * writes them now, so that older captures time today's code ({@code -Dga2.bench.asCaptured=true} keeps the calls).
     * @param rules captured rules class
     */
    private static void cheap(ClassNode rules) {
        for (var m : rules.methods) {
            for (var insn : m.instructions) {
                if (insn instanceof org.objectweb.asm.tree.MethodInsnNode call && call.name.equals("test")) {
                    var p = call.getPrevious();
                    Object[] v = new Object[7];
                    for (int i = 6; i >= 0; i--) { v[i] = ((org.objectweb.asm.tree.LdcInsnNode) p).cst; p = p.getPrevious(); }
                    if (SurfaceBuildKernel.isCheap((Integer) v[0], (Integer) v[3], (Integer) v[4])) call.name = "cheap";
                }
            }
        }
    }

    /** One batch's timing: index in the capture, chunk count, device ns of unpack, noise and build, and its first chunk. */
    private record Timed(int index, int chunks, long unpack, long noise, long build, int x, int z) {}

    /**
     * Runs the capture's batches {@code passes} times.
     * @param counts when not null, receives each batch's work counters (a program with probes)
     * @return the last pass's timings
     */
    private static List<Timed> run(GpuDevice device, JavaToGpuSurfaceProgram program, SurfaceCapture.Capture capture, int passes,
                                   List<int[]> counts) {
        ClApi cl = device.cl;
        long q = device.queue;
        int height = capture.tables().config()[0];
        var first = capture.batches().get(0);
        // per-chunk bytes of each host buffer, from the first batch: storage, metadata, heightmap, windows, chunk parameters
        long[] perChunk = new long[first.buffers().length];
        for (int i = 0; i < perChunk.length; i++) {
            perChunk[i] = first.buffers()[i].length / first.chunks();
        }
        long rw = ClApi.MEM_READ_WRITE;
        long[] in = new long[perChunk.length];
        for (int i = 0; i < in.length; i++) {
            in[i] = cl.createBuffer(device.context, rw, Math.max(16, perChunk[i] * CAP));
        }
        long blocks = (long) CAP * 256 * height * 2;
        long blk = cl.createBuffer(device.context, rw, blocks), blk0 = cl.createBuffer(device.context, rw, blocks);
        long flag = cl.createBuffer(device.context, rw, CAP * 4L);
        long samples = cl.createBuffer(device.context, rw, program.columnNoiseBytes(CAP));
        ByteBuffer zeros = ByteBuffer.allocateDirect(CAP * 4).order(ByteOrder.nativeOrder());
        try {
            List<Timed> last = null;
            for (int pass = 1; pass <= passes; pass++) {
                List<Timed> timed = new ArrayList<>();
                long start = System.nanoTime();
                for (int b = 0; b < capture.batches().size(); b++) {
                    var batch = capture.batches().get(b);
                    int n = batch.chunks();
                    for (int i = 0; i < in.length; i++) {
                        ByteBuffer data = ByteBuffer.allocateDirect(Math.max(1, batch.buffers()[i].length)).order(ByteOrder.nativeOrder());
                        data.put(batch.buffers()[i]).flip();
                        if (data.remaining() > 0) cl.releaseEvent(cl.write(q, in[i], true, 0, data));
                    }
                    zeros.clear().limit(n * 4);
                    cl.releaseEvent(cl.write(q, flag, true, 0, zeros));
                    long eu = program.unpack(q, n, in[0], in[1], blk, blk0);
                    long en = program.noise(q, n, in[2], in[3], in[4], samples);
                    long eb = program.build(q, n, blk, in[2], in[3], in[4], flag, samples);
                    cl.finish(q);
                    if (counts != null) counts.add(program.probes(q));
                    ByteBuffer cpar = ByteBuffer.wrap(batch.buffers()[4]).order(ByteOrder.nativeOrder());
                    timed.add(new Timed(b, n, cl.eventNanos(eu), cl.eventNanos(en), cl.eventNanos(eb), cpar.getInt(0), cpar.getInt(4)));
                    cl.releaseEvent(eu);
                    cl.releaseEvent(en);
                    cl.releaseEvent(eb);
                }
                long chunks = timed.stream().mapToLong(Timed::chunks).sum();
                log("pass %d: sbuild %.1f, snoise %.1f, sunpack %.1f us/chunk; wall %.0f ms", pass,
                    timed.stream().mapToLong(Timed::build).sum() / 1e3 / chunks, timed.stream().mapToLong(Timed::noise).sum() / 1e3 / chunks,
                    timed.stream().mapToLong(Timed::unpack).sum() / 1e3 / chunks, (System.nanoTime() - start) / 1e6);
                last = timed;
            }
            return last;
        } finally {
            cl.finish(q);
            for (long m : in) cl.releaseMem(m);
            for (long m : new long[] { blk, blk0, flag, samples }) cl.releaseMem(m);
        }
    }

    /** Counter names by index ({@code SurfaceBuildKernel.PROBE_*}; 0-13 predicate opcodes). */
    private static final String[] PROBE_NAMES = { "biome", "noise2d", "vgradient", "yabove", "water", "stonedepth", "steep",
        "spread", "hole", "abovePrelim", "cold", "extern", "noise3d", "op?", "-", "-", "steps", "applies", "walkSamples", "bands",
        "compatBands", "zooms", "coldSimplex", "coldHigh" };

    /** Work per chunk over the whole capture and in its costliest batches, from a probed pass. */
    private static void probes(List<Timed> timed, List<int[]> counts, int top) {
        long[] all = new long[SurfaceBuildKernel.PROBES];
        long chunks = 0;
        for (int b = 0; b < counts.size(); b++) {
            for (int i = 0; i < all.length; i++) all[i] += counts.get(b)[i] & 0xffffffffL;
            chunks += timed.get(b).chunks();
        }
        log("work per chunk, whole capture: %s", perChunk(all, chunks));
        var costly = timed.stream().sorted(Comparator.comparingLong(Timed::build).reversed()).limit(top).toList();
        for (Timed t : costly) {
            long[] c = new long[all.length];
            for (int i = 0; i < c.length; i++) c[i] = counts.get(t.index())[i] & 0xffffffffL;
            log("  batch %d (%.0f us/chunk): %s", t.index(), t.build() / 1e3 / t.chunks(), perChunk(c, t.chunks()));
        }
    }

    private static String perChunk(long[] c, long chunks) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < c.length; i++) {
            if (c[i] == 0) continue;
            s.append(PROBE_NAMES[i]).append(' ').append(String.format(Locale.ROOT, "%.0f", (double) c[i] / chunks)).append(", ");
        }
        return s.length() == 0 ? "none" : s.substring(0, s.length() - 2);
    }

    /** The last pass's spread of build time per chunk over batches, and its costliest batches. */
    private static void report(List<Timed> timed, int top) {
        double[] us = timed.stream().mapToDouble(t -> t.build() / 1e3 / t.chunks()).sorted().toArray();
        log("sbuild us/chunk over batches: p10 %.1f, median %.1f, p90 %.1f, max %.1f", us[us.length / 10], us[us.length / 2],
            us[us.length * 9 / 10], us[us.length - 1]);
        long total = timed.stream().mapToLong(Timed::build).sum();
        var costly = timed.stream().sorted(Comparator.comparingLong(Timed::build).reversed()).limit(top).toList();
        long share = costly.stream().mapToLong(Timed::build).sum();
        log("the %d costliest batches hold %.0f%% of sbuild:", costly.size(), 100.0 * share / total);
        for (Timed t : costly) {
            log("  batch %d: %d chunks from chunk %d,%d (block %d,%d): sbuild %.2f ms (%.0f us/chunk), snoise %.2f ms", t.index(), t.chunks(),
                t.x(), t.z(), t.x() * 16, t.z() * 16, t.build() / 1e6, t.build() / 1e3 / t.chunks(), t.noise() / 1e6);
        }
        log("batch sizes: %s", Arrays.toString(timed.stream().mapToInt(Timed::chunks).sorted().distinct().toArray()));
    }
}
