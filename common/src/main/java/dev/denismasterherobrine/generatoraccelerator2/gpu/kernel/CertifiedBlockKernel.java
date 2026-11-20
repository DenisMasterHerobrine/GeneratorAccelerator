package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel.fluidAt;
import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel.lava;
import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.BlockKernel.similarity;
import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.*;
import com.sixik.gpu.api.types.GlobalIntPtr;

/** Certified block/vein decisions; ambiguous comparisons atomically schedule the existing FP64 cell recheck. */
public final class CertifiedBlockKernel {
    /** Compile-time scratch sizes and reserved beard pair, in floats/bytes. */
    public static int MEMOS, FLAGS, BEARD_BASE;
    /** Dimension and density-cell geometry, in blocks. */
    public static int CW, CH, MIN_Y, HEIGHT;
    /** Root/hoist counts, aquifer cells per chunk and lowest twelve-block grid row. */
    public static int ROOTS, HOISTS, CELLS, MIN_GRID_Y;
    /** Compile-time zero/one policies. */
    public static int PER_CHUNK, BEARD, AQUIFERS, VEINS, FLUID_LAVA, LIQUIDS, WRITE_DENSITY, PERTURB;
    /** Pre-canonical state id to output palette id. */
    public static int[] CANONICAL;

    /** Prevents construction. */
    private CertifiedBlockKernel() {}

    /**
     * Evaluates a linked certified graph root in its own memo/interpolation context.
     *
     * @param root final=0, barrier=1, vein toggle/ridged/gap=2/3/4
     *
     * @param x block X
     * @param y block Y
     * @param z block Z
     *
     * @param permutations noise bytes
     * @param octaves FP64 records
     * @param records certified noise/spline floats
     *
     * @param memo private value/error pairs
     * @param valid private lazy flags
     * @param flat region flat planes
     *
     * @param layout private geometry, uncertainty and reached-beard flags
     * @param hoist block-column values
     *
     * @param corners certified corner values
     * @param errors certified corner errors/masks
     *
     * @return packed value/error floats
     */
    @Extern @DeviceFunction
    public static long value(int root, int x, int y, int z, byte[] permutations, double[] octaves, float[] records,
                             @Private float[] memo, @Private byte[] valid, double[] flat, @Private int[] layout,
                             double[] hoist, float[] corners, float[] errors) { return 0L; }

    /**
     * @param t exact weight
     * @param a first value
     * @param b second value
     * @return a+t*(b-a), without contraction */
    @DeviceFunction
    public static float lerp(float t, float a, float b) { return a + t * (b - a); }

    /**
     * @param t exact weight
     * @param a first value
     * @param b second value
     * @return lerp value and its own rounding allowance */
    @DeviceFunction
    public static long roundLerp(float t, float a, float b) {
        float d = b - a, m = t * d, v = a + m;
        return pair(v, rnd(d) * Math.abs(t) + rnd(m) + rnd(v));
    }

