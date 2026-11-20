package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Private;

/** Vanilla Xoroshiro128++ positional seeds and draws, using explicit wrapping Java integer arithmetic. */
public final class RngKernel {
    /** Prevents construction of the static device library. */
    private RngKernel() {}

    /**
     * Seeds a private two-long RNG from a positional factory and Mth.getSeed(x,y,z).
     * The hash starts with int-overflowing x*3129871, then long XOR/multiply and arithmetic right shift by 16.
     * @param state private low/high state, length at least two
     * @param low factory low seed
     * @param high factory high seed
     * @param x block X
     * @param y block Y
     * @param z block Z
     */
    @DeviceFunction
    public static void at(@Private long[] state, long low, long high, int x, int y, int z) {
        long hash = (long) (x * 3129871) ^ (long) z * 116129781L ^ (long) y;
        hash = (hash * hash * 42317861L + hash * 11L) >> 16;
        state[0] = hash ^ low; state[1] = high;
        if ((state[0] | state[1]) == 0L) { state[0] = -7046029254386353131L; state[1] = 7640891576956012809L; }
    }

    /**
     * Advances Xoroshiro128++: result=rotl(lo+hi,17)+lo, lo'=rotl(lo,49)^(hi^lo)^((hi^lo)<<21), hi'=rotl(hi^lo,28).
     * @param state private low/high state, updated in place
     * @return next 64 random bits
     */
    @DeviceFunction
    public static long next(@Private long[] state) {
        long lo = state[0], hi = state[1], sum = lo + hi;
        long result = ((sum << 17) | (sum >>> 47)) + lo;
        hi ^= lo;
        state[0] = ((lo << 49) | (lo >>> 15)) ^ hi ^ (hi << 21);
        state[1] = (hi << 28) | (hi >>> 36);
        return result;
    }

    /**
     * Converts the next draw's top 24 bits to a uniform binary32 fraction.
     * @param state private low/high state
     * @return next float in [0,1), computed as {@code (next()>>>40)*2^-24}
     */
    @DeviceFunction
    public static float nextFloat(@Private long[] state) { return (float) (next(state) >>> 40) * 0x1.0p-24f; }

    /**
     * Draws a bounded vanilla integer using Lemire's unsigned multiply and rejection algorithm.
     * For unsigned low 32 bits u of a draw, returns (u*bound)>>>32, rejecting the low product
     * when below (2^32-bound)%bound; rejection removes modulo bias.
     * @param state private low/high state, updated for every draw including rejections
     * @param bound strictly positive exclusive upper bound
     * @return uniform integer in [0,bound)
     */
    @DeviceFunction
    public static int nextInt(@Private long[] state, int bound) {
        long product = (next(state) & 0xffffffffL) * (long) bound;
        long low = product & 0xffffffffL;
        if (low < (long) bound) {
            long threshold = ((long) -bound & 0xffffffffL) % (long) bound;
            while (low < threshold) {
                product = (next(state) & 0xffffffffL) * (long) bound;
                low = product & 0xffffffffL;
            }
        }
        return (int) (product >>> 32);
    }
}
