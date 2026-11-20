package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Local;
import com.sixik.gpu.api.annotations.Private;
import com.sixik.gpu.api.annotations.WorkGroup;
import com.sixik.gpu.api.types.GlobalIntPtr;
import com.sixik.gpu.api.enums.InlinePolicy;

/** Primitive surface column walk, biome zoom and rule predicates. Arithmetic follows SurfaceEval and the legacy GPU form. */
public final class SurfaceBuildKernel {
    /** Dimension-specialized column-noise count, supplied through Bindings.constant before frontend lowering. */
    public static int SLOTS;
    /** Complete private noise scratch length, bound separately because frontend array sizes require a single constant. */
    public static int SCRATCH_SIZE;
    /** Prevents construction. */
    private SurfaceBuildKernel() {}

    /**
     * Entry linked to the dimension's generated Java bytecode rule tree.
     * @param perm noise permutations
     * @param oct noise octave records
     * @param cfg primitive layout and noise descriptors
     * @param factors noise normalizations and simplex factors
     * @param sp seed-dependent surface table
     * @param kind per-state air/fluid/solid kind
     * @param blocks live block ids
     * @param tops input heightmap
     * @param win quart biome window
     * @param ctx private block context: X,Y,Z,lx,lz,chunk,depth,minSurface,stoneAbove,water,lazyBiome,columnBase,wqx,wqz
     * @param noise cached column samples followed by readiness flags
     * @return state id or -1 to leave the block unchanged
     */
    @Extern @DeviceFunction
    public static int apply(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                            int[] tops, char[] win, @Private int[] ctx, @Private double[] noise) { return -1; }

    /** Work-items per column. Each walks one slice of the column's y range. */
    public static final int LANES = 64;

