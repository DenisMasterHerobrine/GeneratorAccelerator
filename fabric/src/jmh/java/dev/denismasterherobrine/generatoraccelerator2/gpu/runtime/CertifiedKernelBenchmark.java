package dev.denismasterherobrine.generatoraccelerator2.gpu.runtime;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedNoiseKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedSplineKernel;
import dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedBlockKernel;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Compares original certified scalar formulas with Java device helpers on the JVM; excludes GPU throughput. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
public class CertifiedKernelBenchmark {
    /** Fraction and input error in lattice units. */
    private float fraction, error;
    /** Split input coordinate and float constant multiplier. */
    private long coordinate;
    /** Multiplication constant. */
    private float multiplier;
    /** Eight corners and bounds, initialized before measurement. */
    private float[] blockCorners, blockErrors, rounding;
    /** Preallocated geometry/uncertainty scratch, with sx=4 and sz=2. */
    private int[] layout;

    /** Initializes mutable inputs outside the measured path. */
    @Setup
    public void setup() {
        fraction = 0.375f; error = 1e-7f; coordinate = ffInt(29999999); multiplier = 0.1f;
        blockCorners = new float[]{-0.3f, 0.2f, -0.2f, 0.4f, -0.1f, 0.5f, 0.1f, 0.6f}; blockErrors = new float[8];
        java.util.Arrays.fill(blockErrors, error); rounding = new float[1]; layout = new int[17]; layout[13] = 8; layout[14] = 4; layout[15] = 2;
    }

    /** @return original smoothstep value/error bits, consumed by JMH */
    @Benchmark
    public long originalSmooth() {
        float d = fraction, d2 = d * d, d3 = d2 * d, a = d * 6.0f, b = a - 15.0f, c = d * b, q = c + 10.0f, v = d3 * q;
        float ad = Math.abs(d), ad3 = Math.abs(d3), aq = Math.abs(q);
        float e = 1.875f * error + (rnd(a) + rnd(b)) * ad3 * ad + (rnd(c) + rnd(q)) * ad3 + rnd(d2) * ad * aq + rnd(d3) * aq + rnd(v);
        return pair(v, e);
    }

    /** @return migrated smoothstep value/error bits, consumed by JMH */
    @Benchmark
    public long javaSmooth() { return CertifiedNoiseKernel.smooth(fraction, error); }

    /** @return original float-float multiply with explicit FMA, consumed by JMH */
    @Benchmark
    public long originalFloatFloatMultiply() {
        float a = hi(coordinate), b = lo(coordinate), p = a * multiplier, r = Math.fma(a, multiplier, -p) + b * multiplier;
        float s = p + r; return pair(s, r - (s - p));
    }

    /** @return migrated compensated multiply, consumed by JMH */
    @Benchmark
    public long javaFloatFloatMultiply() { return ffMultiply(coordinate, multiplier); }

    /** @return original cubic segment's value/slope/rounding/child sum, consumed by JMH */
    @Benchmark
    public float originalSpline() {
        float q1 = fraction + 0.5f, q2 = 1.25f, f3 = (float) ((double) q1 / (double) q2);
        float f6 = -0.25f, f7 = 1.0f, df = f7 - f6, a8 = 0.0f * q2, f8 = a8 - df, a9 = -0.5f * q2, f9 = a9 + df;
        float m1 = f3 * df, l1 = f6 + m1, d98 = f9 - f8, m2 = f3 * d98, il = f8 + m2;
        float omf = 1.0f - f3, g = f3 * omf, h = g * il, out = l1 + h;
        float lt = Math.abs(df) + Math.max(Math.abs(f8), Math.abs(f9)) + 0.25f * Math.abs(d98);
        float e3 = rnd(q1) / q2 + Math.abs(f3) * rnd(q2) / q2 + rnd(f3), slope = (lt + 2.5f * (error + error)) / q2;
        float rounding = 1.25f * rnd(df) + rnd(m1) + rnd(l1) + 0.25f * (rnd(a8) + rnd(f8) + rnd(a9) + rnd(f9) + rnd(d98) + rnd(m2) + rnd(il))
            + Math.abs(il) * (rnd(omf) + rnd(g)) + rnd(h) + rnd(out) + lt * e3;
        return ((out + slope) + rounding) + 1.25f * (error + error);
    }

    /** @return migrated cubic segment's equivalent sum, consumed by JMH; GC profiler checks scalar replacement */
    @Benchmark
    public float javaSpline() {
        var result = CertifiedSplineKernel.interval(fraction, -0.5f, 0.75f, 0, 0.5f, pair(-0.25f, error), pair(1.0f, error));
        return ((result.value + result.slope) + result.rounding) + result.children;
    }

    /** @param t weight @param a first corner @param b second corner @return original lerpr result, accumulating the original rounding sum */
    private float originalLerp(float t, float a, float b) {
        float d = b - a, m = t * d, out = a + m; rounding[0] += rnd(d) * Math.abs(t) + rnd(m) + rnd(out); return out;
    }

    /** @return original certified BLOCK interpolation including the corner error/mask scan and rounding sum */
    @Benchmark
    public long originalBlockInterpolation() {
        int p = layout[12], sx = layout[14], sz = layout[15];
        float x = fraction, y = 0.625f, z = 0.25f; rounding[0] = 0;
        float a = originalLerp(x, blockCorners[p], blockCorners[p + sx]), b = originalLerp(x, blockCorners[p + 1], blockCorners[p + sx + 1]);
        float c = originalLerp(x, blockCorners[p + sz], blockCorners[p + sx + sz]), d = originalLerp(x, blockCorners[p + sz + 1], blockCorners[p + sx + sz + 1]);
        float low = originalLerp(y, a, b), high = originalLerp(y, c, d), out = originalLerp(z, low, high);
        float min = Math.min(Math.min(Math.min(blockErrors[p], blockErrors[p + sx]), Math.min(blockErrors[p + 1], blockErrors[p + sx + 1])),
            Math.min(Math.min(blockErrors[p + sz], blockErrors[p + sx + sz]), Math.min(blockErrors[p + sz + 1], blockErrors[p + sx + sz + 1]))), bound;
        if (min < 0.0f) {
            layout[5] |= 512 | (int) -min;
            bound = Math.max(Math.max(Math.max(blockErrors[p], blockErrors[p + sx]), Math.max(blockErrors[p + 1], blockErrors[p + sx + 1])),
                Math.max(Math.max(blockErrors[p + sz], blockErrors[p + sx + sz]), Math.max(blockErrors[p + sz + 1], blockErrors[p + sx + sz + 1])));
        } else bound = CertifiedBlockKernel.lerp(z,
            CertifiedBlockKernel.lerp(y, CertifiedBlockKernel.lerp(x, blockErrors[p], blockErrors[p + sx]), CertifiedBlockKernel.lerp(x, blockErrors[p + 1], blockErrors[p + sx + 1])),
            CertifiedBlockKernel.lerp(y, CertifiedBlockKernel.lerp(x, blockErrors[p + sz], blockErrors[p + sx + sz]), CertifiedBlockKernel.lerp(x, blockErrors[p + sz + 1], blockErrors[p + sx + sz + 1])));
        return pair(out, bound + rounding[0]);
    }

    /** @return migrated interpolation over the same preallocated inputs; excludes GPU throughput */
    @Benchmark
    public long javaBlockInterpolation() { return CertifiedBlockKernel.interpolate(blockCorners, blockErrors, layout, 0, fraction, 0.625f, 0.25f, 0); }
}