    /**
     * Interpolates corner values in X/Y/Z (BLOCK) or Y/X/Z (VEIN) order. Corner errors always use X/Y/Z weights.
     * Error = convex interpolation of corner errors + sum of seven lerp rounding allowances.
     * Negative errors encode a reason mask; the largest such reason is ORed with bit 512 into layout[5].
     *
     * @param corners value planes
     * @param errors error/mask planes
     * @param layout private geometry at 12..15 and uncertainty at 5
     *
     * @param root root plane
     * @param dx X fraction
     * @param dy Y fraction
     * @param dz Z fraction
     *
     * @param vein one for Y/X/Z, zero for X/Y/Z
     *
     * @return packed interpolated value/error
     */
    @DeviceFunction
    public static long interpolate(float[] corners, float[] errors, @Private int[] layout, int root, float dx, float dy, float dz, int vein) {
        int p = layout[12] + root * layout[13], sx = layout[14], sz = layout[15];
        long a, b, c, d;
        if (vein != 0) {
            a = roundLerp(dy, corners[p], corners[p + 1]); b = roundLerp(dy, corners[p + sx], corners[p + sx + 1]);
            c = roundLerp(dy, corners[p + sz], corners[p + sz + 1]); d = roundLerp(dy, corners[p + sx + sz], corners[p + sx + sz + 1]);
        } else {
            a = roundLerp(dx, corners[p], corners[p + sx]); b = roundLerp(dx, corners[p + 1], corners[p + sx + 1]);
            c = roundLerp(dx, corners[p + sz], corners[p + sx + sz]); d = roundLerp(dx, corners[p + sz + 1], corners[p + sx + sz + 1]);
        }
        float r = 0.0f; r += lo(a); r += lo(b); r += lo(c); r += lo(d);
        long low = roundLerp(vein != 0 ? dx : dy, hi(a), hi(b)), high = roundLerp(vein != 0 ? dx : dy, hi(c), hi(d));
        r += lo(low); r += lo(high); long out = roundLerp(dz, hi(low), hi(high)); r += lo(out);
        float e0 = errors[p], e1 = errors[p + sx], e2 = errors[p + 1], e3 = errors[p + sx + 1];
        float e4 = errors[p + sz], e5 = errors[p + sx + sz], e6 = errors[p + sz + 1], e7 = errors[p + sx + sz + 1];
        float min = Math.min(Math.min(Math.min(e0, e1), Math.min(e2, e3)), Math.min(Math.min(e4, e5), Math.min(e6, e7))), error;
        if (min < 0.0f) {
            layout[5] |= 512 | (int) -min;
            error = Math.max(Math.max(Math.max(e0, e1), Math.max(e2, e3)), Math.max(Math.max(e4, e5), Math.max(e6, e7)));
        } else error = lerp(dz, lerp(dy, lerp(dx, e0, e1), lerp(dx, e2, e3)), lerp(dy, lerp(dx, e4, e5), lerp(dx, e6, e7)));
        return pair(hi(out), error + r);
    }

    /**
     * @param margin comparison's signed margin
     * @param error propagated absolute error
     * @return whether rounding/error could flip its sign */
    @DeviceFunction
    public static boolean close(double margin, double error) { return Math.abs(margin) <= error + 1e-12 * Math.abs(margin) + 1e-300; }

