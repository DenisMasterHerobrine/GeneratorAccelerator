package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Private;

/** Certified DFC arithmetic, branch classification and lifted primitive operations. */
public final class CertifiedDfcKernel {
    /** Prevents construction. */
    private CertifiedDfcKernel() {}

    /**
     * @param a input pair
     * @param k rounded constant
     * @param ek upward constant error
     * @param mul one to multiply, zero to add
     * @return folded NoiseChunk operation and error
     */
    @DeviceFunction
    public static long constant(long a, float k, float ek, int mul) {
        float x = hi(a), ex = lo(a);
        if (mul != 0) { float v = x * k; return pair(v, ex * Math.abs(k) + Math.abs(x) * ek + ex * ek + rnd(v)); }
        float v = x + k; return pair(v, ex + ek + rnd(v));
    }

    /**
     * @param a first pair
     * @param b second pair
     * @param maximum one for max, zero for min
     * @return selected value with certain-winner or larger error
     */
    @DeviceFunction
    public static long minmax(long a, long b, int maximum) {
        float x = hi(a), y = hi(b), ex = lo(a), ey = lo(b), error = Math.max(ex, ey);
        if (Math.abs(x - y) > safe(ex + ey)) error = maximum != 0 ? (x > y ? ex : ey) : (x < y ? ex : ey);
        return pair(maximum != 0 ? Math.max(x, y) : Math.min(x, y), error);
    }

    /**
     * @param a input pair
     * @param lo lower rounded bound
     * @param hi upper rounded bound
     * @param eb maximum endpoint rounding error
     * @return clamped value and bound
     */
    @DeviceFunction
    public static long clamp(long a, float lo, float hi, float eb) {
        float v = hi(a), e = lo(a), error = Math.max(e, eb);
        if (v - hi > safe(e) || lo - v > safe(e)) error = eb;
        return pair(v < lo ? lo : Math.min(v, hi), error);
    }

    /**
     * @param a input pair
     * @param type Node.MappedType ordinal
     * @return mapped value and running error
     */
    @DeviceFunction
    public static long mapped(long a, int type) {
        float x = hi(a), e = lo(a);
        if (type == 0) return pair(Math.abs(x), e);
        if (type == 1) { float v = x * x; return pair(v, 2.0f * Math.abs(x) * e + e * e + rnd(v)); }
        if (type == 2) { float sq = x * x, v = sq * x; return pair(v, 3.0f * sq * e + 3.0f * Math.abs(x) * e * e + e * e * e + rnd(sq) * Math.abs(x) + rnd(v)); }
        if (type == 3) return pair(x > 0.0f ? x : x * 0.5f, e);
        if (type == 4) return pair(x > 0.0f ? x : x * 0.25f, e);
        double d = NoiseKernel.clamp((double) x, -1.0, 1.0);
        float v = (float) (d / 2.0 - d * d * d / 24.0);
        return pair(v, 0.5f * e + rnd(v));
    }

    /**
     * @param input input pair
     * @param lo ceil-rounded lower threshold
     * @param hi ceil-rounded upper threshold
     * @param elo lower rounding distance
     * @param ehi upper rounding distance
     * @return bit 0 selected branch, bit 1 uncertain choice
     */
    @DeviceFunction
    public static int choice(long input, float lo, float hi, float elo, float ehi) {
        float v = hi(input), e = lo(input); int result = 0;
        if (v >= lo && v < hi) result = 1;
        if (e > 0.0f) {
            int uncertain = 0;
            if (Math.abs(v - lo) <= safe(e + elo)) uncertain = 1;
            if (Math.abs(v - hi) <= safe(e + ehi)) uncertain = 1;
            if (uncertain != 0) result |= 2;
        }
        return result;
    }

    /**
     * @param a input pair
     * @return float-cast value with the original extra rounding when its input is inexact
     */
    @DeviceFunction
    public static long roundFloat(long a) { return pair(hi(a), lo(a) > 0.0f ? lo(a) + rnd(hi(a)) : 0.0f); }

    /**
     * @param a certified zero input
     * @param bound finite upper magnitude of the skipped child
     * @param bounded one when that bound is usable
     * @param context uncertainty state
     * @return zero product/error, marking only an inexact zero with an unknown child range
     */
    @DeviceFunction
    public static long zeroProduct(long a, float bound, int bounded, @Private int[] context) {
        if (bounded != 0) return pair(0.0f, lo(a) * bound);
        if (lo(a) > 0.0f) context[5] |= 256;
        return pair(0.0f, 0.0f);
    }

    /**
     * @param value exact integer
     * @return binary32 integer conversion with rounding bound beyond 2^24
     */
    @DeviceFunction
    public static long integer(int value) { float v = (float) value; return pair(v, Math.abs(v) >= 0x1p24f ? rnd(v) : 0.0f); }

