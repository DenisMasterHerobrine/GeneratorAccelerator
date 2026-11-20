package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;

/** Exact cellular extern samplers over packed primitive records; no mod objects or native callbacks reach the device. */
public final class ExternKernel {
    /** Java legacy RNG multiplier and low-48-bit mask. */
    private static final long MULTIPLIER = 25214903917L, MASK = 281474976710655L;
    /** Prevents construction of the static device library. */
    private ExternKernel() {}

    /** @param records combined immutable float records
     * @param index offset of the float holding the encoded int bits
     * @return original signed 32-bit parameter
     */
    @DeviceFunction
    public static int parameter(float[] records, int index) { return Float.floatToRawIntBits(records[index]); }

    /** @param value input coordinate
     * @return nearest lattice integer, with ties away from zero and Java saturating conversion
     */
    @DeviceFunction
    public static int round(double value) { return value >= 0.0 ? (int) (value + 0.5) : (int) (value - 0.5); }

    /** @param value binary32 operand
     * @return FNL FastAbs, retaining negative zero
     */
    @DeviceFunction
    static float abs(float value) { return value < 0.0f ? -value : value; }

    /**
     * Evaluates FastNoiseLite 3D cellular noise: 3x3x3 lattice traversal, wrapping hash and two nearest float distances.
     * @param records packed parameters and shared random vectors
     * @param p first int parameter: seed, transform, distance function, return type
     * @param fp first float parameter: frequency and jitter modifier
     * @param rv first of 1024 random-vector floats
     * @param x input X before frequency/transform
     * @param y input Y before frequency/transform
     * @param z input Z before frequency/transform
     * @return FNL binary32 noise with original operation order and NaN/min/max behavior
     */
    @DeviceFunction
    public static float fastNoise(float[] records, int p, int fp, int rv, double x, double y, double z) {
        int seed = parameter(records, p), transform = parameter(records, p + 1), dist = parameter(records, p + 2), ret = parameter(records, p + 3);
        x *= (double) records[fp]; y *= (double) records[fp]; z *= (double) records[fp];
        if (transform == 1) {
            double xy = x + y, s2 = xy * -0.211324865405187;
            z *= 0.577350269189626;
            x += s2 - z; y = y + s2 - z; z += xy * 0.577350269189626;
        } else if (transform == 2) {
            double xz = x + z, s2 = xz * -0.211324865405187;
            y *= 0.577350269189626;
            x += s2 - y; z += s2 - y; y += xz * 0.577350269189626;
        } else if (transform == 3) {
            double r = (x + y + z) * (2.0 / 3.0);
            x = r - x; y = r - y; z = r - z;
        }
        int xr = round(x), yr = round(y), zr = round(z), closest = 0;
        float d0 = Float.MAX_VALUE, d1 = Float.MAX_VALUE, jitter = 0.39614353f * records[fp + 1];
        int xp = (xr - 1) * 501125321, ypb = (yr - 1) * 1136930381, zpb = (zr - 1) * 1720413743;
        for (int xi = xr - 1; xi <= xr + 1; xi++) {
            int yp = ypb;
            for (int yi = yr - 1; yi <= yr + 1; yi++) {
                int zp = zpb;
                for (int zi = zr - 1; zi <= zr + 1; zi++) {
                    int hash = (seed ^ xp ^ yp ^ zp) * 668265261, index = hash & 1020;
                    float vx = (float) ((double) xi - x) + records[rv + index] * jitter;
                    float vy = (float) ((double) yi - y) + records[rv + (index | 1)] * jitter;
                    float vz = (float) ((double) zi - z) + records[rv + (index | 2)] * jitter;
                    float distance;
                    if (dist == 2) distance = abs(vx) + abs(vy) + abs(vz);
                    else if (dist == 3) distance = (abs(vx) + abs(vy) + abs(vz)) + (vx * vx + vy * vy + vz * vz);
                    else distance = vx * vx + vy * vy + vz * vz;
                    float minimum = d1 < distance ? d1 : distance;
                    d1 = minimum > d0 ? minimum : d0;
                    if (distance < d0) { d0 = distance; closest = hash; }
                    zp += 1720413743;
                }
                yp += 1136930381;
            }
            xp += 501125321;
        }
        if (dist == 0 && ret != 0) {
            d0 = (float) Math.sqrt((double) d0);
            if (ret != 1) d1 = (float) Math.sqrt((double) d1);
        }
        if (ret == 0) return (float) closest * 0x1.0p-31f;
        if (ret == 1) return d0 - 1.0f;
        if (ret == 2) return d1 - 1.0f;
        if (ret == 3) return (d1 + d0) * 0.5f - 1.0f;
        if (ret == 4) return d1 - d0 - 1.0f;
        if (ret == 5) return d1 * d0 * 0.5f - 1.0f;
        return d0 / d1 - 1.0f;
    }

    /** @param state private RNG state, length at least one
     * @param bits requested high bits in [1,32]
     * @return high bits of the next 48-bit LCG state, {@code (s*25214903917+11)&((1L<<48)-1)}
     */
    @DeviceFunction
    public static int next(@Private long[] state, int bits) {
        state[0] = (state[0] * MULTIPLIER + 11L) & MASK;
        return (int) (state[0] >>> (48 - bits));
    }

