package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BeardKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Measures JVM execution of the structure arithmetic transcription; native driver and GPU execution time are excluded. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class BeardKernelBenchmark {
    /** Mutable positive half-squared distance, preventing compile-time evaluation. */
    private double distance;
    /** Vanilla-shaped Gaussian float table, preallocated before measurements. */
    private float[] kernel;
    /** Mutable kernel and ground distances in blocks. */
    private int dx, dy, dz, relativeY;

    /** Initializes one interior kernel sample and all immutable input storage. */
    @Setup
    public void setup() {
        distance = 3.125;
        kernel = new float[24 * 24 * 24];
        for (int i = 0; i < kernel.length; i++) kernel[i] = (i % 71) * 0.015625f;
        dx = 3; dy = -2; dz = 5; relativeY = -3;
    }

    /** @return original vanilla fast-inverse-square-root arithmetic, consumed by JMH */
    @Benchmark
    public double cpuFastInverseRoot() {
        double half = 0.5 * distance;
        long bits = Double.doubleToRawLongBits(distance);
        double value = Double.longBitsToDouble(6910469410427058090L - (bits >> 1));
        return value * (1.5 - half * value * value);
    }

    /** @return migrated device helper evaluated on the JVM */
    @Benchmark
    public double javaFastInverseRoot() { return BeardKernel.fastInvSqrt(distance); }

    /** @return original manual emitter's beard-contribution arithmetic translated directly to JVM operators */
    @Benchmark
    public double cpuContribution() {
        int i = dx + 12, j = dy + 12, k = dz + 12;
        if (i < 0 || i >= 24 || j < 0 || j >= 24 || k < 0 || k >= 24) return 0.0;
        double h = (double) relativeY + 0.5;
        double n = ((double) dx * (double) dx + h * h + (double) dz * (double) dz) / 2.0;
        double half = 0.5 * n;
        double value = Double.longBitsToDouble(6910469410427058090L - (Double.doubleToRawLongBits(n) >> 1));
        double root = value * (1.5 - half * value * value);
        return (-h * root / 2.0) * (double) kernel[k * 576 + i * 24 + j];
    }

    /** @return migrated contribution helper on the JVM, consumed by JMH */
    @Benchmark
    public double javaContribution() { return BeardKernel.contribution(kernel, dx, dy, dz, relativeY); }
}