    /**
     * Builds independent columns, retaining the original air/extension fallback flags. One work-group of {@link #LANES} per column:
     * a single work-item per column walked up to 384 blocks in a row, so a batch of a few chunks kept about one warp per compute
     * unit busy and the kernel took most of the surface's device time. Each work-item now takes a slice of the column from the top
     * down. The walk's state at a slice's top (stone above since the last air, the water's height) comes from the slices above it:
     * each slice sums itself up, and a work-item folds the sums of the slices above its own. The walk and the rules read the
     * snapshot taken before the surface, which is what the single walk read too: it read each block before writing it, and the
     * blocks below it before writing them.
     * @param perm noise permutations
     * @param oct noise octave records
     * @param cfg layout and noise descriptors
     * @param factors noise and simplex factors
     * @param sp seed-dependent predicates, bands, permutations and seeds
     * @param kind per-state kind
     * @param blocks live ids in chunk/X/Z/Y order, written
     * @param before the ids before the surface, same order, read
     * @param tops input first-available height per column
     * @param win quart biome windows
     * @param cpar eight ints per chunk: chunk X/Z and four preliminary heights
     * @param flags CPU-fallback bits per chunk
     * @param chunks active chunk count
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    @WorkGroup(x = LANES)
    public static void build(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks, char[] before,
                             int[] tops, char[] win, int[] cpar, int[] flags, int chunks) {
        int g = Gpu.getGroupId(0), lane = Gpu.getLocalId(0);
        @Local int[] column = new int[3];
        @Local int[] resets = new int[LANES];
        @Local int[] solids = new int[LANES];
        @Local int[] waters = new int[LANES];
        int li = g >> 8, col = g & 255, lx = col >> 4, lz = col & 15, cp = li * 8;
        int x = cpar[cp] * 16 + lx, z = cpar[cp + 1] * 16 + lz, height = cfg[0], minY = cfg[1];
        int[] ctx = new int[14];
        ctx[0] = x; ctx[2] = z; ctx[3] = lx; ctx[4] = lz; ctx[5] = li;
        ctx[11] = g * height; ctx[12] = cpar[cp] * 4 - 1; ctx[13] = cpar[cp + 1] * 4 - 1;
        int top = tops[g];
        if (lane == 0) {
            // the column's own values, once: whether the CPU builds it, the surface depth and the preliminary surface
            int hb = zoom(sp, cfg, win, ctx, x, top, z);
            if ((sp[cfg[7] + hb * 2] & 3) != 0) {
                column[0] = 1;
                Gpu.atomicOr(GlobalIntPtr.of(flags, li), 1);
            } else {
                double sn = sample(perm, oct, cfg, factors, cfg[13], x, 0.0, z);
                long[] rng = new long[2];
                RngKernel.at(rng, seed(sp, cfg[10] + 2), seed(sp, cfg[10] + 4), x, 0, z);
                double ndv = (double) (RngKernel.next(rng) >>> 11) * (double) 1.110223E-16f;
                int depth = (int) (sn * 2.75 + 3.0 + ndv * 0.25);
                double dx = (double) ((float) (x & 15) / 16.0f), dz = (double) ((float) (z & 15) / 16.0f);
                double a = (double) cpar[cp + 2] + dx * ((double) cpar[cp + 3] - (double) cpar[cp + 2]);
                double b = (double) cpar[cp + 4] + dx * ((double) cpar[cp + 5] - (double) cpar[cp + 4]);
                column[0] = 0;
                column[1] = depth;
                column[2] = NoiseKernel.floor(a + dz * (b - a)) + depth - 8;
            }
        }
        // this work-item's slice [lo, hi] of [minY, top], from the top down
        int span = Math.max(top - minY + 1, 0), step = (span + LANES - 1) / LANES;
        int hi = top - lane * step, lo = Math.max(hi - step + 1, minY);
        // the slice's sum: whether it holds air, the stone after its last air, the height of the first water after it
        int reset = 0, count = 0, water = Integer.MIN_VALUE;
        for (int y = hi; y >= lo; y--) {
            int id = y < minY + height ? before[g * height + y - minY] : 0;
            int k = kind[id];
            if (k == 0) { reset = 1; count = 0; water = Integer.MIN_VALUE; }
            else if (k == 1) { if (water == Integer.MIN_VALUE) water = y + 1; }
            else count++;
        }
        resets[lane] = reset; solids[lane] = count; waters[lane] = water;
        Gpu.barrier();
        if (Gpu.assumeUniform(column[0]) != 0) return;
        ctx[6] = column[1];
        ctx[7] = column[2];
        int above = 0;
        water = Integer.MIN_VALUE;
        for (int j = 0; j < lane; j++) {
            if (resets[j] != 0) { above = solids[j]; water = waters[j]; }
            else { above += solids[j]; if (water == Integer.MIN_VALUE) water = waters[j]; }
        }
        double[] noise = new double[SCRATCH_SIZE];
        for (int i = 0; i < SLOTS + 2; i++) noise[SLOTS + 2 + i] = 0.0;
        for (int y = hi; y >= lo; y--) {
            int id = y < minY + height ? before[g * height + y - minY] : 0;
            int k = kind[id];
            if (k == 0) { above = 0; water = Integer.MIN_VALUE; }
            else if (k == 1) { if (water == Integer.MIN_VALUE) water = y + 1; }
            else {
                above++;
                if (id == cfg[4]) {
                    ctx[1] = y; ctx[8] = above; ctx[9] = water;
                    ctx[10] = -1;
                    int state = apply(perm, oct, cfg, factors, sp, kind, before, tops, win, ctx, noise);
                    if (state >= 0) {
                        blocks[g * height + y - minY] = (char) state;
                        if (kind[state] == 0) Gpu.atomicOr(GlobalIntPtr.of(flags, li), 2);
                    }
                }
            }
        }
    }

    /** @param sp surface int table
     * @param at low word offset
     * @return signed long assembled from low and high words
     */
    @DeviceFunction
    public static long seed(int[] sp, int at) { return (sp[at] & 0xffffffffL) | ((long) sp[at + 1] << 32); }

    /** @param a previous LCG state
     * @param b salt or coordinate
     * @return wrapping biome zoom LCG state
     */
    @DeviceFunction
    public static long lcg(long a, long b) { return a * (a * 6364136223846793005L + 1442695040888963407L) + b; }

