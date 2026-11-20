package dev.denismasterherobrine.generatoraccelerator2.gpu;

import com.google.gson.GsonBuilder;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.ClApi;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;

/**
 * Records single kernel launches for offline replay ({@link KernelBenchReplay}). While armed, the first launch of every
 * kernel name is captured: program source and build options, argument values, every buffer argument's bytes before the
 * launch and after it (the reference output). Unarmed, calls pass through with only handle bookkeeping.
 */
final class KernelCapture implements InvocationHandler {
    /** Program source and options by program handle. */
    private record Program(String source, String options) {}
    /** One recorded argument: kind is mem, int, long, float or double. */
    private record Arg(String kind, long bits) {}

    /** Real native binding. */
    private final ClApi delegate;
    /** Programs built from source. */
    private final Map<Long, Program> programs = new HashMap<>();
    /** Kernel handle to (program handle, name). */
    private final Map<Long, Map.Entry<Long, String>> kernels = new HashMap<>();
    /** Buffer handle to size in bytes. */
    private final Map<Long, Long> buffers = new HashMap<>();
    /** Current argument values by kernel handle. */
    private final Map<Long, TreeMap<Integer, Arg>> args = new HashMap<>();
    /** Kernel names already captured in this arming. */
    private final Set<String> captured = new HashSet<>();
    /** Destination directory while armed, otherwise null. */
    private volatile Path armed;
    /** Call counts by method name, for diagnostics. */
    private final Map<String, Integer> calls = new TreeMap<>();
    /** Why armed launches were skipped, for diagnostics. */
    private final Map<String, Integer> skipped = new TreeMap<>();

    /** @param delegate native binding */
    KernelCapture(ClApi delegate) { this.delegate = delegate; }

    /** @return recording binding */
    ClApi proxy() { return (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, this); }

    /** @param directory destination for this backend's snapshots, or null to stop recording */
    synchronized void arm(Path directory) { if (directory != null) captured.clear(); armed = directory; }

    /** @return kernel names captured since the last arming */
    synchronized Set<String> captured() { return new TreeSet<>(captured); }

    /** @return call counts and skip reasons since creation */
    synchronized String stats() { return "calls " + calls + ", skipped " + skipped; }

    @Override
    public synchronized Object invoke(Object proxy, Method method, Object[] a) throws Throwable {
        String name = method.getName();
        calls.merge(name, 1, Integer::sum);
        if (name.equals("launch") && armed != null) {
            capture(a);
        }
        Object result;
        try { result = method.invoke(delegate, a); }
        catch (InvocationTargetException failure) { throw failure.getCause(); }
        switch (name) {
            case "buildProgram" -> programs.put((Long) result, new Program((String) a[2], (String) a[3]));
            case "createKernel" -> kernels.put((Long) result, Map.entry((Long) a[0], (String) a[1]));
            case "createBuffer" -> buffers.put((Long) result, a[2] instanceof ByteBuffer data ? (long) data.remaining() : (Long) a[2]);
            case "pinned" -> { long[] out = (long[]) a[3]; buffers.put(out[0], (Long) a[2]); }
            case "argMem" -> arg(a, "mem", (Long) a[2]);
            case "argInt" -> arg(a, "int", (Integer) a[2]);
            case "argLong" -> arg(a, "long", (Long) a[2]);
            case "argFloat" -> arg(a, "float", Float.floatToRawIntBits((Float) a[2]));
            case "argDouble" -> arg(a, "double", Double.doubleToRawLongBits((Double) a[2]));
            default -> { }
        }
        return result;
    }

    private void arg(Object[] a, String kind, long bits) {
        args.computeIfAbsent((Long) a[0], k -> new TreeMap<>()).put((Integer) a[1], new Arg(kind, bits));
    }

    /**
     * Captures inputs, runs the launch once synchronously and records the outputs; the real launch then runs again, so the
     * pipeline sees a normal enqueue. Kernels that accumulate into their outputs are recorded before the first launch only.
     */
    private void capture(Object[] a) throws Exception {
        long queue = (Long) a[0], kernel = (Long) a[1], global = (Long) a[2], local = (Long) a[3];
        var owner = kernels.get(kernel);
        if (owner == null) { skipped.merge("unknown kernel", 1, Integer::sum); return; }
        if (captured.contains(owner.getValue())) return;
        Program program = programs.get(owner.getKey());
        if (program == null) { skipped.merge("binary program " + owner.getValue(), 1, Integer::sum); return; }
        captured.add(owner.getValue());
        if (a.length > 4 && (Long) a[4] != 0) delegate.waitFor((Long) a[4]);
        delegate.finish(queue);
        Path dir = armed.resolve(owner.getValue());
        Files.createDirectories(dir);
        // buffers of an earlier capture have other handles and would otherwise stay next to the new ones
        try (var old = Files.list(dir)) { for (Path f : old.toList()) Files.delete(f); }
        Files.writeString(dir.resolve("program.cl"), program.source());
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("kernel", owner.getValue()); meta.put("options", program.options()); meta.put("global", global); meta.put("local", local);
        List<Map<String, Object>> list = new ArrayList<>();
        Set<Long> mems = new LinkedHashSet<>();
        for (var e : args.getOrDefault(kernel, new TreeMap<>()).entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>(); row.put("index", e.getKey()); row.put("kind", e.getValue().kind());
            if (e.getValue().kind().equals("mem")) {
                long mem = e.getValue().bits(); row.put("mem", Long.toHexString(mem)); row.put("bytes", buffers.getOrDefault(mem, -1L)); mems.add(mem);
            } else row.put("bits", e.getValue().bits());
            list.add(row);
        }
        meta.put("args", list);
        for (long mem : mems) dump(queue, mem, dir.resolve(Long.toHexString(mem) + ".in"));
        long event = delegate.launch(queue, kernel, global, local);
        delegate.finish(queue); delegate.releaseEvent(event);
        for (long mem : mems) dump(queue, mem, dir.resolve(Long.toHexString(mem) + ".out"));
        // restore inputs: the pipeline's own launch must see the original state
        for (long mem : mems) {
            byte[] in = Files.readAllBytes(dir.resolve(Long.toHexString(mem) + ".in"));
            ByteBuffer buf = ByteBuffer.allocateDirect(in.length); buf.put(in).flip();
            delegate.write(queue, mem, true, 0, buf);
        }
        Files.writeString(dir.resolve("meta.json"), new GsonBuilder().setPrettyPrinting().create().toJson(meta));
    }

    private void dump(long queue, long mem, Path file) throws Exception {
        long bytes = buffers.getOrDefault(mem, -1L);
        if (bytes <= 0 || bytes > Integer.MAX_VALUE) throw new IllegalStateException("unknown buffer size for " + Long.toHexString(mem));
        ByteBuffer buf = ByteBuffer.allocateDirect((int) bytes);
        delegate.read(queue, mem, true, 0, buf);
        byte[] out = new byte[(int) bytes]; buf.rewind(); buf.get(out);
        Files.write(file, out);
    }
}
