package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.NoiseKernel;
import dev.denismasterherobrine.generatoraccelerator2.noise.FusedNoise;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares the old JVM Perlin oracle and the Java device-library transcription; does not measure GPU time. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class NoiseKernelBenchmark {
    /** Expanded CPU permutation, 512 integers. */
    private int[] expanded;
    /** The same permutation in the packed GPU byte format. */
    private byte[] packed;
    /** Fixed sample coordinate loaded from mutable benchmark state. */
    private double x, y, z;
    /** Interior cubic spline coordinate, mutable state to prevent constant folding of the whole benchmark. */
    private float splineX;
    /** Vertical quantization size and maximum displacement used by the BlendedNoise octave kernel. */
    private double yScale, yMax;

    /** Initializes identical permutations and a noninteger sample point outside the lattice origin. */
    @Setup
    public void setup() {
        expanded = new int[512];
        packed = new byte[512];
        for (int i = 0; i < 512; i++) {
            expanded[i] = (i * 73 + 23) & 255;
            packed[i] = (byte) expanded[i];
        }
        x = -12.125; y = 2.75; z = 4.3125;
        splineX = 0.125f;
        yScale = 0.125; yMax = 0.375;
    }

    /** @return original CPU kernel output, consumed by JMH */
    @Benchmark
    public double cpuOracle() {
        return FusedNoise.noise(expanded, 13.25, 7.75, 2.5, x, y, z);
    }

    /** @return Java device-function output on the JVM, consumed by JMH */
    @Benchmark
    public double javaDeviceLibrary() {
        return NoiseKernel.improved(packed, 0, 13.25, 7.75, 2.5, x, y, z);
    }

    /** @return existing CPU quantized-Y octave output, consumed by JMH */
    @Benchmark
    public double cpuQuantizedYOracle() {
        return FusedNoise.noiseY(expanded, 13.25, 7.75, 2.5, x, y, z, yScale, yMax);
    }

    /** @return migrated quantized-Y octave on the JVM; does not measure GPU throughput */
    @Benchmark
    public double javaQuantizedYLibrary() {
        return NoiseKernel.improvedY(packed, 0, 13.25, 7.75, 2.5, x, y, z, yScale, yMax);
    }

    /** @return original vanilla cubic interval arithmetic from the DFC oracle, evaluated on the JVM */
    @Benchmark
    public float cpuSplineOracle() {
        float x0 = -0.5f, x1 = 0.75f, v0 = -0.25f, v1 = 1.0f, d0 = 0.0f, d1 = 0.5f;
        float t = (splineX - x0) / (x1 - x0);
        float a = d0 * (x1 - x0) - (v1 - v0);
        float b = -d1 * (x1 - x0) + (v1 - v0);
        return (v0 + t * (v1 - v0)) + t * (1.0f - t) * (a + t * (b - a));
    }

    /** @return migrated cubic interval helper evaluated on the JVM; GPU throughput is measured separately */
    @Benchmark
    public float javaSplineInterval() {
        return NoiseKernel.splineInterval(splineX, -0.5f, 0.75f, -0.25f, 1.0f, 0.0f, 0.5f);
    }
}
