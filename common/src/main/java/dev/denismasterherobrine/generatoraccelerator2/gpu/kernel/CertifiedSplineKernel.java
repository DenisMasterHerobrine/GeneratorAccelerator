package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Struct;

/** Pure cubic segment arithmetic with slope, rounding and propagated-child bounds. */
public final class CertifiedSplineKernel {
    /** Prevents construction. */
    private CertifiedSplineKernel() {}

    /** Value-semantic GPU segment result; fields are floats in density/coordinate units. */
    @Struct
    public static final class Segment {
        /** Segment value at the queried coordinate. */
        public float value;
        /** Bound on absolute slope, including child errors. */
        public float slope;
        /** Bound on one floating-point evaluation's roundings. */
        public float rounding;
        /** Propagated endpoint-child error. */
        public float children;
        /** Creates a zero host-side value, as required by the JavaToGpu struct ABI. */
        public Segment() {}
        /**
     * @param value segment value
     * @param slope slope bound
     * @param rounding rounding allowance
     * @param children propagated child error
     */
        public Segment(float value, float slope, float rounding, float children) {
            this.value = value; this.slope = slope; this.rounding = rounding; this.children = children;
        }
    }

    /**
     * @param records interleaved location/derivative floats
     * @param base first location
     * @param n knot count
     * @param f coordinate
     * @return vanilla binary-search interval, -1 through n-1
     */
    @DeviceFunction
    public static int find(float[] records, int base, int n, float f) {
        int first = 0, length = n;
        while (length > 0) {
            int half = length / 2, at = first + half;
            if (f < records[base + at * 2]) length = half;
            else { first = at + 1; length -= half + 1; }
        }
        return first - 1;
    }

    /**
     * @param f coordinate
     * @param location endpoint position
     * @param derivative endpoint slope
     * @param child certified endpoint value
     * @return linear extension and its slope/rounding/child bounds
     */
    @DeviceFunction
    public static Segment end(float f, float location, float derivative, long child) {
        if (derivative == 0.0f) return new Segment(hi(child), 0.0f, 0.0f, lo(child));
        float dd = f - location, m = derivative * dd, v = hi(child) + m;
        return new Segment(v, Math.abs(derivative), rnd(dd) * Math.abs(derivative) + rnd(m) + rnd(v), lo(child));
    }

    /**
     * Computes the original cubic segment and its rounding/slope bounds without reassociation.
     * @param f coordinate
     * @param f1 lower knot
     * @param f2 upper knot
     * @param f4 first derivative
     * @param f5 second derivative
     * @param a certified first child
     * @param b certified second child
     * @return segment value and its three bounds, with Lt bounding the derivative in normalized interval coordinates
     */
    @DeviceFunction
    public static Segment interval(float f, float f1, float f2, float f4, float f5, long a, long b) {
        float q1 = f - f1, q2 = f2 - f1, f3 = (float) ((double) q1 / (double) q2);
        float f6 = hi(a), f7 = hi(b), e6 = lo(a), e7 = lo(b), df = f7 - f6;
        float a8 = f4 * q2, f8 = a8 - df, a9 = -f5 * q2, f9 = a9 + df;
        float m1 = f3 * df, l1 = f6 + m1, d98 = f9 - f8, m2 = f3 * d98, il = f8 + m2;
        float omf = 1.0f - f3, g = f3 * omf, h = g * il, out = l1 + h;
        float lt = Math.abs(df) + Math.max(Math.abs(f8), Math.abs(f9)) + 0.25f * Math.abs(d98);
        float e3 = rnd(q1) / q2 + Math.abs(f3) * rnd(q2) / q2 + rnd(f3);
        float slope = (lt + 2.5f * (e6 + e7)) / q2;
        float rounding = 1.25f * rnd(df) + rnd(m1) + rnd(l1) + 0.25f * (rnd(a8) + rnd(f8) + rnd(a9) + rnd(f9) + rnd(d98) + rnd(m2) + rnd(il))
            + Math.abs(il) * (rnd(omf) + rnd(g)) + rnd(h) + rnd(out) + lt * e3;
        return new Segment(out, slope, rounding, 1.25f * (e6 + e7));
    }
}
