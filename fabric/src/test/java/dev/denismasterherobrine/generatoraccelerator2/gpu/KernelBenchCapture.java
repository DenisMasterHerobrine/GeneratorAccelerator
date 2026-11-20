package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;

import dev.denismasterherobrine.generatoraccelerator2.gpu.cl.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Captures the first launch of every kernel of one production noise round, for both backends, into
 * {@code ga2.bench.dir/<scenario>-<precision>/<backend>/<kernel>}. Replay them with {@link KernelBenchReplay}.
 * Sources are built without GA2's binary cache so the snapshot holds the exact program text.
 */
@Tag("gpu-performance")
@EnabledIfSystemProperty(named = "ga2.bench.capture", matches = "true")
@Timeout(value = 10, unit = TimeUnit.MINUTES)
class KernelBenchCapture {
    @Test
    void capture() throws Exception {
        String scenario = System.getProperty("ga2.compare.scenario", "vanilla"), precision = System.getProperty("ga2.compare.precision", "fp64");
        int side = Integer.getInteger("ga2.bench.side", 8);
        Path root = Path.of(System.getProperty("ga2.bench.dir", "build/migration/bench")).toAbsolutePath().resolve(scenario + "-" + precision);
        try (var fixture = new GpuComparisonSupport(scenario)) {
            fixture.property("generatoraccelerator2.gpu.buildProcesses", "false");
            fixture.property("generatoraccelerator2.gpu.noBinaryCache", "true");
            var loaded = ClLoader.load(Path.of("build", "gpu-lib").toAbsolutePath());
            var capture = new KernelCapture(loaded.api());
            var info = loaded.api().devices(false).stream().filter(ClDeviceInfo::hasFp64).findFirst().orElseThrow();
            var device = GpuRuntime.open(new ClLoader.Loaded(capture.proxy(), loaded.description()), info);
            try {
                for (String backend : new String[]{"manual", "javatogpu"}) {
                    GpuWorldgen world = fixture.open(device, backend, precision);
                    try {
                        fixture.noiseRound(world, 20_000, side, false);
                        capture.arm(root.resolve(backend));
                        fixture.noiseRound(world, 30_000, side, true);
                        capture.arm(null);
                        System.out.println("[KernelBench] captured " + backend + ": " + capture.captured() + "; " + capture.stats());
                        assertFalse(capture.captured().isEmpty(), "no kernel launches were captured for " + backend);
                    } finally { GpuComparisonSupport.close(device, world); }
                }
            } finally { GpuComparisonSupport.closeDevice(device); }
        }
        System.out.println("[KernelBench] snapshots in " + root);
    }
}
