package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Kernel;

/** Java source of the arithmetic patterns that GA2 validates before enabling GPU world generation. */
public final class ArithmeticKernel {
    /** Prevents instantiation; all device functions are static. */
    private ArithmeticKernel() {}

    /**
     * Computes {@code a + t * (b - a)} with Java's operation order and binary32 rounding.
     * @param t interpolation factor, dimensionless
     * @param a first value
     * @param b second value
     * @return interpolated value, without an implicit fused multiply-add
     */
    @DeviceFunction
    static float lerp(float t, float a, float b) {
        return a + t * (b - a);
    }

    /**
     * Computes {@code a + t * (b - a)} with Java's operation order and binary64 rounding.
     * @param t interpolation factor, dimensionless
     * @param a first value
     * @param b second value
     * @return interpolated value, without an implicit fused multiply-add
     */
    @DeviceFunction
    static double lerp(double t, double a, double b) {
        return a + t * (b - a);
    }

    /**
     * Writes the original self-test's float/double lerp, spline tail, division, conversion and noise smoothstep patterns.
     * Each work-item reads four input values and writes four outputs of each precision.
     * @param f binary32 inputs, at least {@code 4 * n} elements
     * @param d binary64 inputs, at least {@code 4 * n} elements
     * @param of binary32 results, at least {@code 4 * n} elements
     * @param od binary64 results, at least {@code 4 * n} elements
     * @param n number of patterns; padded work-items return before touching memory
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void arithmetic(float[] f, double[] d, float[] of, double[] od, int n) {
        int i = Gpu.getGlobalId(0);
        if (i >= n) {
            return;
        }
        float t = f[4 * i];
        float a = f[4 * i + 1];
        float b = f[4 * i + 2];
        float e = f[4 * i + 3];
        of[4 * i] = lerp(t, a, b);
        of[4 * i + 1] = lerp(t, a, b) + t * (1.0f - t) * lerp(t, e, b);
        of[4 * i + 2] = (float) ((double) a / (double) b);
        of[4 * i + 3] = (float) d[4 * i];
        double x = d[4 * i];
        double y = d[4 * i + 1];
        double z = d[4 * i + 2];
        double w = d[4 * i + 3];
        od[4 * i] = lerp(x, y, z);
        od[4 * i + 1] = x * y + z;
        od[4 * i + 2] = x * y * z * (x * (x * 6.0 - 15.0) + 10.0);
        od[4 * i + 3] = y / w;
    }
}
