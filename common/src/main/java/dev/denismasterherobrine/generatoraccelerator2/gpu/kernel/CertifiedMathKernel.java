package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.annotations.DeviceFunction;

/** Primitive binary32 value/error pairs and float-float arithmetic used by certified GPU evaluation. */
public final class CertifiedMathKernel {
    /** Prevents construction of the static device library. */
    private CertifiedMathKernel() {}

    /**
     * Packs two floats without arithmetic conversion or allocation.
     * @param hi value or high component
     * @param lo absolute error or low component
     * @return high component in bits 32..63 and low component in bits 0..31
     */
    @DeviceFunction
    public static long pair(float hi, float lo) {
        return ((long) Float.floatToRawIntBits(hi) << 32) | ((long) Float.floatToRawIntBits(lo) & 0xffffffffL);
    }

    /**
     * @param pair packed pair
     * @return first float, preserving its raw bits
     */
    @DeviceFunction
    public static float hi(long pair) { return Float.intBitsToFloat((int) (pair >>> 32)); }

    /**
     * @param pair packed pair
     * @return second float, preserving its raw bits
     */
    @DeviceFunction
    public static float lo(long pair) { return Float.intBitsToFloat((int) pair); }

    /**
     * @param value rounded result
     * @return rounding allowance abs(value)*2^-23+2^-126
     */
    @DeviceFunction
    public static float rnd(float value) { return Math.abs(value) * 0x1p-23f + 0x1p-126f; }

    /**
     * @param error nonnegative running bound
     * @return decision allowance error*1.0005+2^-126
     */
    @DeviceFunction
    public static float safe(float error) { return error * 1.0005f + 0x1p-126f; }

    /**
     * Rounds a double and bounds only that conversion, rounding the absolute error upward.
     * @param value exact producer value
     * @return packed rounded value and upward-rounded conversion error
     */
    @DeviceFunction
    public static long rounded(double value) {
        float f = (float) value;
        double difference = Math.abs(value - (double) f);
        float error = (float) difference;
        if ((double) error < difference) error = Float.intBitsToFloat(Float.floatToRawIntBits(error) + 1);
        return pair(f, error);
    }

    /**
     * @param a first certified value
     * @param b second certified value
     * @return sum with ea+eb+RND(sum)
     */
    @DeviceFunction
    public static long add(long a, long b) { float v = hi(a) + hi(b); return pair(v, lo(a) + lo(b) + rnd(v)); }

    /**
     * @param a first certified value
     * @param b second certified value
     * @return difference with ea+eb+RND(difference)
     */
    @DeviceFunction
    public static long subtract(long a, long b) { float v = hi(a) - hi(b); return pair(v, lo(a) + lo(b) + rnd(v)); }

    /**
     * @param a first certified value
     * @param b second certified value
     * @return product with abs(a)*eb+abs(b)*ea+ea*eb+RND(product)
     */
    @DeviceFunction
    public static long multiply(long a, long b) {
        float x = hi(a), y = hi(b), ex = lo(a), ey = lo(b), v = x * y;
        return pair(v, Math.abs(x) * ey + Math.abs(y) * ex + ex * ey + rnd(v));
    }

    /**
     * Computes a convex interpolation and its sensitivity/rounding bound in the original operation order.
     * @param t interpolation weight in [0,1]
     * @param et absolute weight error
     * @param a first certified value
     * @param b second certified value
     * @return value a+t*(b-a), error abs(1-t)*ea+abs(t)*eb+abs(b-a)*et+roundings
     */
    @DeviceFunction
    public static long lerp(float t, float et, long a, long b) {
        float d = hi(b) - hi(a), m = t * d, v = hi(a) + m, at = Math.abs(t);
        return pair(v, Math.abs(1.0f - t) * lo(a) + at * lo(b) + Math.abs(d) * et + rnd(d) * at + rnd(m) + rnd(v));
    }

