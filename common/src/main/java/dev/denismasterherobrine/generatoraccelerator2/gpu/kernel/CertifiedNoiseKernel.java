package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;

import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Private;
import com.sixik.gpu.api.enums.InlinePolicy;

/** Certified NormalNoise and BlendedNoise: float-float lattices, binary32 values and running absolute error bounds. */
public final class CertifiedNoiseKernel {
    /** Prevents construction of the static library. */
    private CertifiedNoiseKernel() {}

    /**
     * Locates wrap(x*f)+offset in a float-float lattice, retaining the low part at integer boundaries.
     * @param x split coordinate
     * @param factor exact binary32 octave input factor
     * @param offsetHigh offset high part
     * @param offsetLow offset low part
     * @param inputError input-coordinate error after octave scaling
     * @param scratch first of two private output slots, distinct for X/Y/Z
     * @param context private state: uncertainty bits at 5, axis-specific output cell/error scratch
     * @return compensated fractional coordinate; error=(abs(x*f high)+256)*2^-40
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long lattice(long x, float factor, float offsetHigh, float offsetLow, float inputError, int scratch, @Private int[] context) {
        long d = ffMultiply(x, factor);
        float k = floor(hi(d) * 0x1p-25f + 0.5f), error = (Math.abs(hi(d)) + 256.0f) * 0x1p-40f;
        if (k != 0.0f || Math.abs(hi(d)) > 0x1.fffp23f) {
            if (Math.abs(Math.abs(hi(d) * 0x1p-25f - k) - 0.5f) * 0x1p25f <= 2.0f * (error + inputError) + 4.0f) context[5] |= 1;
            d = ffAdd(d, pair(-k * 0x1p25f, 0.0f));
        }
        long p = ffAdd(d, pair(offsetHigh, offsetLow));
        float fl = floor(hi(p));
        if (hi(p) == fl && lo(p) < 0.0f) fl -= 1.0f;
        context[scratch] = (int) fl; context[scratch + 1] = Float.floatToRawIntBits(error);
        return ffFast(hi(p) - fl, lo(p));
    }

    /**
     * Computes a vanilla gradient dot product and carries active-axis errors plus its two roundings.
     * @param hash permutation hash
     * @param x relative X
     * @param y relative Y
     * @param z relative Z
     * @param ex X error
     * @param ey Y error
     * @param ez Z error
     * @return packed value/error
     */
    @DeviceFunction
    private static long gradient(int hash, float x, float y, float z, float ex, float ey, float ez) {
        int shift = (hash & 15) * 2;
        int gx = ((0x46552222 >>> shift) & 3) - 1, gy = ((0x2222550A >>> shift) & 3) - 1, gz = ((0x190A0A55 >>> shift) & 3) - 1;
        float a = (float) gx * x, b = (float) gy * y, c = (float) gz * z, t = a + b, v = t + c;
        return pair(v, (gx != 0 ? ex : 0.0f) + (gy != 0 ? ey : 0.0f) + (gz != 0 ? ez : 0.0f) + rnd(t) + rnd(v));
    }

    /**
     * Evaluates t^3*(t*(6*t-15)+10), bounding every rounding with its downstream sensitivity.
     * @param t fractional coordinate in [0,1]
     * @param error coordinate error
     * @return packed smoothstep and error, including maximum slope 1.875*error
     */
    @DeviceFunction
    public static long smooth(float t, float error) {
        float t2 = t * t, t3 = t2 * t, a = t * 6.0f, b = a - 15.0f, c = t * b, q = c + 10.0f, v = t3 * q;
        float at = Math.abs(t), at3 = Math.abs(t3), aq = Math.abs(q);
        return pair(v, 1.875f * error + (rnd(a) + rnd(b)) * at3 * at + (rnd(c) + rnd(q)) * at3
            + rnd(t2) * at * aq + rnd(t3) * aq + rnd(v));
    }