    /** @param h biome zoom hash
     * @return zoom offset, {@code (((h>>24)&1023)/1024.0-0.5)*0.9}
     */
    @DeviceFunction
    public static double fiddle(long h) { return ((double) ((h >> 24) & 1023L) / 1024.0 - 0.5) * 0.9; }

    /** @param sp seed table
     * @param cfg layout
     * @param win chunk windows
     * @param ctx private column context
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @return nearest jittered quart biome id, with vertical window clamping
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static int zoom(int[] sp, int[] cfg, char[] win, @Private int[] ctx, int x, int y, int z) {
        int i = x - 2, j = y - 2, k = z - 2, qx = i >> 2, qy = j >> 2, qz = k >> 2;
        // The answer is one of the eight quarts around the block. When they all hold the same biome, that is the answer, and the
        // hashes and fp64 distances are not needed. Most blocks are inside one biome.
        int lo = cfg[1] >> 2, hi = lo + cfg[2] - 1, base = ctx[5] * cfg[3];
        int y0 = Math.max(lo, Math.min(qy, hi)) - lo, y1 = Math.max(lo, Math.min(qy + 1, hi)) - lo;
        int x0 = qx - ctx[12], z0 = qz - ctx[13];
        int first = win[base + (y0 * 6 + z0) * 6 + x0];
        if (win[base + (y0 * 6 + z0) * 6 + x0 + 1] == first && win[base + (y0 * 6 + z0 + 1) * 6 + x0] == first
            && win[base + (y0 * 6 + z0 + 1) * 6 + x0 + 1] == first && win[base + (y1 * 6 + z0) * 6 + x0] == first
            && win[base + (y1 * 6 + z0) * 6 + x0 + 1] == first && win[base + (y1 * 6 + z0 + 1) * 6 + x0] == first
            && win[base + (y1 * 6 + z0 + 1) * 6 + x0 + 1] == first) {
            return first;
        }
        double dx = (double) (i & 3) / 4.0, dy = (double) (j & 3) / 4.0, dz = (double) (k & 3) / 4.0;
        double best = Double.POSITIVE_INFINITY;
        int winner = 0;
        long zs = seed(sp, cfg[10]);
        for (int n = 0; n < 8; n++) {
            int xx = qx + ((n >> 2) & 1), yy = qy + ((n >> 1) & 1), zz = qz + (n & 1);
            long h = lcg(zs, xx); h = lcg(h, yy); h = lcg(h, zz);
            h = lcg(h, xx); h = lcg(h, yy); h = lcg(h, zz);
            double fx = fiddle(h); h = lcg(h, zs); double fy = fiddle(h); h = lcg(h, zs); double fz = fiddle(h);
            double a = dz - (double) (n & 1) + fz;
            double b = dy - (double) ((n >> 1) & 1) + fy;
            double c = dx - (double) ((n >> 2) & 1) + fx;
            double distance = a * a + b * b + c * c;
            if (best > distance) { best = distance; winner = n; }
        }
        int yy = qy + ((winner >> 1) & 1);
        yy = Math.max(lo, Math.min(yy, hi));
        int xx = qx + ((winner >> 2) & 1) - ctx[12], zz = qz + (winner & 1) - ctx[13];
        return win[ctx[5] * cfg[3] + ((yy - lo) * 6 + zz) * 6 + xx];
    }

    /** @param perm packed noise permutations
     * @param oct octave records
     * @param cfg descriptor offsets
     * @param factors normalization factors
     * @param spec noise index
     * @param x X coordinate
     * @param y Y coordinate
     * @param z Z coordinate
     * @return NormalNoise value in vanilla FP64 order
     */
    @DeviceFunction
    public static double sample(byte[] perm, double[] oct, int[] cfg, double[] factors, int spec, double x, double y, double z) {
        int b = cfg[20] + spec * 4;
        return NoiseKernel.normal(perm, cfg[b], oct, cfg[b + 1], cfg[b + 2], cfg[b + 3], factors[spec], x, y, z);
    }

