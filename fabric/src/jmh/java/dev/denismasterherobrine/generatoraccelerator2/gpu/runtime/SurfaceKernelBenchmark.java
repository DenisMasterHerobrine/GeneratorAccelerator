package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.SurfaceBuildKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Measures migrated rounding and biome-zoom hash arithmetic against the original formulas; excludes GPU throughput. */
@BenchmarkMode(Mode.AverageTime) @OutputTimeUnit(TimeUnit.NANOSECONDS) @State(Scope.Thread)
@Warmup(iterations = 5, time = 1) @Measurement(iterations = 5, time = 1) @Fork(1)
public class SurfaceKernelBenchmark {
    /** Nonconstant runtime rounding input, in block offset units. */
    private double value;
    /** Runtime zoom hash state and positional salt. */
    private long hash, salt;
    /** Seeds runtime operands before measurement. */
    @Setup public void setup() { value = -13.500000000000002; hash = -3132171273217L; salt = 29000001L; }
    /** @return JDK baseline round */
    @Benchmark public long originalRound() { return Math.round(value); }
    /** @return migrated round used by clay and compat bands */
    @Benchmark public long javaRound() { return SurfaceBuildKernel.round(value); }
    /** @return original wrapping LCG and fiddle formula */
    @Benchmark public double originalZoomHash() {
        long h = hash * (hash * 6364136223846793005L + 1442695040888963407L) + salt;
        return ((double) ((h >> 24) & 1023L) / 1024.0 - 0.5) * 0.9;
    }
    /** @return migrated zoom hash with the same runtime operands */
    @Benchmark public double javaZoomHash() { return SurfaceBuildKernel.fiddle(SurfaceBuildKernel.lcg(hash, salt)); }
}
