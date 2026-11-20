package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceBatches;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

/** Production throughput comparison; records raw samples and never turns noisy timing into a correctness assertion. */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.compare.performance", matches = "true")
@Timeout(value = 8, unit = TimeUnit.MINUTES)
class GpuBackendPerformanceTest {
    /** @return scenario/precision matrix, optionally filtered by Gradle properties */
    static Stream<Arguments> cases() { return GpuComparisonSupport.cases(); }

    /**
     * Alternates AB/BA order, uses unseen but identical coordinates and separates requests, apply and kernel sums.
     * @param scenario deterministic fixture
     * @param precision selected precision
     * @throws Exception on a missing result, timeout or native failure
     */
    @ParameterizedTest(name = "{0}/{1}") @MethodSource("cases")
    void compareThroughput(String scenario, String precision) throws Exception {
        int side = Integer.getInteger("ga2.compare.side", 32), warmups = Integer.getInteger("ga2.compare.warmups", 5), rounds = Integer.getInteger("ga2.compare.rounds", 5);
        int orderOffset = Integer.getInteger("ga2.compare.orderOffset", 0) & 1;
        assertTrue(side >= 2 && side <= 64 && warmups >= 1 && warmups <= 20 && rounds >= 3 && rounds <= 20, "bounded side/warmups/rounds");
        try (var fixture = new GpuComparisonSupport(scenario)) {
            fixture.property("generatoraccelerator2.gpu.profile", "true");
            var device = GpuComparisonSupport.device(); var worlds = new GpuWorldgen[2]; var prepareNs = new long[2];
            var samples = new ArrayList<Map<String, Object>>();
            try {
                for (int b = 0; b < 2; b++) { long start = System.nanoTime(); worlds[b] = fixture.open(device, b == 0 ? "manual" : "javatogpu", precision); prepareNs[b] = System.nanoTime() - start; }
                // Small independent CPU checks are outside every measured interval.
                for (var world : worlds) fixture.noiseRound(world, -2, 2, true);
                for (int round = 0; round < warmups + rounds; round++) {
                    BitSet[] fallbackMasks = new BitSet[2];
                    for (int turn = 0; turn < 2; turn++) {
                    int b = (round + turn + orderOffset) & 1; var world = worlds[b];
                    var before = deviceTimes(world); long rc = GpuWorldgen.RECHECKED_CELLS.sum(), cc = GpuWorldgen.CERT_CELLS.sum();
                    long[] hostBefore = Arrays.stream(GpuWorldgen.HOST_NS).mapToLong(a -> a.sum()).toArray();
                    long start = System.nanoTime(); long[] wall;
                    int origin = 20_000 + round * 128;
                    if (scenario.equals("surface")) {
                        var results = GpuBuildBench.surfaceRound(fixture.setup, world, origin, origin, side);
                        assertEquals(side * side, results.size());
                        fallbackMasks[b] = new BitSet(results.size());
                        for (int i = 0; i < results.size(); i++) if (results.get(i).cpu()) fallbackMasks[b].set(i);
                        assertTrue(fallbackMasks[b].cardinality() < results.size(), "surface fixture must exercise GPU work");
                        if (fallbackMasks[0] != null && fallbackMasks[1] != null) assertEquals(fallbackMasks[0], fallbackMasks[1], "surface CPU fallback mask differs between backends at origin " + origin);
                        wall = new long[]{System.nanoTime() - start, 0};
                    } else wall = fixture.noiseRound(world, origin, side, false);
                    var after = deviceTimes(world); Map<String, Double> kernelUs = new TreeMap<>();
                    after.forEach((key, value) -> kernelUs.put(key, (value - before.getOrDefault(key, 0L)) / 1e3 / (side * side)));
                    long[] host = new long[hostBefore.length]; for (int i = 0; i < host.length; i++) host[i] = GpuWorldgen.HOST_NS[i].sum() - hostBefore[i];
                    if (round >= warmups) {
                        Map<String, Object> sample = new LinkedHashMap<>(); sample.put("backend", b == 0 ? "manual" : "javatogpu"); sample.put("round", round - warmups);
                        sample.put("first", turn == 0); sample.put("origin", origin); sample.put("chunks", side * side); sample.put("requestNs", wall[0]); sample.put("applyNs", wall[1]);
                        sample.put("kernelUsPerChunk", kernelUs); sample.put("hostNs", host); sample.put("recheckedCells", GpuWorldgen.RECHECKED_CELLS.sum() - rc); sample.put("certifiedCells", GpuWorldgen.CERT_CELLS.sum() - cc); samples.add(sample);
                        if (fallbackMasks[b] != null) { sample.put("surfaceFallbacks", fallbackMasks[b].cardinality()); sample.put("surfaceFallbackMask", fallbackMasks[b].toLongArray()); }
                    }
                    }
                }
                Map<String, Object> report = new LinkedHashMap<>(); report.put("scenario", scenario); report.put("precision", precision); report.put("device", device.describe());
                report.put("java", System.getProperty("java.version")); report.put("os", System.getProperty("os.name")); report.put("side", side); report.put("warmups", warmups); report.put("rounds", rounds);
                report.put("seed", fixture.setup.world.seed);
                report.put("prepareNs", prepareNs); report.put("queues", device.regionQueues.length); report.put("surfaceWallIncludesApplyAndWindow", scenario.equals("surface")); report.put("samples", samples);
                report.put("orderOffset", orderOffset);
                report.put("surfaceCpuFallbackWorkIncluded", false);
                GpuComparisonSupport.report("throughput-" + scenario + "-" + precision, report);
                double a = median(samples, "manual", "requestNs"), b = median(samples, "javatogpu", "requestNs");
                System.out.printf(Locale.ROOT, "[GpuCompare] %s/%s: manual %.1f, Java %.1f us/chunk; wall delta %+.1f%%%n", scenario, precision, a / 1e3 / side / side, b / 1e3 / side / side, (b / a - 1) * 100);
            } finally { for (var world : worlds) GpuComparisonSupport.close(device, world); GpuComparisonSupport.closeDevice(device); }
        }
    }

    /** @param world active world @return cumulative device durations, normalized to shared stage names */
    private static Map<String, Long> deviceTimes(GpuWorldgen world) {
        Map<String, Long> out = new TreeMap<>(); world.deviceNanos.forEach((key, value) -> out.merge(key.replace("JavaToGpu", ""), value.sum(), Long::sum));
        String[] surface = {"surface.unpack", "surface.build", "surface.pack", "surface.heights"};
        for (int i = 0; i < surface.length; i++) out.put(surface[i], SurfaceBatches.DEVICE_NANOS[i].sum()); return out;
    }

    /** @param samples raw rounds @param backend selected backend @param key numeric metric @return middle sorted sample */
    private static double median(List<Map<String, Object>> samples, String backend, String key) {
        double[] values = samples.stream().filter(s -> backend.equals(s.get("backend"))).mapToDouble(s -> ((Number) s.get(key)).doubleValue()).sorted().toArray(); return values[values.length / 2];
    }
}