    /**
     * Decides blocks and records each uncertain cell once with CAS, even when the bounded recheck list overflows.
     *
     * @param permutations noise bytes
     * @param octaves noise records
     * @param records certified records
     * @param flat flat planes
     *
     * @param corners corner values
     * @param errors corner errors
     * @param hoist block hoists
     * @param output decided bytes
     *
     * @param density optional region-indexed triples (value,bound,raw reason bits)
     *
     * @param listed active region indices
     * @param cells aquifer statuses
     * @param pieces structure pieces
     * @param junctions junctions
     *
     * @param index structure metadata
     * @param beardKernel Gaussian table
     * @param enhanced enhanced adaptations
     * @param liquids liquid-region entries
     *
     * @param flags per-cell CAS flags
     * @param recheck bounded cell list
     * @param counts cell/corner counts followed by ten reason counters
     *
     * @param levels per-region-chunk maximum fluid levels
     *
     * @param qx0 flat quart X
     * @param qz0 flat quart Z
     * @param nqx flat width
     * @param nqz flat depth
     *
     * @param bx0 region block X
     * @param bz0 region block Z
     * @param ncz shared corner depth
     * @param ncy vertical corner count
     *
     * @param side square region side
     * @param count listed chunks
     * @param oreLo ore seed low
     * @param oreHi ore seed high
     *
     * @param capacity logical recheck capacity
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void block(byte[] permutations, double[] octaves, float[] records, double[] flat, float[] corners, float[] errors,
                             double[] hoist, byte[] output, float[] density, int[] listed, int[] cells, int[] pieces, int[] junctions,
                             int[] index, float[] beardKernel, int[] enhanced, int[] liquids, int[] flags, int[] recheck, int[] counts, int[] levels,
                             int qx0, int qz0, int nqx, int nqz, int bx0, int bz0, int ncz, int ncy, int side, int count, long oreLo, long oreHi, int capacity) {
        int g = Gpu.getGlobalId(0); if (g >= count * 256 * HEIGHT) return;
        int li = g / (256 * HEIGHT), localY = g % HEIGHT, t = (g % (256 * HEIGHT)) / HEIGHT, localZ = t & 15, localX = t >> 4;
        int chunk = listed[li], rx = chunk / side * 16 + localX, rz = chunk % side * 16 + localZ;
        int x = bx0 + rx, y = MIN_Y + localY, z = bz0 + rz, width = 16 / CW + 1;
        float[] memo = new float[MEMOS]; byte[] valid = new byte[FLAGS]; int[] layout = new int[17];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz;
        if (PER_CHUNK != 0) {
            layout[12] = li * ROOTS * width * width * ncy + ((localX / CW) * width + localZ / CW) * ncy + localY / CH;
            layout[13] = width * width * ncy; layout[14] = width * ncy;
        } else {
            layout[12] = ((rx / CW) * ncz + rz / CW) * ncy + localY / CH;
            layout[13] = ncz * ncz * ncy; layout[14] = ncz * ncy;
        }
        layout[15] = ncy;
        for (int h = 0; h < HOISTS; h++) {
            long v = rounded(hoist[(rx * (side * 16) + rz) * HOISTS + h]); memo[BEARD_BASE + 2 + h * 2] = hi(v); memo[BEARD_BASE + 3 + h * 2] = lo(v);
        }
        if (BEARD != 0) {
            long v = rounded(BeardKernel.density(pieces, junctions, index, beardKernel, enhanced, li, x, y, z)); memo[BEARD_BASE] = hi(v); memo[BEARD_BASE + 1] = lo(v);
        }
        long evaluated = value(0, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
        float d = hi(evaluated), ed = lo(evaluated); if (!(ed < 1e30f)) layout[5] |= 2;
        if (PERTURB != 0) d += ((localY & 1) != 0 ? 0.999f : -0.999f) * ed;
        int di = 3 * (chunk * 256 * HEIGHT + (localX * 16 + localZ) * HEIGHT + localY);
        if (WRITE_DENSITY != 0) { density[di] = d; density[di + 1] = layout[5] != 0 ? Float.POSITIVE_INFINITY : safe(ed); }
        if (close((double) d, (double) safe(ed))) layout[5] |= 2;
        int result;
        if (AQUIFERS != 0) {
            int lq = 0; if (LIQUIDS != 0 && liquids[li * 257] != Integer.MIN_VALUE && y <= liquids[li * 257]) lq = 1;
            result = aquifer(d, safe(ed), cells, chunk * CELLS, bx0 / 16 + chunk / side, bz0 / 16 + chunk % side, levels[chunk], lq,
                x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
        } else result = d > 0.0f ? 255 : fluidAt(y);
        int id = result & 255, update = result & 256;
        if (LIQUIDS != 0 && liquids[li * 257] != Integer.MIN_VALUE && id != 255 && y <= liquids[li * 257]) {
            int entry = liquids[li * 257 + 1 + localX * 16 + localZ], liquid = entry & 255, keep = 0;
            if (liquid == 255) id = 255;
            else {
                if (id == 0 && (entry & 1024) != 0) keep = 1;
                if (id == 2 && (entry & 256) != 0) keep = 1;
                if (id == 3 && (entry & 512) != 0) keep = 1;
                if (keep == 0) id = liquid;
            }
        }
        if (id == 255) {
            if (VEINS != 0) {
                for (int i = 0; i < FLAGS; i++) valid[i] = 0;
                id = vein(oreLo, oreHi, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
            }
            if (id == 255) id = 1;
        }
        if (layout[16] != 0) {
            int fluid = 0; if (id == 2) fluid = 1; if (id == 3) fluid = 1;
            if (fluid != 0 && BeardKernel.overrides(pieces, index, enhanced, li, x, y, z) != 0) id = index[li * 8 + 5];
        }
        int uncertainty = layout[5]; if (WRITE_DENSITY != 0) density[di + 2] = Float.intBitsToFloat(uncertainty);
        if (uncertainty != 0) {
            int ci = ((li * (16 / CW) + localX / CW) * (16 / CW) + localZ / CW) * (HEIGHT / CH) + localY / CH;
            if (Gpu.atomicCmpxchg(GlobalIntPtr.of(flags, ci), 0, 1) == 0) {
                int at = Gpu.atomicAdd(GlobalIntPtr.of(counts, 0), 1); if (at < capacity) recheck[at] = ci;
                for (int reason = 0; reason < 10; reason++) if (((uncertainty >> reason) & 1) != 0) Gpu.atomicAdd(GlobalIntPtr.of(counts, 2 + reason), 1);
            }
        }
        output[g] = (byte) (CANONICAL[id] | (update >> 1));
    }

    /**
     * Keeps vanilla nearest-centre tie order and lazy pressure evaluation; error only affects uncertainty bits.
     *
     * @param d density
     * @param ed safe density error
     * @param cells packed statuses
     * @param base chunk base in cells
     *
     * @param cx chunk X
     * @param cz chunk Z
     * @param maximum maximum fluid level
     * @param liquid active liquid-region override
     *
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations noise bytes
     * @param octaves noise records
     *
     * @param records certified records
     * @param memo private pairs
     * @param valid private memo flags
     * @param flat flat planes
     *
     * @param layout private context
     * @param hoist block hoists
     * @param corners values
     * @param errors error planes
     *
     * @return state id in low byte and update bit at 8; 255 denotes solid
     */
    @DeviceFunction
    public static int aquifer(double d, double ed, int[] cells, int base, int cx, int cz, int maximum, int liquid, int x, int y, int z,
                               byte[] permutations, double[] octaves, float[] records, @Private float[] memo, @Private byte[] valid,
                               double[] flat, @Private int[] layout, double[] hoist, float[] corners, float[] errors) {
        if (d > 0.0) return 255;
        if (lava(fluidAt(y))) return 3;
        if (liquid == 0 && y >= maximum + 6) return 0;
        int gx = Math.floorDiv(x - 5, 16), gy = Math.floorDiv(y + 1, 12), gz = Math.floorDiv(z - 5, 16);
        int distance1 = Integer.MAX_VALUE, distance2 = Integer.MAX_VALUE, distance3 = Integer.MAX_VALUE, a = 0, b = 0, c = 0;
        for (int dx = 0; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = 0; dz <= 1; dz++) {
            int cell = ((gy + dy - MIN_GRID_Y) * 3 + gz + dz - (cz - 1)) * 3 + gx + dx - (cx - 1), at = (base + cell) * 5;
            int ex = cells[at] - x, ey = cells[at + 1] - y, ez = cells[at + 2] - z, distance = ex * ex + ey * ey + ez * ez;
            if (distance1 >= distance) { c = b; b = a; a = cell; distance3 = distance2; distance2 = distance1; distance1 = distance; }
            else if (distance2 >= distance) { c = b; b = cell; distance3 = distance2; distance2 = distance; }
            else if (distance3 >= distance) { c = cell; distance3 = distance; }
        }
        a = (base + a) * 5; b = (base + b) * 5; c = (base + c) * 5;
        int id = y < cells[a + 3] ? cells[a + 4] : 0; double ab = similarity(distance1, distance2);
        if (ab <= 0.0) return id | (ab >= similarity(100, 144) ? 256 : 0);
        if (FLUID_LAVA == 0 && id == 2 && lava(fluidAt(y - 1))) return id | 256;
        // Separate output slots prevent v0.3.0 CSE from reusing an earlier helper's private error load.
        double[] cache = new double[5]; cache[0] = Double.NaN;
        double p = ab * pressure(cells, a, b, y, cache, 2, x, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
        if (close(d + p, ed + ab * cache[2])) layout[5] |= 4; if (d + p > 0.0) return 255;
        double ac = similarity(distance1, distance3);
        if (ac > 0.0) {
            p = ab * ac * pressure(cells, a, c, y, cache, 3, x, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
            if (close(d + p, ed + ab * ac * cache[3])) layout[5] |= 4; if (d + p > 0.0) return 255;
        }
        double bc = similarity(distance2, distance3);
        if (bc > 0.0) {
            p = ab * bc * pressure(cells, b, c, y, cache, 4, x, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
            if (close(d + p, ed + ab * bc * cache[4])) layout[5] |= 4; if (d + p > 0.0) return 255;
        }
        return id | 256;
    }

    /**
     * Evaluates pressure = 2*(barrier+heightPressure), and propagates twice the barrier's safe bound when read.
     *
     * @param cells statuses
     * @param a first int offset
     * @param b second int offset
     * @param y block Y
     *
     * @param cache private barrier value/error at 0/1 and pressure output errors at 2..4
     * @param errorSlot pressure error output slot
     *
     * @param x block X
     * @param z block Z
     * @param permutations noise bytes
     * @param octaves noise records
     * @param records certified records
     *
     * @param memo private pairs
     * @param valid private flags
     * @param flat flat planes
     * @param layout context
     * @param hoist hoists
     *
     * @param corners corner values
     * @param errors corner errors
     *
     * @return FP64 pressure
     */
    @DeviceFunction
    public static double pressure(int[] cells, int a, int b, int y, @Private double[] cache, int errorSlot, int x, int z,
                                  byte[] permutations, double[] octaves, float[] records, @Private float[] memo, @Private byte[] valid,
                                  double[] flat, @Private int[] layout, double[] hoist, float[] corners, float[] errors) {
        cache[errorSlot] = 0.0;
        int ia = y < cells[a + 3] ? cells[a + 4] : 0, ib = y < cells[b + 3] ? cells[b + 4] : 0;
        if ((lava(ia) && FLUID_LAVA == 0 && ib == 2) || (FLUID_LAVA == 0 && ia == 2 && lava(ib))) return 2.0;
        int j = Math.abs(cells[a + 3] - cells[b + 3]); if (j == 0) return 0.0;
        double centre = 0.5 * (double) (cells[a + 3] + cells[b + 3]), dy = (double) y + 0.5 - centre;
        double distance = (double) j / 2.0 - Math.abs(dy), q;
        if (dy > 0.0) { double v = 0.0 + distance; q = v > 0.0 ? v / 1.5 : v / 2.5; }
        else { double v = 3.0 + distance; q = v > 0.0 ? v / 3.0 : v / 10.0; }
        double noise = 0.0;
        if (!(q < -2.0) && !(q > 2.0)) {
            if (cache[0] != cache[0]) {
                long v = value(1, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
                cache[0] = (double) hi(v); cache[1] = (double) safe(lo(v)); if (!(lo(v) < 1e30f)) layout[5] |= 4;
            }
            noise = cache[0]; cache[errorSlot] = 2.0 * cache[1];
        }
        return 2.0 * (noise + q);
    }

    /**
     * Preserves ore RNG draw order while flagging every threshold within its propagated error.
     *
     * @param seedLo ore seed low
     * @param seedHi ore seed high
     * @param x block X
     * @param y block Y
     * @param z block Z
     *
     * @param permutations noise bytes
     * @param octaves noise records
     * @param records certified records
     * @param memo private pairs
     *
     * @param valid private flags
     * @param flat flat planes
     * @param layout context
     * @param hoist hoists
     * @param corners corner values
     * @param errors errors
     *
     * @return ore/filler id or 255
     */
    @DeviceFunction
    public static int vein(long seedLo, long seedHi, int x, int y, int z, byte[] permutations, double[] octaves, float[] records,
                           @Private float[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] hoist, float[] corners, float[] errors) {
        long v = value(2, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
        double toggle = (double) hi(v), error = (double) safe(lo(v)); if (!(lo(v) < 1e30f)) layout[5] |= 8;
        int admitted = 0; if (y >= 0 && y <= 50) admitted = 1; if (y >= -60 && y <= -8) admitted = 1;
        if (close(toggle, error) && admitted != 0) layout[5] |= 8;
        boolean copper = toggle > 0.0; int upper = (copper ? 50 : -8) - y, lower = y - (copper ? 0 : -60);
        if (lower < 0 || upper < 0) return 255;
        double magnitude = Math.abs(toggle), edge = NoiseKernel.clampedMap(Math.min(upper, lower), 0.0, 20.0, -0.2, 0.0);
        if (close(magnitude + edge - (double) 0.4f, error)) layout[5] |= 16;
        if (magnitude + edge < (double) 0.4f) return 255;
        long[] random = new long[2]; RngKernel.at(random, seedLo, seedHi, x, y, z); if (RngKernel.nextFloat(random) > 0.7f) return 255;
        long ridged = value(3, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
        if (!(lo(ridged) < 1e30f)) layout[5] |= 32; if (close((double) hi(ridged), (double) safe(lo(ridged)))) layout[5] |= 32;
        if ((double) hi(ridged) >= 0.0) return 255;
        double chance = NoiseKernel.clampedMap(magnitude, (double) 0.4f, (double) 0.6f, (double) 0.1f, (double) 0.3f), draw = (double) RngKernel.nextFloat(random);
        if (close(draw - chance, error * 1.0001)) layout[5] |= 64;
        if (draw < chance) {
            long gap = value(4, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, corners, errors);
            if (!(lo(gap) < 1e30f)) layout[5] |= 128; if (close((double) hi(gap) + 0.30000001192092896, (double) safe(lo(gap)))) layout[5] |= 128;
            if ((double) hi(gap) > (double) -0.3f) return RngKernel.nextFloat(random) < 0.02f ? (copper ? 5 : 8) : (copper ? 4 : 7);
        }
        return copper ? 6 : 9;
    }
}