    /** @param state private RNG state
     * @param bound positive exclusive upper bound
     * @return Java BitRandomSource bounded draw, including rejection and wrapping int arithmetic
     */
    @DeviceFunction
    public static int nextInt(@Private long[] state, int bound) {
        if ((bound & (bound - 1)) == 0) return (int) (((long) bound * (long) next(state, 31)) >> 31);
        while (true) {
            int bits = next(state, 31), value = bits % bound;
            if (bits - value + (bound - 1) >= 0) return value;
        }
    }

    /** @param value signed block coordinate
     * @param size positive cell size
     * @return floor quotient, including negative coordinates
     */
    @DeviceFunction
    static int floorDiv(int value, int size) {
        int q = value / size;
        if (q * size != value && value < 0) q--;
        return q;
    }

    /**
     * Evaluates Lithostitched's cellular sampler without a condition using the world's seed and legacy RNG.
     * Distances round once to float; ADD/MUL combine in float before the double half-factor.
     * @param records combined immutable records
     * @param p first of eight int-bit parameters: H,V,jitterH,jitterV,return,salt,seedLow,seedHigh
     * @param bx block X
     * @param by block Y, ignored for a two-dimensional grid
     * @param bz block Z
     * @return distance or cell value with the original double/float conversion order
     */
    @DeviceFunction
    public static double lithostitched(float[] records, int p, int bx, int by, int bz) {
        int h = parameter(records, p), v = parameter(records, p + 1), jh = parameter(records, p + 2), jv = parameter(records, p + 3);
        int ret = parameter(records, p + 4), salt = parameter(records, p + 5);
        long seed = (parameter(records, p + 6) & 0xffffffffL) | ((long) parameter(records, p + 7) << 32);
        boolean flat = v == 0;
        int gx = floorDiv(bx, h), gz = floorDiv(bz, h), gy = 0;
        if (!flat) gy = floorDiv(by, v);
        float d1 = Float.MAX_VALUE, d2 = Float.MAX_VALUE, value = Float.MAX_VALUE;
        long[] state = new long[1];
        int firstY = -1, lastY = 1;
        if (flat) { firstY = 0; lastY = 0; }
        for (int xo = -1; xo <= 1; xo++) {
            for (int yo = firstY; yo <= lastY; yo++) {
                for (int zo = -1; zo <= 1; zo++) {
                    long s = (long) (gx + xo) * 341873128712L + (long) (gz + zo) * 132897987541L + seed + (long) salt;
                    if (!flat) s += (long) (gy + yo) * 297845856431L;
                    state[0] = (s ^ MULTIPLIER) & MASK;
                    int tx = (gx + xo) * h + nextInt(state, jh + 1), ty = 0;
                    if (!flat) ty = (gy + yo) * v + nextInt(state, jv + 1);
                    int tz = (gz + zo) * h + nextInt(state, jh + 1);
                    float cell = (float) next(state, 24) * 5.9604645E-8f;
                    double dx = (double) (tx - bx), dz = (double) (tz - bz);
                    float distance;
                    if (flat) distance = (float) Math.sqrt(dx * dx + dz * dz);
                    else {
                        double dy = (double) (ty - by);
                        distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                    }
                    if (distance < d2) {
                        if (distance < d1) { d2 = d1; d1 = distance; value = cell; }
                        else d2 = distance;
                    }
                }
            }
        }
        if (ret == 0) return (double) value;
        if (ret == 1) return (double) d1;
        if (ret == 2) return (double) d2;
        if (ret == 3) return (double) (d2 + d1) * 0.5;
        if (ret == 4) return (double) (d2 - d1);
        if (ret == 5) return (double) (d2 * d1) * 0.5;
        return (double) (d1 / d2);
    }

    /** @param records packed parameters and vectors
     * @param kind 1 FastNoiseLite, 2 Lithostitched
     * @param ints int-bit offset
     * @param floats float-parameter offset
     * @param vectors shared vector offset
     * @param x sampler X
     * @param y sampler Y
     * @param z sampler Z
     * @return exact sampler result, with FNL widened from float
     */
    @DeviceFunction
    public static double sample(float[] records, int kind, int ints, int floats, int vectors, double x, double y, double z) {
        if (kind == 1) return (double) fastNoise(records, ints, floats, vectors, x, y, z);
        return lithostitched(records, ints, (int) x, (int) y, (int) z);
    }

    /** @param pair certified input value/error pair
     * @param context private uncertainty state, mask at slot 5
     * @return rounded coordinate as a double; any coordinate error requires the FP64 recheck
     */
    @DeviceFunction
    public static double certifiedCoordinate(long pair, @Private int[] context) {
        if (CertifiedMathKernel.lo(pair) != 0.0f) context[5] |= 256;
        return (double) CertifiedMathKernel.hi(pair);
    }

    /** @param value exact extern result before the legacy binary32 result conversion
     * @return packed legacy float value with zero error, matching the manual certified extern contract
     */
    @DeviceFunction
    public static long certifiedValue(double value) { return CertifiedMathKernel.pair((float) value, 0.0f); }

    /** @param records packed sampler data
     * @param xyz three double coordinates per point
     * @param output output doubles, including FNL values widened from float
     * @param kind sampler kind
     * @param ints int-bit offset
     * @param floats float-parameter offset
     * @param vectors shared vector offset
     * @param points active point count
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void probe(float[] records, double[] xyz, double[] output, int kind, int ints, int floats, int vectors, int points) {
        int g = Gpu.getGlobalId(0);
        if (g >= points) return;
        output[g] = sample(records, kind, ints, floats, vectors, xyz[g * 3], xyz[g * 3 + 1], xyz[g * 3 + 2]);
    }
}
