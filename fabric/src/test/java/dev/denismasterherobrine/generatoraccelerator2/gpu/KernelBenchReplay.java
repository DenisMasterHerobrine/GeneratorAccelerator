package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Replays kernels captured by {@link KernelBenchCapture} without Minecraft worldgen: builds each program (optionally from
 * an edited source), checks the first launch against the recorded output and times interleaved launches of all variants.
 *
 * <p>{@code -Dga2.bench.replay=<snapshot>[@<edited.cl>],...} ({@code |} would be a pipe for {@code gradlew.bat}); {@code ga2.bench.iterations} (default 200). The first
 * variant is the baseline for the ratio column. Prints the PTX shape of each kernel (callees included);
 * {@code ga2.bench.ptx=<dir>} also saves each program binary there.</p>
 */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.bench.replay", matches = ".+")
@Timeout(value = 10, unit = TimeUnit.MINUTES)
class KernelBenchReplay {
    /** One prepared variant. */
    private static final class Variant {
        String label; long program, kernel, global, local; Map<String, Long> mems = new LinkedHashMap<>();
        Map<String, byte[]> expected = new LinkedHashMap<>(); long[] times; String check, ptx;
    }

    @Test
    void replay() throws Exception {
        int iterations = Integer.getInteger("ga2.bench.iterations", 200), warmup = Math.max(5, iterations / 10);
        var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath()); ClApi cl = loaded.api();
        var info = cl.devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
        long context = cl.createContext(info.platform(), info.device()), queue = cl.createQueue(context, info.device(), true);
        List<Variant> variants = new ArrayList<>();
        try {
            for (String spec : System.getProperty("ga2.bench.replay").split(",")) variants.add(prepare(cl, context, queue, info.device(), spec.trim()));
            for (var v : variants) v.times = new long[iterations];
            for (int i = -warmup; i < iterations; i++) for (var v : variants) {
                long event = cl.launch(queue, v.kernel, v.global, v.local);
                cl.finish(queue);
                if (i >= 0) v.times[i] = cl.eventNanos(event);
                cl.releaseEvent(event);
            }
            double base = median(variants.get(0).times);
            System.out.println("[KernelBench] " + info.name() + ", " + iterations + " interleaved launches each");
            for (var v : variants) {
                double med = median(v.times);
                long min = Arrays.stream(v.times).min().orElse(0);
                System.out.printf(Locale.ROOT, "[KernelBench] %-48s median %9.1f us  min %9.1f us  x%.3f  %s%n", v.label, med / 1e3, min / 1e3, med / base, v.check);
                System.out.println("[KernelBench]     ptx: " + v.ptx);
            }
        } finally {
            for (var v : variants) { v.mems.values().forEach(cl::releaseMem); if (v.kernel != 0) cl.releaseKernel(v.kernel); if (v.program != 0) cl.releaseProgram(v.program); }
            cl.releaseQueue(queue); cl.releaseContext(context);
        }
    }

    private static Variant prepare(ClApi cl, long context, long queue, long device, String spec) throws Exception {
        String[] parts = spec.split("@");
        Path dir = Path.of(parts[0]).toAbsolutePath();
        JsonObject meta = JsonParser.parseString(Files.readString(dir.resolve("meta.json"))).getAsJsonObject();
        Variant v = new Variant();
        String name = meta.get("kernel").getAsString();
        v.label = dir.getParent().getFileName() + "/" + name + (parts.length > 1 ? " <" + Path.of(parts[1]).getFileName() + ">" : "");
        String source = Files.readString(parts.length > 1 ? Path.of(parts[1]) : dir.resolve("program.cl"));
        StringBuilder log = new StringBuilder();
        String extra = System.getProperty("ga2.bench.options", "");
        v.program = cl.buildProgram(context, device, source, (meta.get("options").getAsString() + " " + extra).trim(), log);
        if (!extra.isEmpty()) {
            for (String line : log.toString().split("\n")) {
                if (line.contains(name) || line.contains("registers") || line.contains("Used")) System.out.println("[KernelBench]     build: " + line.trim());
            }
        }
        v.kernel = cl.createKernel(v.program, name);
        v.global = meta.get("global").getAsLong(); v.local = meta.get("local").getAsLong();
        for (JsonElement e : meta.getAsJsonArray("args")) {
            JsonObject a = e.getAsJsonObject(); int index = a.get("index").getAsInt();
            switch (a.get("kind").getAsString()) {
                case "mem" -> {
                    String id = a.get("mem").getAsString();
                    Long mem = v.mems.get(id);
                    if (mem == null) {
                        byte[] in = Files.readAllBytes(dir.resolve(id + ".in")), out = Files.readAllBytes(dir.resolve(id + ".out"));
                        ByteBuffer data = ByteBuffer.allocateDirect(in.length).order(ByteOrder.nativeOrder()); data.put(in).flip();
                        mem = cl.createBuffer(context, ClApi.MEM_READ_WRITE, data); v.mems.put(id, mem);
                        if (!Arrays.equals(in, out)) v.expected.put(id, out);
                    }
                    cl.argMem(v.kernel, index, mem);
                }
                case "int" -> cl.argInt(v.kernel, index, (int) a.get("bits").getAsLong());
                case "long" -> cl.argLong(v.kernel, index, a.get("bits").getAsLong());
                case "float" -> cl.argFloat(v.kernel, index, Float.intBitsToFloat((int) a.get("bits").getAsLong()));
                case "double" -> cl.argDouble(v.kernel, index, Double.longBitsToDouble(a.get("bits").getAsLong()));
                default -> throw new IllegalStateException("unknown argument kind " + a);
            }
        }
        long event = cl.launch(queue, v.kernel, v.global, v.local); cl.finish(queue); cl.releaseEvent(event);
        v.check = check(cl, queue, v);
        String binary = new String(cl.programBinary(v.program), StandardCharsets.ISO_8859_1);
        v.ptx = Ptx.shape(binary, name);
        String ptxDir = System.getProperty("ga2.bench.ptx");
        if (ptxDir != null) {
            Path out = Path.of(ptxDir).resolve(v.label.replaceAll("[^\\w.-]+", "_") + ".ptx");
            Files.createDirectories(out.getParent());
            Files.writeString(out, binary, StandardCharsets.ISO_8859_1);
        }
        assertNotEquals(0, v.kernel);
        return v;
    }

    /** Compares every buffer the recorded launch changed with the replayed one, as 8-byte words and as doubles. */
    private static String check(ClApi cl, long queue, Variant v) {
        if (v.expected.isEmpty()) return "no outputs";
        long words = 0, differ = 0; double maxAbs = 0;
        for (var e : v.expected.entrySet()) {
            byte[] want = e.getValue(); ByteBuffer got = ByteBuffer.allocateDirect(want.length).order(ByteOrder.nativeOrder());
            cl.read(queue, v.mems.get(e.getKey()), true, 0, got); got.rewind();
            String dumpDir = System.getProperty("ga2.bench.ptx");
            if (dumpDir != null) {
                try {
                    byte[] bytes = new byte[want.length]; got.get(bytes); got.rewind();
                    Files.write(Path.of(dumpDir).resolve(v.label.replaceAll("[^\\w.-]+", "_") + "." + e.getKey() + ".out"), bytes);
                } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }
            ByteBuffer exp = ByteBuffer.wrap(want).order(ByteOrder.nativeOrder());
            for (int i = 0; i + 8 <= want.length; i += 8) {
                words++; long a = got.getLong(i), b = exp.getLong(i);
                if (a != b) { differ++; double d = Math.abs(Double.longBitsToDouble(a) - Double.longBitsToDouble(b)); if (!Double.isNaN(d)) maxAbs = Math.max(maxAbs, d); }
            }
        }
        return differ == 0 ? "output bit-identical" : String.format(Locale.ROOT, "output differs: %d of %d words, max |d| %.3g (as double)", differ, words, maxAbs);
    }

    private static double median(long[] values) { long[] s = values.clone(); Arrays.sort(s); return s[s.length / 2]; }

    /** Static PTX shape of a kernel and every function it calls. */
    static final class Ptx {
        private static final Pattern HEAD = Pattern.compile("(\\.entry|\\.func)\\s*(\\([^)]*\\)\\s*)?([A-Za-z_$][\\w$]*)\\s*\\(");
        private static final Pattern CALL = Pattern.compile("call(?:\\.uni)?\\s*(?:\\([^)]*\\),\\s*)?\\s*([A-Za-z_$][\\w$]*)");

        static String shape(String ptx, String entry) {
            Map<String, String> bodies = new HashMap<>();
            Matcher m = HEAD.matcher(ptx);
            while (m.find()) {
                int open = ptx.indexOf('{', m.end()), semi = ptx.indexOf(';', m.end());
                if (open < 0 || semi >= 0 && semi < open) continue;
                int depth = 0, j = open;
                for (; j < ptx.length(); j++) { char c = ptx.charAt(j); if (c == '{') depth++; else if (c == '}' && --depth == 0) break; }
                bodies.put(m.group(3), ptx.substring(open, Math.min(j + 1, ptx.length())));
            }
            Set<String> seen = new LinkedHashSet<>(); Deque<String> work = new ArrayDeque<>(List.of(entry));
            while (!work.isEmpty()) {
                String n = work.pop();
                if (!bodies.containsKey(n) || !seen.add(n)) continue;
                Matcher c = CALL.matcher(bodies.get(n)); while (c.find()) work.push(c.group(1));
            }
            StringBuilder body = new StringBuilder(); for (String n : seen) body.append(bodies.get(n));
            String b = body.toString();
            Matcher depot = Pattern.compile("__local_depot\\w*\\[(\\d+)\\]").matcher(b); int stack = 0; while (depot.find()) stack += Integer.parseInt(depot.group(1));
            return String.format(Locale.ROOT, "funcs %d, lines %d, calls %d, ld.global %d, ld/st.local %d/%d, stack %d B, f64 %d, cvt %d, branches %d",
                seen.size(), b.split("\n").length, count(b, "\\bcall"), count(b, "ld\\.global"), count(b, "ld\\.local"), count(b, "st\\.local"),
                stack, count(b, "\\.f64"), count(b, "\\bcvt\\."), count(b, "\\bbra"));
        }

        private static int count(String s, String regex) { Matcher m = Pattern.compile(regex).matcher(s); int c = 0; while (m.find()) c++; return c; }
    }
}
