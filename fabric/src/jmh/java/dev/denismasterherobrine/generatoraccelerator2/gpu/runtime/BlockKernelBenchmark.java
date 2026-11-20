package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.RngKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares original block/vein interpolation and Xoroshiro arithmetic with their Java device helpers; excludes GPU throughput. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class BlockKernelBenchmark {
    /** Corner values and mutable fractions, outside the measurement allocation path. */
    private double[] corners;
    /** Fractions inside a density cell, in [0,1). */
    private double x, y, z;
    /** Separate mutable RNG states for original and migrated arithmetic. */
    private long[] originalState, migratedState;

    /** Initializes producer corners and identical nonzero RNG states. */
    @Setup
    public void setup() {
        corners = new double[]{0.1, -0.7, 0.3, -0.9, 1.1, 0.6, -0.2, 0.4}; x = 0.25; y = 0.625; z = 0.75;
        originalState = new long[]{1234567, -7654321}; migratedState = originalState.clone();
    }

    /**
     * Computes the original noncontracted scalar lerp.
     * @param t interpolation fraction
     * @param a lower value
     * @param b upper value
     * @return a+t*(b-a)
     */
    private static double lerp(double t, double a, double b) { return a + t * (b - a); }

    /** @return original X/Y/Z block interpolation, consumed by JMH */
    @Benchmark
    public double originalBlock() {
        return lerp(z, lerp(y, lerp(x, corners[0], corners[4]), lerp(x, corners[1], corners[5])),
            lerp(y, lerp(x, corners[2], corners[6]), lerp(x, corners[3], corners[7])));
    }

    /** @return migrated X/Y/Z block interpolation, consumed by JMH */
    @Benchmark
    public double javaBlock() { return BlockKernel.interpolate(corners, 0, 4, 2, x, y, z, 0); }

    /** @return original Y/X/Z vein interpolation, consumed by JMH */
    @Benchmark
    public double originalVein() {
        return lerp(z, lerp(x, lerp(y, corners[0], corners[1]), lerp(y, corners[4], corners[5])),
            lerp(x, lerp(y, corners[2], corners[3]), lerp(y, corners[6], corners[7])));
    }

    /** @return migrated Y/X/Z vein interpolation, consumed by JMH */
    @Benchmark
    public double javaVein() { return BlockKernel.interpolate(corners, 0, 4, 2, x, y, z, 1); }

    /** @return original Xoroshiro128++ draw with wrapped arithmetic, consumed by JMH */
    @Benchmark
    public long originalRng() {
        long low = originalState[0], high = originalState[1];
        long result = Long.rotateLeft(low + high, 17) + low;
        high ^= low;
        originalState[0] = Long.rotateLeft(low, 49) ^ high ^ (high << 21);
        originalState[1] = Long.rotateLeft(high, 28);
        return result;
    }

    /** @return migrated Xoroshiro128++ draw, consumed by JMH */
    @Benchmark
    public long javaRng() { return RngKernel.next(migratedState); }

    /** @return original unsigned multiply/rejection bounded draw, consumed by JMH */
    @Benchmark
    public int originalBoundedRng() {
        long product = Integer.toUnsignedLong((int) originalRng()) * 10L;
        long low = product & 0xffffffffL;
        if (low < 10L) {
            long threshold = Integer.toUnsignedLong(-10) % 10L;
            while (low < threshold) { product = Integer.toUnsignedLong((int) originalRng()) * 10L; low = product & 0xffffffffL; }
        }
        return (int) (product >>> 32);
    }

    /** @return migrated bounded draw used by aquifer centre generation, consumed by JMH */
    @Benchmark
    public int javaBoundedRng() { return RngKernel.nextInt(migratedState, 10); }
}
