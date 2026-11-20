package dev.denismasterherobrine.generatoraccelerator2.gpu;

import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Selection errors must fail visibly instead of producing a misleading empty green performance run. */
class GpuComparisonConfigurationTest {
    /** Scenarios are a stable complete cross product, and comma selectors do not silently duplicate measurements. */
    @Test void cases_validateSelectorsAndCrossProduct() {
        String scenario = System.getProperty("ga2.compare.scenario"), precision = System.getProperty("ga2.compare.precision");
        try {
            System.setProperty("ga2.compare.scenario", "all"); System.setProperty("ga2.compare.precision", "all");
            assertEquals(12, GpuComparisonSupport.cases().count());
            System.setProperty("ga2.compare.scenario", "surface,vanilla,surface"); System.setProperty("ga2.compare.precision", "fp64");
            var selected = GpuComparisonSupport.cases().map(a -> Arrays.asList(a.get())).toList();
            assertEquals(List.of(List.of("surface", "fp64"), List.of("vanilla", "fp64")), selected);
            System.setProperty("ga2.compare.scenario", "typo"); assertThrows(IllegalArgumentException.class, GpuComparisonSupport::cases);
            System.setProperty("ga2.compare.scenario", "vanilla"); System.setProperty("ga2.compare.precision", "typo");
            assertThrows(IllegalArgumentException.class, GpuComparisonSupport::cases);
        } finally {
            restore("ga2.compare.scenario", scenario); restore("ga2.compare.precision", precision);
        }
    }

    /** @param key scoped property @param value original value, null if absent */
    private static void restore(String key, String value) { if (value == null) System.clearProperty(key); else System.setProperty(key, value); }
}
