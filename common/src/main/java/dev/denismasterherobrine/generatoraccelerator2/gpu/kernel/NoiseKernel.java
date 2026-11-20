package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.annotations.DeviceFunction;

/** Primitive-only device functions used by FP64 DFC graph lowering and its exactness probes. */
public final class NoiseKernel {
    /** Packed X gradient components: two bits per entry encode component + 1, for the vanilla 16-entry table. */
    private static final int GRAD_X = 0x46552222;
    /** Packed Y gradient components, using the same encoding as GRAD_X. */
    private static final int GRAD_Y = 0x2222550A;
    /** Packed Z gradient components, using the same encoding as GRAD_X. */
    private static final int GRAD_Z = 0x190A0A55;
    /** Coordinate multiplier of the second NormalNoise octave bank. */
    private static final double INPUT_FACTOR = 1.0181268882175227;

    /** Prevents instantiation. */
    private NoiseKernel() {}

    /**
     * Implements the vanilla integer floor, including JVM saturating conversion behavior.
     * @param value lattice coordinate
     * @return floor used by ImprovedNoise
     */
    @DeviceFunction
    public static int floor(double value) {
        int integer = (int) value;
        return value < (double) integer ? integer - 1 : integer;
    }

    /**
     * Wraps coordinates as {@code v - floor(v / 2^25 + 0.5) * 2^25}, with the existing CPU identity fast path.
     * @param value octave-scaled coordinate
     * @return wrapped coordinate with the CPU operation order
     */
    @DeviceFunction
    static double wrap(double value) {
        if (value > -1.6e7 && value < 1.6e7) return value;
        double scaled = value / 33554432.0 + 0.5;
        long integer = (long) scaled;
        long rounded = scaled < (double) integer ? integer - 1L : integer;
        return value - (double) rounded * 33554432.0;
    }