    /**
     * Reads or lazily fills one column-only noise slot; readiness uses the second half of the same private scratch.
     * @param perm noise permutations
     * @param oct octave data
     * @param cfg dimension layout
     * @param factors normalization factors
     * @param ctx private column context
     * @param noise private samples and readiness flags
     * @param slot column sample slot
     * @param spec noise descriptor index
     * @return cached FP64 value
     */
    @DeviceFunction
    public static double columnNoise(byte[] perm, double[] oct, int[] cfg, double[] factors, @Private int[] ctx,
                                     @Private double[] noise, int slot, int spec) {
        if (noise[SLOTS + 2 + slot] == 0.0) {
            double value = sample(perm, oct, cfg, factors, spec, ctx[0], 0.0, ctx[2]);
            noise[slot] = value;
            noise[SLOTS + 2 + slot] = 1.0;
            return value;
        }
        return noise[slot];
    }

    /** @param sp surface data
     * @param cfg dimension layout
     * @param win chunk biome windows
     * @param ctx private block context, biome slot initially -1
     * @return block biome, zoomed only when a rule asks for it
     */
    @DeviceFunction
    public static int biome(int[] sp, int[] cfg, char[] win, @Private int[] ctx) {
        if (ctx[10] < 0) {
            int result = zoom(sp, cfg, win, ctx, ctx[0], ctx[1], ctx[2]);
            ctx[10] = result;
            return result;
        }
        return ctx[10];
    }

    /** @param sp surface table
     * @param cfg primitive layout
     * @param factors normalization and simplex factors
     * @param type temperature noise kind in [0,2]
     * @param x X coordinate
     * @param z Z coordinate
     * @return PerlinSimplexNoise sum in original octave order
     */
    @DeviceFunction
    public static double simplex(int[] sp, int[] cfg, double[] factors, int type, double x, double z) {
        int head = cfg[19] + type * 2, count = cfg[head], offsets = cfg[head + 1];
        double input = factors[cfg[22] + type * 2], value = factors[cfg[22] + type * 2 + 1], sum = 0.0;
        for (int i = 0; i < count; i++) {
            int p = cfg[offsets + i];
            if (p >= 0) sum += simplexValue(sp, p, x * input + 0.0, z * input + 0.0) * value;
            input /= 2.0; value *= 2.0;
        }
        return sum;
    }

    /** @param p permutation table
     * @param base first permutation int
     * @param x X sample coordinate
     * @param y Y sample coordinate
     * @return vanilla two-dimensional simplex value
     */
    @DeviceFunction
    public static double simplexValue(int[] p, int base, double x, double y) {
        double skew = (x + y) * 0.3660254037844386;
        int i = NoiseKernel.floor(x + skew), j = NoiseKernel.floor(y + skew);
        double unskew = (double) (i + j) * 0.21132486540518713;
        double dx = x - ((double) i - unskew), dy = y - ((double) j - unskew);
        int k = dx > dy ? 1 : 0, l = dx > dy ? 0 : 1, ii = i & 255, jj = j & 255;
        int g0 = p[base + ((ii + p[base + jj]) & 255)] % 12;
        int g1 = p[base + ((ii + k + p[base + ((jj + l) & 255)]) & 255)] % 12;
        int g2 = p[base + ((ii + 1 + p[base + ((jj + 1) & 255)]) & 255)] % 12;
        double a = corner(g0, dx, dy);
        double b = corner(g1, dx - (double) k + 0.21132486540518713, dy - (double) l + 0.21132486540518713);
        double c = corner(g2, dx - 1.0 + 2.0 * 0.21132486540518713, dy - 1.0 + 2.0 * 0.21132486540518713);
        return 70.0 * (a + b + c);
    }

    /** @param g simplex gradient id in [0,11]
     * @param x relative X
     * @param y relative Y
     * @return fourth-power radial falloff times gradient dot product
     */
    @DeviceFunction
    static double corner(int g, double x, double y) {
        double radius = 0.5 - x * x - y * y - 0.0 * 0.0;
        if (radius < 0.0) return 0.0;
        int gx = g < 8 ? ((g & 1) == 0 ? 1 : -1) : 0;
        int gy = g < 4 ? ((g & 2) == 0 ? 1 : -1) : g < 8 ? 0 : ((g & 1) == 0 ? 1 : -1);
        int gz = g < 4 ? 0 : ((g & 2) == 0 ? 1 : -1);
        radius *= radius;
        return radius * radius * ((double) gx * x + (double) gy * y + (double) gz * 0.0);
    }