    /**
     * Encloses either branch of an uncertain continuous choice using their midpoint.
     * @param a first certified branch
     * @param b second certified branch
     * @return midpoint and half separation plus larger error and roundings
     */
    @DeviceFunction
    public static long hull(long a, long b) {
        float difference = hi(a) - hi(b), v = 0.5f * hi(a) + 0.5f * hi(b);
        return pair(v, 0.5f * Math.abs(difference) + Math.max(lo(a), lo(b)) + rnd(difference) + rnd(v));
    }

    /**
     * @param a dominant float
     * @param b small float
     * @return compensated sum (s,b-(s-a)), s=a+b
     */
    @DeviceFunction
    public static long ffFast(float a, float b) { float s = a + b; return pair(s, b - (s - a)); }

    /**
     * @param a first float
     * @param b second float
     * @return error-free two-sum under finite nonoverflowing inputs
     */
    @DeviceFunction
    public static long ffTwo(float a, float b) {
        float s = a + b, bb = s - a;
        return pair(s, (a - (s - bb)) + (b - bb));
    }

    /**
     * @param a first float-float
     * @param b second float-float
     * @return compensated sum
     */
    @DeviceFunction
    public static long ffAdd(long a, long b) {
        long s = ffTwo(hi(a), hi(b));
        return ffFast(hi(s), lo(s) + (lo(a) + lo(b)));
    }

    /**
     * @param integer exact signed coordinate
     * @return high float and exact integer residual, including int endpoints
     */
    @DeviceFunction
    public static long ffInt(int integer) { float h = (float) integer; return pair(h, (float) ((long) integer - (long) h)); }

    /**
     * @param integer exact block coordinate
     * @param scale constant double multiplier
     * @return split scaled coordinate in the legacy float-float policy
     */
    @DeviceFunction
    public static long coordinate(int integer, double scale) {
        if (scale == 0.0) return pair(0.0f, 0.0f);
        if (scale == 1.0) return ffInt(integer);
        float high = (float) scale;
        if ((double) high == scale) return ffMultiply(ffInt(integer), high);
        return ffMultiplyConstant(ffInt(integer), high, (float) (scale - (double) high));
    }

    /**
     * @param a float-float input
     * @param b float multiplier
     * @return compensated product, using explicit FMA for its low part
     */
    @DeviceFunction
    public static long ffMultiply(long a, float b) {
        float p = hi(a) * b;
        return ffFast(p, Math.fma(hi(a), b, -p) + lo(a) * b);
    }

    /**
     * @param a float-float input
     * @param bh constant high part
     * @param bl constant low part
     * @return compensated product
     */
    @DeviceFunction
    public static long ffMultiplyConstant(long a, float bh, float bl) {
        float p = hi(a) * bh;
        return ffFast(p, Math.fma(hi(a), bh, -p) + (hi(a) * bl + lo(a) * bh));
    }

    /**
     * @param a float-float numerator
     * @param b positive float denominator
     * @return compensated quotient
     */
    @DeviceFunction
    public static long ffDivide(long a, float b) {
        float q = hi(a) / b;
        return ffFast(q, (Math.fma(-q, b, hi(a)) + lo(a)) / b);
    }

    /**
     * @param a float-float numerator
     * @param bh denominator high part
     * @param bl denominator low part
     * @return compensated quotient
     */
    @DeviceFunction
    public static long ffDivideConstant(long a, float bh, float bl) {
        float q = hi(a) / bh, r = Math.fma(-q, bh, hi(a));
        r = (r + lo(a)) - q * bl;
        return ffFast(q, r / bh);
    }

    /**
     * @param a float-float input
     * @param powerOfTwo exact power-of-two scale
     * @return separately scaled high and low parts
     */
    @DeviceFunction
    public static long ffScale(long a, float powerOfTwo) { return pair(hi(a) * powerOfTwo, lo(a) * powerOfTwo); }

    /**
     * @param value finite input in signed-int range
     * @return float representation of its floor
     */
    @DeviceFunction
    public static float floor(float value) { int i = (int) value; return value < (float) i ? (float) (i - 1) : (float) i; }
}