    /**
     * @param a dividend
     * @param b divisor
     * @param context private uncertainty state
     * @return float quotient and propagated error, flagging near-zero divisors
     */
    @DeviceFunction
    public static long divide(long a, long b, @Private int[] context) {
        float x = hi(a), y = hi(b), ex = lo(a), ey = lo(b);
        if (!(Math.abs(y) > 2.0f * ey)) context[5] |= 256;
        float v = (float) ((double) x / (double) y);
        return pair(v, (ex + Math.abs(v) * ey) / Math.max(Math.abs(y) - ey, 0x1p-126f) + rnd(v));
    }

    /**
     * @param x input pair
     * @param lower lower-bound pair
     * @param upper upper-bound pair
     * @param context private uncertainty state
     * @return dynamic clamp with reversed-bound discontinuity detection
     */
    @DeviceFunction
    public static long dynamicClamp(long x, long lower, long upper, @Private int[] context) {
        if (hi(lower) + lo(lower) > hi(upper) - lo(upper)) {
            if (Math.abs(hi(x) - hi(lower)) <= safe(lo(x) + lo(lower))) context[5] |= 256;
        }
        return pair(hi(x) < hi(lower) ? hi(lower) : Math.min(hi(x), hi(upper)), Math.max(lo(x), Math.max(lo(lower), lo(upper))));
    }

    /**
     * @param a input pair
     * @param operation zero for floor, one for ceil, two for sqrt
     * @param context private uncertainty state
     * @return function value and certified error
     */
    @DeviceFunction
    public static long function(long a, int operation, @Private int[] context) {
        float x = hi(a), e = lo(a);
        if (operation == 2) {
            if (!(x > e)) context[5] |= 256;
            float v = (float) Math.sqrt((double) x);
            return pair(v, e / Math.max(v + (float) Math.sqrt((double) Math.max(x - e, 0.0f)), 0x1p-126f) + rnd(v));
        }
        double low = (double) x - (double) e, high = (double) x + (double) e;
        if (operation == 0) {
            if (Math.floor(low) != Math.floor(high)) context[5] |= 256;
            return pair((float) Math.floor((double) x), 0.0f);
        }
        if (Math.ceil(low) != Math.ceil(high)) context[5] |= 256;
        return pair((float) Math.ceil((double) x), 0.0f);
    }

    /**
     * @param a first pair
     * @param b second pair
     * @param nan negative one for DCMPL, positive one for DCMPG
     * @param same one for an identity self-comparison
     * @param context uncertainty state
     * @return JVM three-way compare result
     */
    @DeviceFunction
    public static int compare(long a, long b, int nan, int same, @Private int[] context) {
        float x = hi(a), y = hi(b), ex = lo(a), ey = lo(b);
        if (same != 0) {
            int uncertain = 0;
            if (x != x) uncertain = 1;
            if (!(ex < Float.POSITIVE_INFINITY)) uncertain = 1;
            if (uncertain != 0) context[5] |= 256;
            return x != x ? nan : 0;
        }
        if (Math.abs((double) x - (double) y) <= (double) safe(ex + ey)) {
            int uncertain = 0;
            if (ex > 0.0f) uncertain = 1;
            if (ey > 0.0f) uncertain = 1;
            if (uncertain != 0) context[5] |= 256;
        }
        if (x != x) return nan;
        if (y != y) return nan;
        return x < y ? -1 : x == y ? 0 : 1;
    }

    /**
     * @param a input pair
     * @param floor one for Mth.floor, zero for JVM narrowing
     * @param context uncertainty state
     * @return exact integer unless the error interval crosses a step
     */
    @DeviceFunction
    public static int toInt(long a, int floor, @Private int[] context) {
        double v = (double) hi(a), e = (double) lo(a);
        if (floor != 0) {
            if (NoiseKernel.floor(v - e) != NoiseKernel.floor(v + e)) context[5] |= 256;
            return NoiseKernel.floor(v);
        }
        if ((int) (v - e) != (int) (v + e)) context[5] |= 256;
        return (int) v;
    }

    /**
     * @param base exact integer coordinate
     * @param shift certified displacement
     * @param context uncertainty state
     * @return JVM cast of double(base)+shift, keeping the integer part exact past 2^24
     */
    @DeviceFunction
    public static int shiftedToInt(int base, long shift, @Private int[] context) {
        double coordinate = (double) base, displacement = (double) hi(shift), error = (double) lo(shift);
        if ((int) (coordinate + (displacement - error)) != (int) (coordinate + (displacement + error))) context[5] |= 256;
        return (int) (coordinate + displacement);
    }
}