    /**
     * Computes the quintic noise fade {@code t^3 * (t * (6*t - 15) + 10)} in vanilla order.
     * @param t fractional coordinate
     * @return dimensionless interpolation factor
     */
    @DeviceFunction
    static double fade(double t) {
        return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    /**
     * Computes {@code a + t * (b - a)}, preserving separate multiply and addition.
     * @param t interpolation factor
     * @param a first value
     * @param b second value
     * @return interpolated value
     */
    @DeviceFunction
    static double lerp(double t, double a, double b) {
        return a + t * (b - a);
    }

    /**
     * Computes {@code gx*x + gy*y + gz*z} for the vanilla gradient selected by the low four hash bits.
     * Packed integers encode the original table; even zero components are multiplied to preserve signed zero.
     * @param hash permutation hash
     * @param x relative X coordinate
     * @param y relative Y coordinate
     * @param z relative Z coordinate
     * @return gradient dot product in vanilla operation order
     */
    @DeviceFunction
    static double gradient(int hash, double x, double y, double z) {
        int shift = (hash & 15) * 2;
        int gx = ((GRAD_X >>> shift) & 3) - 1;
        int gy = ((GRAD_Y >>> shift) & 3) - 1;
        int gz = ((GRAD_Z >>> shift) & 3) - 1;
        return (double) gx * x + (double) gy * y + (double) gz * z;
    }

    /**
     * Computes the original ImprovedNoise corner gradients and X/Y/Z interpolation.
     * @param permutation concatenated 512-byte permutation tables, unsigned on read
     * @param base start of this octave's table, in bytes
     * @param xo octave X offset
     * @param yo octave Y offset
     * @param zo octave Z offset
     * @param x wrapped X coordinate
     * @param y wrapped Y coordinate
     * @param z wrapped Z coordinate
     * @return FP64 ImprovedNoise value
     */
    @DeviceFunction
    public static double improved(byte[] permutation, int base, double xo, double yo, double zo, double x, double y, double z) {
        double dx = x + xo, dy = y + yo, dz = z + zo;
        int ix = floor(dx), iy = floor(dy), iz = floor(dz);
        double fx = dx - (double) ix, fy = dy - (double) iy, fz = dz - (double) iz;
        return corners(permutation, base, ix, iy, iz, fx, fy, fz, fy);
    }

    /**
     * Computes ImprovedNoise with vanilla's quantized Y displacement and undisplaced fade coordinate.
     * @param permutation concatenated expanded tables
     * @param base table byte offset
     * @param xo X noise offset
     * @param yo Y noise offset
     * @param zo Z noise offset
     * @param x wrapped X input
     * @param y wrapped Y input
     * @param z wrapped Z input
     * @param yScale displacement quantization interval
     * @param yMax maximum displacement coordinate
     * @return noise with displacement {@code floor(min(yMax,fy)/yScale+(double)1e-7f)*yScale}; zero displacement when scale is zero
     */
    @DeviceFunction
    public static double improvedY(byte[] permutation, int base, double xo, double yo, double zo,
                                   double x, double y, double z, double yScale, double yMax) {
        double dx = x + xo, dy = y + yo, dz = z + zo;
        int ix = floor(dx), iy = floor(dy), iz = floor(dz);
        double fx = dx - (double) ix, fy = dy - (double) iy, fz = dz - (double) iz;
        double displacement = 0.0;
        if (yScale != 0.0) {
            double limit = yMax >= 0.0 && yMax < fy ? yMax : fy;
            displacement = (double) floor(limit / yScale + (double) 1.0E-7F) * yScale;
        }
        return corners(permutation, base, ix, iy, iz, fx, fy - displacement, fz, fy);
    }

    /**
     * Evaluates the eight lattice gradients followed by X/Y/Z interpolation in vanilla order.
     * @param permutation expanded permutation bytes
     * @param base permutation byte offset
     * @param ix integer lattice X
     * @param iy integer lattice Y
     * @param iz integer lattice Z
     * @param fx relative X used by gradients and fade
     * @param fy relative Y used by gradients, possibly displaced
     * @param fz relative Z used by gradients and fade
     * @param fadeY undisplaced relative Y used by the quintic fade
     * @return interpolated double noise
     */
    @DeviceFunction
    static double corners(byte[] permutation, int base, int ix, int iy, int iz,
                          double fx, double fy, double fz, double fadeY) {
        int px = ix & 255, py = iy & 255, pz = iz & 255;
        int a = permutation[base + px] & 255, b = permutation[base + px + 1] & 255;
        int aa = permutation[base + a + py] & 255, ab = permutation[base + a + py + 1] & 255;
        int ba = permutation[base + b + py] & 255, bb = permutation[base + b + py + 1] & 255;
        double v0 = gradient(permutation[base + aa + pz] & 255, fx, fy, fz);
        double v1 = gradient(permutation[base + ba + pz] & 255, fx - 1.0, fy, fz);
        double v2 = gradient(permutation[base + ab + pz] & 255, fx, fy - 1.0, fz);
        double v3 = gradient(permutation[base + bb + pz] & 255, fx - 1.0, fy - 1.0, fz);
        double v4 = gradient(permutation[base + aa + pz + 1] & 255, fx, fy, fz - 1.0);
        double v5 = gradient(permutation[base + ba + pz + 1] & 255, fx - 1.0, fy, fz - 1.0);
        double v6 = gradient(permutation[base + ab + pz + 1] & 255, fx, fy - 1.0, fz - 1.0);
        double v7 = gradient(permutation[base + bb + pz + 1] & 255, fx - 1.0, fy - 1.0, fz - 1.0);
        double sx = fade(fx), sy = fade(fadeY), sz = fade(fz);
        double l0 = lerp(sx, v0, v1), l1 = lerp(sx, v2, v3);
        double l2 = lerp(sx, v4, v5), l3 = lerp(sx, v6, v7);
        return lerp(sz, lerp(sy, l0, l1), lerp(sy, l2, l3));
    }

    /**
     * Evaluates {@code (first(x,y,z) + second(k*x,k*y,k*z)) * valueFactor}, where k is INPUT_FACTOR.
     * Each octave has six doubles: xo, yo, zo, amplitude, inputFactor and octave valueFactor.
     * @param permutation concatenated octave permutation tables, 512 bytes per live octave
     * @param octaves six doubles per live octave, first bank followed by the second
     * @param firstCount number of live octaves in the first bank
     * @param count total number of live octaves
     * @param valueFactor outer NormalNoise normalization factor
     * @param x sample X coordinate
     * @param y sample Y coordinate
     * @param z sample Z coordinate
     * @return FP64 value matching the CPU NoiseSpec operation order
     */
    @DeviceFunction
    public static double normal(byte[] permutation, double[] octaves, int firstCount, int count, double valueFactor,
                                double x, double y, double z) {
        return normal(permutation, 0, octaves, 0, firstCount, count, valueFactor, x, y, z);
    }

    /**
     * Evaluates one NormalNoise spec in shared packed tables.
     * @param permutation concatenated 512-byte permutation tables
     * @param permutationBase byte offset of this spec's first permutation
     * @param octaves six doubles per live octave
     * @param octaveBase double offset of this spec's first octave
     * @param firstCount number of live octaves in the first bank
     * @param count total number of live octaves
     * @param valueFactor outer NormalNoise normalization factor
     * @param x sample X coordinate
     * @param y sample Y coordinate
     * @param z sample Z coordinate
     * @return FP64 value matching the CPU NoiseSpec operation order
     */
    @DeviceFunction
    public static double normal(byte[] permutation, int permutationBase, double[] octaves, int octaveBase,
                                int firstCount, int count, double valueFactor, double x, double y, double z) {
        double first = 0.0;
        for (int i = 0; i < firstCount; i++) {
            int d = octaveBase + i * 6;
            double factor = octaves[d + 4];
            double value = improved(permutation, permutationBase + i * 512, octaves[d], octaves[d + 1], octaves[d + 2],
                wrap(x * factor), wrap(y * factor), wrap(z * factor));
            first += octaves[d + 3] * value * octaves[d + 5];
        }
        double xx = x * INPUT_FACTOR, yy = y * INPUT_FACTOR, zz = z * INPUT_FACTOR;
        double second = 0.0;
        for (int i = firstCount; i < count; i++) {
            int d = octaveBase + i * 6;
            double factor = octaves[d + 4];
            double value = improved(permutation, permutationBase + i * 512, octaves[d], octaves[d + 1], octaves[d + 2],
                wrap(xx * factor), wrap(yy * factor), wrap(zz * factor));
            second += octaves[d + 3] * value * octaves[d + 5];
        }
        return (first + second) * valueFactor;
    }

    /**
     * Evaluates the legacy terrain noise as {@code clampedLerp(minSum/512,maxSum/512,(mainSum/10+1)/2)/128}.
     * Main octaves number eight and each limit bank sixteen; absent octaves still halve the input frequency.
     * @param permutation expanded octave permutations
     * @param data packed five-parameter header and forty four-double octave records
     * @param base header offset in doubles
     * @param bx block X
     * @param by block Y
     * @param bz block Z
     * @return double terrain density with BlendedSpec's exact accumulation and branch order
     */
    @DeviceFunction
    public static double blended(byte[] permutation, double[] data, int base, int bx, int by, int bz) {
        double x = (double) bx * data[base], y = (double) by * data[base + 1], z = (double) bz * data[base];
        double mx = x / data[base + 2], my = y / data[base + 3], mz = z / data[base + 2];
        double scale = data[base + 1] * data[base + 4];
        double mainScale = scale / data[base + 3];
        double main = 0.0, low = 0.0, high = 0.0, frequency = 1.0;
        for (int i = 0; i < 8; i++) {
            int at = base + 5 + i * 4;
            int p = (int) data[at];
            if (p >= 0) {
                main += improvedY(permutation, p, data[at + 1], data[at + 2], data[at + 3],
                    wrap(mx * frequency), wrap(my * frequency), wrap(mz * frequency), mainScale * frequency, my * frequency) / frequency;
            }
            frequency /= 2.0;
        }
        double blend = (main / 10.0 + 1.0) / 2.0;
        int skipLow = blend >= 1.0 ? 1 : 0, skipHigh = blend <= 0.0 ? 1 : 0;
        frequency = 1.0;
        for (int i = 0; i < 16; i++) {
            double wx = wrap(x * frequency), wy = wrap(y * frequency), wz = wrap(z * frequency);
            double quantization = scale * frequency;
            if (skipLow == 0) {
                int at = base + 5 + (8 + i) * 4;
                int p = (int) data[at];
                if (p >= 0) low += improvedY(permutation, p, data[at + 1], data[at + 2], data[at + 3],
                    wx, wy, wz, quantization, y * frequency) / frequency;
            }
            if (skipHigh == 0) {
                int at = base + 5 + (24 + i) * 4;
                int p = (int) data[at];
                if (p >= 0) high += improvedY(permutation, p, data[at + 1], data[at + 2], data[at + 3],
                    wx, wy, wz, quantization, y * frequency) / frequency;
            }
            frequency /= 2.0;
        }
        double lo = low / 512.0, hi = high / 512.0;
        double result;
        if (blend < 0.0) result = lo;
        else if (blend > 1.0) result = hi;
        else result = lo + blend * (hi - lo);
        return result / 128.0;
    }

    /**
     * Mirrors {@code value < low ? low : Math.min(value, high)}, including NaN and signed zero.
     * @param value input density
     * @param low lower bound
     * @param high upper bound
     * @return bounded value, or NaN when required by Java comparisons
     */
    @DeviceFunction
    public static double clamp(double value, double low, double high) {
        return value < low ? low : Math.min(value, high);
    }

    /**
     * Maps {@code t=(value-from)/(to-from)} to {@code low+t*(high-low)}, clamping t to its endpoint branches.
     * @param value input coordinate
     * @param from lower input endpoint
     * @param to upper input endpoint
     * @param low output at t=0
     * @param high output at t=1
     * @return interpolated result with Minecraft's operation order
     */
    @DeviceFunction
    public static double clampedMap(double value, double from, double to, double low, double high) {
        double t = (value - from) / (to - from);
        if (t < 0.0) return low;
        return t > 1.0 ? high : low + t * (high - low);
    }

    /**
     * Selects vanilla spaghetti rarity from the input density, including its NaN final branch.
     * @param value input density
     * @param type1 nonzero for the 3D mapper, zero for the 2D mapper
     * @return finite positive coordinate divisor and result multiplier
     */
    @DeviceFunction
    public static double rarity(double value, int type1) {
        if (type1 != 0) {
            if (value < -0.5) return 0.75;
            if (value < 0.0) return 1.0;
            return value < 0.5 ? 1.5 : 2.0;
        }
        if (value < -0.75) return 0.5;
        if (value < -0.5) return 0.75;
        if (value < 0.5) return 1.0;
        return value < 0.75 ? 2.0 : 3.0;
    }

    /**
     * Extends a spline endpoint as {@code value+derivative*(x-location)}, skipping arithmetic for a zero derivative.
     * @param x input spline coordinate
     * @param location endpoint coordinate
     * @param value evaluated endpoint value
     * @param derivative endpoint slope
     * @return endpoint extension with vanilla binary32 rounding
     */
    @DeviceFunction
    public static float extend(float x, float location, float value, float derivative) {
        return derivative == 0.0f ? value : value + derivative * (x - location);
    }

    /**
     * Evaluates a two-knot CubicSpline with vanilla binary32 arithmetic, including linear extension at either end.
     * Inside the interval: {@code lerp(t,v0,v1) + t*(1-t)*lerp(t,d0*span-(v1-v0),-d1*span+(v1-v0))}.
     * @param x coordinate
     * @param x0 lower knot coordinate
     * @param x1 upper knot coordinate, greater than x0
     * @param v0 value at x0
     * @param v1 value at x1
     * @param d0 derivative at x0
     * @param d1 derivative at x1
     * @return spline value with the vanilla NaN and zero-derivative extension behavior
     */
    @DeviceFunction
    public static float spline(float x, float x0, float x1, float v0, float v1, float d0, float d1) {
        if (x < x0) return d0 == 0.0f ? v0 : v0 + d0 * (x - x0);
        if (!(x < x1)) return d1 == 0.0f ? v1 : v1 + d1 * (x - x1);
        return splineInterval(x, x0, x1, v0, v1, d0, d1);
    }

    /**
     * Evaluates the selected cubic interval without repeating the binary search's endpoint comparisons.
     * <p>{@code t=(x-x0)/(x1-x0)}, {@code a=d0*(x1-x0)-(v1-v0)}, {@code b=-d1*(x1-x0)+(v1-v0)};
     * result is {@code lerp(t,v0,v1)+t*(1-t)*lerp(t,a,b)} with binary32 rounding at every operation.
     * @param x spline coordinate
     * @param x0 first knot location
     * @param x1 next knot location, including duplicate or unordered input as accepted by Minecraft
     * @param v0 evaluated first knot value
     * @param v1 evaluated next knot value
     * @param d0 first knot derivative
     * @param d1 next knot derivative
     * @return cubic interval value, possibly NaN for degenerate input
     */
    @DeviceFunction
    public static float splineInterval(float x, float x0, float x1, float v0, float v1, float d0, float d1) {
        float t = (x - x0) / (x1 - x0);
        float a = d0 * (x1 - x0) - (v1 - v0);
        float b = -d1 * (x1 - x0) + (v1 - v0);
        return (v0 + t * (v1 - v0)) + t * (1.0f - t) * (a + t * (b - a));
    }
}