    /** Implements Java's tie-toward-positive-infinity rounding, including saturating conversion of exceptional doubles.
     * @param value arbitrary double
     * @return Math.round-compatible long
     */
    @DeviceFunction
    public static long round(double value) {
        long bits = Double.doubleToRawLongBits(value);
        long exponent = (bits & 0x7ff0000000000000L) >> 52;
        long shift = 1074L - exponent;
        if ((shift & -64L) == 0) {
            long significand = (bits & 0x000fffffffffffffL) | 0x0010000000000000L;
            if (bits < 0) significand = -significand;
            return ((significand >> shift) + 1L) >> 1;
        }
        return (long) value;
    }

    /** @param sp surface table
     * @param cfg primitive layout
     * @param factors simplex factors
     * @param win quart biome windows
     * @param ctx block context
     * @return vanilla coldEnoughToSnow, including FROZEN modifier and Tectonic snow offset
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static boolean cold(int[] sp, int[] cfg, double[] factors, char[] win, @Private int[] ctx) {
        int info = cfg[7] + biome(sp, cfg, win, ctx) * 2, x = ctx[0], z = ctx[2];
        float f = Float.intBitsToFloat(sp[info + 1]);
        if ((sp[info] & 4) != 0) {
            double a = simplex(sp, cfg, factors, 1, x * 0.05, z * 0.05) * 7.0;
            double b = simplex(sp, cfg, factors, 2, x * 0.2, z * 0.2);
            if (a + b < 0.3 && simplex(sp, cfg, factors, 2, x * 0.09, z * 0.09) < 0.8) f = 0.2f;
        }
        int y = ctx[1] - sp[cfg[11]];
        float t = f;
        if (y > 80) {
            float v = (float) (simplex(sp, cfg, factors, 0, (double) ((float) x / 8.0f), (double) ((float) z / 8.0f)) * 8.0);
            t = f - (v + (float) y - 80.0f) * 0.05f / 40.0f;
        }
        return !(t >= 0.15f);
    }

    /**
     * Evaluates a primitive condition emitted with constant opcode and operands by the rule compiler.
     * @param perm noise permutations
     * @param oct octave records
     * @param cfg layout
     * @param factors noise and simplex factors
     * @param sp surface table
     * @param kind state kinds
     * @param blocks live column ids
     * @param tops original heightmap
     * @param win biome windows
     * @param ctx private block context and lazy biome cache
     * @param noise private lazily filled column noise cache
     * @param op predicate opcode
     * @param a first operand
     * @param b second operand
     * @param c third operand
     * @param d fourth operand
     * @param lo interval minimum
     * @param hi interval maximum
     * @return predicate result in vanilla operation order
     */
    @DeviceFunction
    public static boolean test(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                               int[] tops, char[] win, @Private int[] ctx, @Private double[] noise,
                               int op, int a, int b, int c, int d, double lo, double hi) {
        int y = ctx[1], depth = ctx[6];
        if (op == 0) {
            return ((sp[cfg[5] + biome(sp, cfg, win, ctx) * cfg[6] + (a >> 5)] >>> (a & 31)) & 1) != 0;
        } else if (op == 1) {
            double value = columnNoise(perm, oct, cfg, factors, ctx, noise, a, cfg[cfg[21] + a]);
            return value >= lo && value <= hi;
        } else if (op == 2) {
            if (y <= a) return true;
            if (y >= b) return false;
            double t = ((double) y - (double) a) / ((double) b - (double) a);
            long[] rng = new long[2];
            RngKernel.at(rng, seed(sp, cfg[10] + 6 + c * 4), seed(sp, cfg[10] + 8 + c * 4), ctx[0], y, ctx[2]);
            return (double) RngKernel.nextFloat(rng) < 1.0 + t * (0.0 - 1.0);
        } else if (op == 3) {
            int add = 0;
            if (c != 0) add = ctx[8];
            return y + add >= a + depth * b;
        } else if (op == 4) {
            if (ctx[9] == Integer.MIN_VALUE) return true;
            int add = 0;
            if (c != 0) add = ctx[8];
            return y + add >= ctx[9] + a + depth * b;
        } else if (op == 5) {
            int stone = ctx[8];
            if (d != 0) {
                int bottom = -32512;
                for (int yy = y - 1; yy >= cfg[1] - 1; yy--) {
                    int k = yy >= cfg[1] ? kind[blocks[ctx[11] + yy - cfg[1]]] : 0;
                    if (k != 2) { bottom = yy + 1; break; }
                }
                stone = y - bottom + 1;
            }
            int secondary = 0;
            if (c != 0) secondary = (int) (0.0 + ((columnNoise(perm, oct, cfg, factors, ctx, noise, SLOTS, cfg[14]) - -1.0)
                / (1.0 - -1.0)) * ((double) c - 0.0));
            return stone <= 1 + a + (b != 0 ? depth : 0) + secondary;
        } else if (op == 6) {
            int x = ctx[3], z = ctx[4], offset = ctx[5] * 256;
            int north = tops[offset + x * 16 + Math.max(z - 1, 0)] - 1;
            int south = tops[offset + x * 16 + Math.min(z + 1, 15)] - 1;
            if (south >= north + 4) return true;
            return tops[offset + Math.max(x - 1, 0) * 16 + z] - 1 >= tops[offset + Math.min(x + 1, 15) * 16 + z] - 1 + 4;
        } else if (op == 7) {
            int xx = ctx[3], zz = ctx[4], off = ctx[5] * 256;
            int n = tops[off + xx * 16 + Math.max(zz - 1, 0)] - 1, s = tops[off + xx * 16 + Math.min(zz + 1, 15)] - 1;
            int w = tops[off + Math.max(xx - 1, 0) * 16 + zz] - 1, e = tops[off + Math.min(xx + 1, 15) * 16 + zz] - 1;
            int spread = Math.max(Math.max(n, s), Math.max(w, e)) - Math.min(Math.min(n, s), Math.min(w, e));
            return spread >= a && spread <= b;
        } else if (op == 8) { return depth <= 0;
        } else if (op == 9) { return y >= ctx[7];
        } else if (op == 10) { return cold(sp, cfg, factors, win, ctx);
        } else if (op == 11) { return sp[sp[cfg[12] + a] + ctx[3] * 16 + ctx[4]] == b;
        } else if (op == 12) {
            double v = sample(perm, oct, cfg, factors, a, ctx[0], y, ctx[2]);
            return v >= lo && v <= hi;
        } else { return false; }
    }