    /**
     * Evaluates eight gradients and X/Y/Z lerps with propagated errors.
     * @param permutations expanded unsigned permutation bytes
     * @param base permutation byte offset
     * @param ix lattice X
     * @param iy lattice Y
     * @param iz lattice Z
     * @param x gradient/fade X fraction
     * @param y gradient Y fraction
     * @param z gradient/fade Z fraction
     * @param ys undisplaced fade Y fraction
     * @param ex X fraction error
     * @param ey gradient Y error
     * @param ez Z fraction error
     * @param eys fade Y error
     * @return certified ImprovedNoise value/error
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long corners(byte[] permutations, int base, int ix, int iy, int iz, float x, float y, float z, float ys,
                               float ex, float ey, float ez, float eys) {
        int X = ix & 255, Y = iy & 255, Z = iz & 255;
        int A = permutations[base + X] & 255, B = permutations[base + X + 1] & 255;
        int AA = permutations[base + A + Y] & 255, AB = permutations[base + A + Y + 1] & 255;
        int BA = permutations[base + B + Y] & 255, BB = permutations[base + B + Y + 1] & 255;
        float x1 = x - 1.0f, y1 = y - 1.0f, z1 = z - 1.0f;
        float ex1 = ex + rnd(x1), ey1 = ey + rnd(y1), ez1 = ez + rnd(z1);
        long d0 = gradient(permutations[base + AA + Z] & 255, x, y, z, ex, ey, ez);
        long d1 = gradient(permutations[base + BA + Z] & 255, x1, y, z, ex1, ey, ez);
        long d2 = gradient(permutations[base + AB + Z] & 255, x, y1, z, ex, ey1, ez);
        long d3 = gradient(permutations[base + BB + Z] & 255, x1, y1, z, ex1, ey1, ez);
        long d4 = gradient(permutations[base + AA + Z + 1] & 255, x, y, z1, ex, ey, ez1);
        long d5 = gradient(permutations[base + BA + Z + 1] & 255, x1, y, z1, ex1, ey, ez1);
        long d6 = gradient(permutations[base + AB + Z + 1] & 255, x, y1, z1, ex, ey1, ez1);
        long d7 = gradient(permutations[base + BB + Z + 1] & 255, x1, y1, z1, ex1, ey1, ez1);
        long sx = smooth(x, ex), sy = smooth(ys, eys), sz = smooth(z, ez);
        long l0 = lerp(hi(sx), lo(sx), d0, d1), l1 = lerp(hi(sx), lo(sx), d2, d3);
        long l2 = lerp(hi(sx), lo(sx), d4, d5), l3 = lerp(hi(sx), lo(sx), d6, d7);
        long k0 = lerp(hi(sy), lo(sy), l0, l1), k1 = lerp(hi(sy), lo(sy), l2, l3);
        return lerp(hi(sz), lo(sz), k0, k1);
    }

    /**
     * Accumulates one NormalNoise octave bank in its original float order.
     * @param permutations permutation bytes
     * @param records nine-float octave records
     * @param permutationBase first permutation byte
     * @param recordBase first float record
     * @param count live octave count
     * @param x split X
     * @param y split Y
     * @param z split Z
     * @param coordinateError summed input errors
     * @param context private uncertainty/lattice scratch
     * @return packed bank sum/error
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long bank(byte[] permutations, float[] records, int permutationBase, int recordBase, int count,
                             long x, long y, long z, float coordinateError, @Private int[] context) {
        float sum = 0.0f, error = 0.0f;
        for (int i = 0; i < count; i++) {
            // v0.3.0 CSE can reuse loads across helpers writing the same private slots; keep each axis in distinct slots.
            int o = recordBase + i * 9;
            float amplitude = records[o], factor = records[o + 2], vf = records[o + 1], inputError = factor * coordinateError;
            float fx = hi(lattice(x, factor, records[o + 3], records[o + 4], inputError, 6, context));
            int ix = context[6]; float elx = Float.intBitsToFloat(context[7]);
            float fy = hi(lattice(y, factor, records[o + 5], records[o + 6], inputError, 8, context));
            int iy = context[8]; float ely = Float.intBitsToFloat(context[9]);
            float fz = hi(lattice(z, factor, records[o + 7], records[o + 8], inputError, 10, context));
            int iz = context[10]; float elz = Float.intBitsToFloat(context[11]);
            long sample = corners(permutations, permutationBase + i * 512, ix, iy, iz, fx, fy, fz, fy, rnd(fx), rnd(fy), rnd(fz), rnd(fy));
            float ev = lo(sample) + 8.5f * 1.0001f * (elx + ely + elz + factor * coordinateError), v = hi(sample);
            float t = amplitude * v, u = t * vf, next = sum + u;
            error += Math.abs(amplitude * vf) * ev + Math.abs(v) * (Math.abs(vf) * rnd(amplitude) + Math.abs(amplitude) * rnd(vf))
                + rnd(t) * Math.abs(vf) + rnd(u) + rnd(next);
            sum = next;
        }
        return pair(sum, error);
    }

    /**
     * Evaluates both NormalNoise banks, carrying input and normalization errors.
     * @param permutations permutation bytes
     * @param records float noise table
     * @param permutationBase first permutation
     * @param recordBase first nine-float record
     * @param firstCount first-bank octave count
     * @param count total octave count
     * @param valueFactor outer normalization rounded to float
     * @param x split X
     * @param y split Y
     * @param z split Z
     * @param ex X input error
     * @param ey Y input error
     * @param ez Z input error
     * @param context private uncertainty/lattice scratch
     * @return certified value/error
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long normal(byte[] permutations, float[] records, int permutationBase, int recordBase, int firstCount, int count,
                               float valueFactor, long x, long y, long z, float ex, float ey, float ez, @Private int[] context) {
        float ec = ex + ey + ez;
        long a = bank(permutations, records, permutationBase, recordBase, firstCount, x, y, z, ec, context);
        float factor = (float) 1.0181268882175227, low = (float) (1.0181268882175227 - (double) (float) 1.0181268882175227);
        long b = bank(permutations, records, permutationBase + firstCount * 512, recordBase + firstCount * 9, count - firstCount,
            ffMultiplyConstant(x, factor, low), ffMultiplyConstant(y, factor, low), ffMultiplyConstant(z, factor, low), ec * 0x1.04a3f8p0f, context);
        float sm = hi(a) + hi(b), v = sm * valueFactor;
        return pair(v, (lo(a) + lo(b) + rnd(sm)) * Math.abs(valueFactor) + Math.abs(sm) * rnd(valueFactor) + rnd(v));
    }

    /**
     * Evaluates one quantized-Y blended octave, flagging wrap and smear discontinuities.
     * @param permutations permutation bytes
     * @param records packed float records
     * @param permutationBase octave permutation byte offset
     * @param o first of six split-offset floats
     * @param x split X
     * @param y split Y
     * @param z split Z
     * @param factor power-of-two octave factor
     * @param ys split smear scale
     * @param ym split maximum smear coordinate
     * @param context private uncertainty/lattice scratch
     * @return packed octave value/error
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    private static long blendedOctave(byte[] permutations, float[] records, int permutationBase, int o,
                                     long x, long y, long z, float factor, long ys, long ym, @Private int[] context) {
        float fx = hi(lattice(x, factor, records[o], records[o + 1], 0.0f, 6, context));
        int ix = context[6]; float elx = Float.intBitsToFloat(context[7]);
        long fyf = lattice(y, factor, records[o + 2], records[o + 3], 0.0f, 8, context);
        int iy = context[8]; float ely = Float.intBitsToFloat(context[9]);
        float fz = hi(lattice(z, factor, records[o + 4], records[o + 5], 0.0f, 10, context));
        int iz = context[10]; float elz = Float.intBitsToFloat(context[11]);
        float fy = hi(fyf), fys = fy, ey6 = 0.0f;
        if (hi(ys) <= 1.0001f && hi(ys) != 0.0f) {
            if (fy <= ely || fy >= 1.0f - ely) context[5] |= 1;
            float em = Math.abs(hi(ym)) * 0x1p-38f;
            long dm = ffAdd(ym, pair(-hi(fyf), -lo(fyf)));
            if (Math.abs(hi(dm)) <= em + ely) context[5] |= 1;
            int useMax = 0; if (hi(ym) >= 0.0f && hi(dm) < 0.0f) useMax = 1;
            long d7 = useMax != 0 ? ym : fyf;
            float e7 = useMax != 0 ? em : ely;
            long q = ffAdd(ffDivideConstant(d7, hi(ys), lo(ys)), pair(1.0E-7f, 0.0f));
            float n = floor(hi(q)); if (hi(q) == n && lo(q) < 0.0f) n -= 1.0f;
            float qf = (hi(q) - n) + lo(q), eq = e7 / hi(ys) + Math.abs(hi(q)) * 0x1p-40f + 0x1p-60f;
            if (qf <= eq || qf >= 1.0f - eq) context[5] |= 1;
            long d6 = ffMultiply(ys, n);
            fys = hi(ffAdd(fyf, pair(-hi(d6), -lo(d6))));
            ey6 = Math.abs(hi(d6)) * 0x1p-40f + 0x1p-60f;
        }
        long sample = corners(permutations, permutationBase, ix, iy, iz, fx, fys, fz, fy, rnd(fx), rnd(fys) + ey6, rnd(fz), rnd(fy));
        return pair(hi(sample), lo(sample) + 8.5f * 1.0001f * (elx + ely + elz));
    }

    /**
     * Evaluates BlendedNoise with forty split-offset octaves and a bounded main-noise blend.
     * @param permutations permutation bytes
     * @param records twelve-float header followed by forty seven-float permutation/offset records
     * @param base blended record float offset
     * @param bx block X
     * @param by block Y
     * @param bz block Z
     * @param context private uncertainty/lattice scratch
     * @return packed blended value/error; missing-side blend bound is 141
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long blended(byte[] permutations, float[] records, int base, int bx, int by, int bz, @Private int[] context) {
        long d0 = ffMultiplyConstant(ffInt(bx), records[base], records[base + 1]);
        long d1 = ffMultiplyConstant(ffInt(by), records[base + 2], records[base + 3]);
        long d2 = ffMultiplyConstant(ffInt(bz), records[base], records[base + 1]);
        long d3 = ffDivideConstant(d0, records[base + 4], records[base + 5]);
        long d4 = ffDivideConstant(d1, records[base + 6], records[base + 7]);
        long d5 = ffDivideConstant(d2, records[base + 4], records[base + 5]);
        long d6 = pair(records[base + 8], records[base + 9]), d7 = pair(records[base + 10], records[base + 11]);
        float d8 = 0.0f, d9 = 0.0f, d10 = 0.0f, e8 = 0.0f, e9 = 0.0f, e10 = 0.0f, factor = 1.0f;
        for (int i = 0; i < 8; i++) {
            int o = base + 12 + i * 7, permutation = Float.floatToRawIntBits(records[o]);
            if (permutation >= 0) {
                long sample = blendedOctave(permutations, records, permutation, o + 1, d3, d4, d5, factor, ffScale(d7, factor), ffScale(d4, factor), context);
                float q = hi(sample) / factor, next = d10 + q;
                e10 += lo(sample) / factor + rnd(q) + rnd(next); d10 = next;
            }
            factor /= 2.0f;
        }
        float tq = d10 / 10.0f, tp = tq + 1.0f, blend = tp / 2.0f;
        float eBlend = (e10 / 10.0f + rnd(tq) + rnd(tp)) / 2.0f + rnd(blend);
        int skipLow = blend >= 1.0f ? 1 : 0, skipHigh = blend <= 0.0f ? 1 : 0;
        factor = 1.0f;
        for (int i = 0; i < 16; i++) {
            long ys = ffScale(d6, factor), ym = ffScale(d1, factor);
            int a = base + 12 + (8 + i) * 7, b = base + 12 + (24 + i) * 7;
            if (skipLow == 0 && Float.floatToRawIntBits(records[a]) >= 0) {
                long sample = blendedOctave(permutations, records, Float.floatToRawIntBits(records[a]), a + 1, d0, d1, d2, factor, ys, ym, context);
                float q = hi(sample) / factor, next = d8 + q; e8 += lo(sample) / factor + rnd(q) + rnd(next); d8 = next;
            }
            if (skipHigh == 0 && Float.floatToRawIntBits(records[b]) >= 0) {
                long sample = blendedOctave(permutations, records, Float.floatToRawIntBits(records[b]), b + 1, d0, d1, d2, factor, ys, ym, context);
                float q = hi(sample) / factor, next = d9 + q; e9 += lo(sample) / factor + rnd(q) + rnd(next); d9 = next;
            }
            factor /= 2.0f;
        }
        float low = d8 / 512.0f, high = d9 / 512.0f, elow = e8 / 512.0f + rnd(low), ehigh = e9 / 512.0f + rnd(high), v, error;
        if (blend < 0.0f) { v = low; error = elow + (blend + eBlend >= 0.0f ? eBlend * (Math.abs(low) + 141.0f) : 0.0f); }
        else if (blend > 1.0f) { v = high; error = ehigh + (blend - eBlend <= 1.0f ? eBlend * (Math.abs(high) + 141.0f) : 0.0f); }
        else {
            float difference = high - low, m = blend * difference; v = low + m;
            error = (1.0f - blend) * elow + blend * ehigh + Math.abs(difference) * eBlend + rnd(difference) * blend + rnd(m) + rnd(v);
            if ((skipLow | skipHigh) != 0) error += eBlend * (Math.abs(low) + Math.abs(high) + 141.0f);
        }
        float result = v / 128.0f;
        return pair(result, error / 128.0f + rnd(result));
    }

    /**
     * Evaluates one or two rarity branches, enclosing a single crossed step and marking a two-step crossing.
     * @param permutations noise bytes
     * @param records float noise records
     * @param permutationBase spec permutation base
     * @param recordBase spec float base
     * @param first first-bank count
     * @param total total count
     * @param normalization normalization float
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param input certified rarity input
     * @param type1 one for three-dimensional rarity, zero for two-dimensional rarity
     * @param context private uncertainty/lattice state
     * @return certified weird-scaled noise
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static long weird(byte[] permutations, float[] records, int permutationBase, int recordBase, int first, int total, float normalization,
                              int x, int y, int z, long input, int type1, @Private int[] context) {
        double r = NoiseKernel.rarity((double) hi(input), type1);
        double rl = NoiseKernel.rarity((double) hi(input) - (double) safe(lo(input)), type1);
        double rh = NoiseKernel.rarity((double) hi(input) + (double) safe(lo(input)), type1);
        if (rl != r && rh != r) context[5] |= 1;
        double r2 = rl != r ? rl : rh;
        long n = normal(permutations, records, permutationBase, recordBase, first, total, normalization,
            ffDivide(ffInt(x), (float) r), ffDivide(ffInt(y), (float) r), ffDivide(ffInt(z), (float) r), 0, 0, 0, context);
        float v = (float) r * Math.abs(hi(n)); long a = pair(v, (float) r * lo(n) + rnd(v));
        if (r2 == r) return a;
        long m = normal(permutations, records, permutationBase, recordBase, first, total, normalization,
            ffDivide(ffInt(x), (float) r2), ffDivide(ffInt(y), (float) r2), ffDivide(ffInt(z), (float) r2), 0, 0, 0, context);
        float w = (float) r2 * Math.abs(hi(m));
        return hull(a, pair(w, (float) r2 * lo(m) + rnd(w)));
    }
}
