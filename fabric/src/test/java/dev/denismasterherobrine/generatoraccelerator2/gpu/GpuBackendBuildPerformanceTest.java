package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.*;
import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

/** Separates repeated binary-cache preparation from serial source builds without modifying production code. */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.compare.performance", matches = "true")
@Timeout(value = 10, unit = TimeUnit.MINUTES)
class GpuBackendBuildPerformanceTest {
    /** Distinct source keys for driver-build observations; numerical semantics do not change. */
    private static final AtomicLong NONCE = new AtomicLong(System.nanoTime());

    /** @return default vanilla/surface matrix, or explicitly requested scenarios */
    static Stream<Arguments> cases() {
        return GpuComparisonSupport.cases().filter(a -> System.getProperty("ga2.compare.scenario") != null
            || List.of("vanilla", "surface").contains(a.get()[0]));
    }

    /**
     * Warms each backend once, alternates repeated preparations and observes fresh-source driver work separately.
     * @param scenario fixture name
     * @param precision selected precision
     * @throws Exception on preparation or native failure
     */
    @ParameterizedTest(name = "{0}/{1}") @MethodSource("cases")
    void comparePreparation(String scenario, String precision) throws Exception {
        int warm = Integer.getInteger("ga2.compare.buildRounds", 5), cold = Integer.getInteger("ga2.compare.sourceRounds", 1);
        assertTrue(warm >= 3 && warm <= 10 && cold >= 1 && cold <= 3, "bounded build rounds");
        try (var fixture = new GpuComparisonSupport(scenario)) {
            fixture.property("generatoraccelerator2.gpu.buildProcesses", "false");
            var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath()); var observer = new Builds(loaded.api());
            var info = loaded.api().devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
            var device = GpuRuntime.open(new ClLoader.Loaded(observer.proxy(), loaded.description()), info);
            List<Map<String, Object>> rows = new ArrayList<>();
            try {
                for (String backend : List.of("manual", "javatogpu")) {
                    fixture.property("generatoraccelerator2.gpu.dumpSource", Path.of(System.getProperty("ga2.compare.output", "build/migration/comparison"), "sources", scenario + "-" + precision + "-" + backend).toString());
                    var world = fixture.open(device, backend, precision); GpuComparisonSupport.close(device, world);
                }
                fixture.property("generatoraccelerator2.gpu.dumpSource", null);
                for (String mode : List.of("binaryWarm", "sourceSerial")) for (int round = 0; round < (mode.equals("binaryWarm") ? warm : cold); round++) for (int turn = 0; turn < 2; turn++) {
                    String backend = ((round + turn) & 1) == 0 ? "manual" : "javatogpu";
                    fixture.property("generatoraccelerator2.gpu.noBinaryCache", Boolean.toString(mode.equals("sourceSerial")));
                    observer.reset(mode.equals("sourceSerial")); GpuWorldgen world = null;
                    try {
                        long start = System.nanoTime(); world = fixture.open(device, backend, precision); long elapsed = System.nanoTime() - start;
                        var row = observer.snapshot(); row.put("backend", backend); row.put("mode", mode); row.put("round", round); row.put("prepareNs", elapsed);
                        if (mode.equals("sourceSerial")) { assertTrue(observer.sourceCalls > 0); assertEquals(0, observer.binaryCalls); }
                        else { assertEquals(0, observer.sourceCalls, "warm run unexpectedly compiled source"); assertTrue(observer.binaryCalls > 0); }
                        rows.add(row);
                        System.out.printf(Locale.ROOT, "[GpuBuildCompare] %s/%s %s %s: %.1f ms (driver %.1f ms, %d sources, %d binaries, %d table bytes)%n",
                            scenario, precision, mode, backend, elapsed / 1e6, observer.driverNs / 1e6, observer.sourceCalls, observer.binaryCalls, observer.tableBytes);
                    } finally { GpuComparisonSupport.close(device, world); }
                }
                var report = new LinkedHashMap<String, Object>(); report.put("scenario", scenario); report.put("precision", precision); report.put("device", device.describe());
                report.put("buildProcesses", false); report.put("sourceBuildPolicy", "GA2 cache bypassed; each source has a new nonce. Driver-internal caches and OS caches are not cleared."); report.put("samples", rows);
                report.put("seed", fixture.setup.world.seed);
                GpuComparisonSupport.report("prepare-" + scenario + "-" + precision, report);
            } finally { GpuComparisonSupport.closeDevice(device); }
        }
    }

    /** Observes only preparation; reflection is absent from every throughput measurement. */
    private static final class Builds implements InvocationHandler {
        /** Real native binding, owned by the test device. */
        private final ClApi delegate;
        /** Whether to make every source distinct during this observation. */
        private boolean distinct;
        /** Driver call counts and total preparation nanoseconds. */
        private long sourceCalls, binaryCalls, driverNs;
        /** Initialized read-only buffer bytes/calls and emitted source character count. */
        private long tableBytes, tableCalls, sourceChars;
        /** @param delegate native binding */
        Builds(ClApi delegate) { this.delegate = delegate; }
        /** @return ClApi observer, used only during preparation */
        ClApi proxy() { return (ClApi) Proxy.newProxyInstance(ClApi.class.getClassLoader(), new Class<?>[]{ClApi.class}, this); }
        /** @param distinct require a fresh source key */
        void reset(boolean distinct) { this.distinct = distinct; sourceCalls = binaryCalls = driverNs = tableBytes = tableCalls = sourceChars = 0; }
        /** @return primitive preparation counters */
        Map<String, Object> snapshot() {
            var row = new LinkedHashMap<String, Object>(); row.put("sourceBuilds", sourceCalls); row.put("binaryLoads", binaryCalls); row.put("driverNs", driverNs);
            row.put("tableBytes", tableBytes); row.put("tableUploads", tableCalls); row.put("sourceChars", sourceChars); return row;
        }
        /** @param proxy observed binding @param method native operation @param args native arguments @return native result @throws Throwable native cause */
        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            boolean build = method.getName().equals("buildProgram"), binary = method.getName().equals("buildProgramFromBinary");
            if (build) { sourceCalls++; sourceChars += ((String) args[2]).length(); if (distinct) { args = args.clone(); args[2] += "\n#define GA2_COMPARISON_NONCE " + NONCE.incrementAndGet() + "\n"; } }
            if (binary) binaryCalls++;
            if (method.getName().equals("createBuffer") && args[2] instanceof ByteBuffer data && (((Long) args[1]) & ClApi.MEM_READ_ONLY) != 0) { tableBytes += data.remaining(); tableCalls++; }
            long start = System.nanoTime();
            try { return method.invoke(delegate, args); }
            catch (InvocationTargetException failure) { throw failure.getCause(); }
            finally { if (build || binary) driverNs += System.nanoTime() - start; }
        }
    }
}