    /**
     * Selects vanilla clay bands or a compat band, retaining Math.round and floorMod semantics.
     * @param perm permutations
     * @param oct octave records
     * @param cfg layout
     * @param factors noise factors
     * @param sp seed-dependent surface data
     * @param kind state kinds
     * @param blocks column ids
     * @param tops heightmap
     * @param win biome windows
     * @param ctx private block context
     * @param noise private column samples
     * @param op zero for vanilla, one for compat bands
     * @param slot extern table slot
     * @param scale compat noise multiplier
     * @param frequency compat float coordinate multiplier
     * @return surface state id
     */
    @DeviceFunction
    public static int band(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                           int[] tops, char[] win, @Private int[] ctx, @Private double[] noise,
                           int op, int slot, int scale, float frequency) {
        if (op == 0) {
            int shift = (int) round(columnNoise(perm, oct, cfg, factors, ctx, noise, SLOTS + 1, cfg[15]) * 4.0);
            return sp[cfg[8] + (ctx[1] + shift + cfg[9]) % cfg[9]];
        }
        double v = sample(perm, oct, cfg, factors, cfg[14], (double) ((float) ctx[0] * frequency), 0.0,
            (double) ((float) ctx[2] * frequency)) * (double) scale;
        int table = sp[cfg[12] + slot];
        long modulus = sp[table], index = ((long) ctx[1] + round(v)) % modulus;
        if (index < 0) index += modulus;
        return sp[table + 1 + (int) index];
    }
}
