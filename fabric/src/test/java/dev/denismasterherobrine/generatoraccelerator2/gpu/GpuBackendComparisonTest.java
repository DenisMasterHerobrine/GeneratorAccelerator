package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.runtime.GpuWorldgen;
import dev.denismasterherobrine.generatoraccelerator2.gpu.surface.SurfaceBatches;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

/** Every benchmark scenario must independently preserve CPU chunks before its timing is interpreted. */
@EnabledIfSystemProperty(named = "ga2.gpu", matches = "true")
@Timeout(value = 5, unit = TimeUnit.MINUTES)
class GpuBackendComparisonTest {
    /** @return the same matrix used by the performance harness */
    static Stream<Arguments> cases() { return GpuComparisonSupport.cases(); }

    /**
     * Checks both backends against CPU and checks complete surface outputs directly against each other.
     * @param scenario selected fixture
     * @param precision full FP64 or certified/recheck pipeline
     * @throws Exception on native failure or mismatch
     */
    @ParameterizedTest(name = "{0}/{1}") @MethodSource("cases")
    void scenario_preservesCpuAndManualOutputs(String scenario, String precision) throws Exception {
        try (var fixture = new GpuComparisonSupport(scenario)) {
            var device = GpuComparisonSupport.device();
            List<SurfaceBatches.Result> manual = null;
            try {
                for (String backend : List.of("manual", "javatogpu")) {
                    GpuWorldgen world = null;
                    try {
                        world = fixture.open(device, backend, precision);
                        fixture.noiseRound(world, -2, 2, true);
                        fixture.noiseRound(world, 1_874_990, 1, true);
                        if (scenario.equals("surface")) {
                            var surface = GpuBuildBench.surfaceRound(fixture.setup, world, 41, -39, 2);
                            assertEquals(4, surface.size(), "every requested surface chunk must be returned");
                            for (var result : surface) assertFalse(result.cpu(), "surface fixture fell back to CPU");
                            if (manual == null) manual = surface;
                            else for (int i = 0; i < surface.size(); i++) assertSurface(manual.get(i), surface.get(i));
                        }
                    } finally { GpuComparisonSupport.close(device, world); }
                }
            } finally { GpuComparisonSupport.closeDevice(device); }
        }
    }

    /** @param expected manual result @param actual Java result */
    private static void assertSurface(SurfaceBatches.Result expected, SurfaceBatches.Result actual) {
        assertTrue(Arrays.deepEquals(expected.palettes(), actual.palettes()), "surface palettes");
        assertTrue(Arrays.deepEquals(expected.counts(), actual.counts()), "surface counts");
        assertTrue(Arrays.deepEquals(expected.storage(), actual.storage()), "surface storage");
        assertTrue(Arrays.deepEquals(expected.marks(), actual.marks()), "surface marks");
        assertArrayEquals(expected.bits(), actual.bits()); assertArrayEquals(expected.heights(), actual.heights());
    }
}
