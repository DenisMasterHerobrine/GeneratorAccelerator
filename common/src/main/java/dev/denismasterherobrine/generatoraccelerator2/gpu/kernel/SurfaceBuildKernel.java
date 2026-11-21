package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;
import com.sixik.gpu.api.types.GlobalIntPtr;
import com.sixik.gpu.api.enums.InlinePolicy;

/** Primitive surface column walk, biome zoom and rule predicates. Arithmetic follows SurfaceEval and the legacy GPU form. */
public final class SurfaceBuildKernel {
    /** Dimension-specialized column-noise count, supplied through Bindings.constant before frontend lowering. */
    public static int SLOTS;
    /**
     * Column samples per column in the {@link #noise} buffer past the {@link #SLOTS} rule slots: the secondary surface noise ({@code cfg[14]}),
     * the clay band offset ({@code cfg[15]}) and the surface depth noise ({@code cfg[13]}).
     */
    public static final int EXTRA_SLOTS = 3;
    /** A column sample {@link #noise} left to the build walk: no noise reaches it. */
    public static final double MISSING = Double.MAX_VALUE;
    /**
     * Work counters for the surface replay bench, supplied through Bindings.constant: 0 in the game, where every {@link #probe}
     * folds away; 1 counts into {@link #PROBES} ints of {@code seen} past its marks.
     */
    public static int PROBE;
    /** Counters past the marks: 0-13 predicate opcodes, then the ones named by the {@code PROBE_*} constants. */
    public static final int PROBES = 24;
    /** Probe counters: walk steps, rule applications, missing column samples the walk drew, bands, zooms asked by predicates. */
    public static final int PROBE_STEP = 16, PROBE_APPLY = 17, PROBE_SAMPLE = 18, PROBE_BAND = 19, PROBE_COMPAT_BAND = 20,
        PROBE_ZOOM = 21, PROBE_COLD_SIMPLEX = 22, PROBE_COLD_HIGH = 23;
    /** Prevents construction. */
    private SurfaceBuildKernel() {}

    /**
     * Counts one unit of work for the replay bench when {@link #PROBE} is on.
     * @param cfg layout: the surface biome count sizes the marks
     * @param seen marks, then the counters
     * @param what counter index
     */
    @DeviceFunction
    public static void probe(int[] cfg, int[] seen, int what) {
        if (PROBE != 0) Gpu.atomicAdd(GlobalIntPtr.of(seen, Math.max(1, cfg[17]) * (SLOTS + EXTRA_SLOTS) + what), 1);
    }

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
     * @param ctx private block context: X,Y,Z,lx,lz,chunk,depth,minSurface,stoneAbove,water,lazyBiome,columnBase,wqx,wqz,
     *            column,columns
     * @param noise the batch's column samples, filled by {@link #noise}
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @return state id or -1 to leave the block unchanged
     */
    @Extern @DeviceFunction
    public static int apply(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                            int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen) { return -1; }

    /**
     * Samples the batch's column noises before {@link #build}: one work-item per column and slot, slot-major, so a warp samples one
     * noise for 32 neighbouring columns. A column samples the slots columns of its surface biome read before ({@code seen}); the
     * rest it leaves {@link #MISSING} and the walk samples them, as it sampled them all before. Sampled here, the long fp64 chains
     * run at full occupancy instead of on one thread per column, which left the device mostly idle on small batches. Each biome
     * reads a few of the dimension's column noises (Terralith has 66), so sampling all of them costs more than it saves.
     * Arithmetic is the walk's: {@code sample(spec, x, 0, z)}.
     * @param perm noise permutations
     * @param oct noise octave records
     * @param cfg layout and noise descriptors
     * @param factors noise normalizations
     * @param sp surface table (biome zoom seed)
     * @param tops input heightmap
     * @param win quart biome windows
     * @param cpar eight ints per chunk: chunk X/Z first
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param out {@code SLOTS + EXTRA_SLOTS} rows of {@code chunks * 256} samples, row {@code slot}, column {@code chunk * 256 + x * 16 + z}
     * @param chunks active chunk count
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void noise(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, int[] tops, char[] win, int[] cpar,
                             int[] seen, double[] out, int chunks) {
        int g = Gpu.getGlobalId(0), n = chunks * 256;
        if (g >= n * (SLOTS + EXTRA_SLOTS)) return;
        int slot = g / n, column = g - slot * n, li = column >> 8, cp = li * 8;
        int x = cpar[cp] * 16 + ((column >> 4) & 15), z = cpar[cp + 1] * 16 + (column & 15);
        int spec = slotNoise(cfg, slot);
        double value = MISSING;
        if (spec < 0 || spec >= cfg[22]) {
            // an extra slot whose noise the dimension lacks is never read
            value = 0.0;
        } else {
            // the surface depth noise every column reads
            boolean need = slot == SLOTS + 2;
            if (!need) {
                int[] ctx = new int[17];
                ctx[5] = li; ctx[12] = cpar[cp] * 4 - 1; ctx[13] = cpar[cp + 1] * 4 - 1;
                need = seen[zoom(sp, cfg, win, ctx, x, tops[column], z) * (SLOTS + EXTRA_SLOTS) + slot] != 0;
            }
            if (need) value = sample(perm, oct, cfg, factors, spec, x, 0.0, z);
        }
        out[g] = value;
    }

    /** @param cfg layout
     * @param slot column sample slot
     * @return its noise: a rule slot's, then the secondary ({@code cfg[14]}), bands ({@code cfg[15]}) and depth ({@code cfg[13]}) noises
     */
    @DeviceFunction
    public static int slotNoise(int[] cfg, int slot) {
        if (slot < SLOTS) return cfg[cfg[21] + slot];
        if (slot == SLOTS) return cfg[14];
        if (slot == SLOTS + 1) return cfg[15];
        return cfg[13];
    }

    /**
     * Builds independent columns, retaining the original air/extension fallback flags.
     * @param perm noise permutations
     * @param oct noise octave records
     * @param cfg layout and noise descriptors
     * @param factors noise and simplex factors
     * @param sp seed-dependent predicates, bands, permutations and seeds
     * @param kind per-state kind
     * @param blocks live ids in chunk/X/Z/Y order
     * @param tops input first-available height per column
     * @param win quart biome windows
     * @param cpar eight ints per chunk: chunk X/Z and four preliminary heights
     * @param flags CPU-fallback bits per chunk
     * @param noise column samples from {@link #noise}; the walk fills the missing ones it reads
     * @param seen per surface biome and slot, whether a column of the biome read the slot; the walk marks the ones it fills
     * @param chunks active chunk count
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void build(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                             int[] tops, char[] win, int[] cpar, int[] flags, double[] noise, int[] seen, int chunks) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * 256) return;
        int li = g >> 8, col = g & 255, lx = col >> 4, lz = col & 15, cp = li * 8;
        int x = cpar[cp] * 16 + lx, z = cpar[cp + 1] * 16 + lz, height = cfg[0], minY = cfg[1];
        int[] ctx = new int[17];
        ctx[0] = x; ctx[2] = z; ctx[3] = lx; ctx[4] = lz; ctx[5] = li; ctx[14] = g; ctx[15] = chunks * 256;
        ctx[11] = g * height; ctx[12] = cpar[cp] * 4 - 1; ctx[13] = cpar[cp + 1] * 4 - 1;
        int top = tops[g];
        int hb = zoom(sp, cfg, win, ctx, x, top, z);
        ctx[16] = hb;
        if ((sp[cfg[7] + hb * 2] & 3) != 0) {
            Gpu.atomicOr(GlobalIntPtr.of(flags, li), 1);
            return;
        }
        double sn = columnNoise(perm, oct, cfg, factors, ctx, noise, seen, SLOTS + 2);
        long[] rng = new long[2];
        RngKernel.at(rng, seed(sp, cfg[10] + 2), seed(sp, cfg[10] + 4), x, 0, z);
        double ndv = (double) (RngKernel.next(rng) >>> 11) * (double) 1.110223E-16f;
        int depth = (int) (sn * 2.75 + 3.0 + ndv * 0.25);
        ctx[6] = depth;
        double dx = (double) ((float) (x & 15) / 16.0f), dz = (double) ((float) (z & 15) / 16.0f);
        double a = (double) cpar[cp + 2] + dx * ((double) cpar[cp + 3] - (double) cpar[cp + 2]);
        double b = (double) cpar[cp + 4] + dx * ((double) cpar[cp + 5] - (double) cpar[cp + 4]);
        ctx[7] = NoiseKernel.floor(a + dz * (b - a)) + depth - 8;
        int above = 0, water = Integer.MIN_VALUE;
        for (int y = top; y >= minY; y--) {
            probe(cfg, seen, PROBE_STEP);
            int id = y < minY + height ? blocks[g * height + y - minY] : 0;
            int k = kind[id];
            if (k == 0) { above = 0; water = Integer.MIN_VALUE; }
            else if (k == 1) { if (water == Integer.MIN_VALUE) water = y + 1; }
            else {
                above++;
                if (id == cfg[4]) {
                    ctx[1] = y; ctx[8] = above; ctx[9] = water;
                    ctx[10] = -1;
                    probe(cfg, seen, PROBE_APPLY);
                    int state = apply(perm, oct, cfg, factors, sp, kind, blocks, tops, win, ctx, noise, seen);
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
        int winner = nearest(seed(sp, cfg[10]), i, j, k);
        int yy = qy + ((winner >> 1) & 1);
        yy = Math.max(lo, Math.min(yy, hi));
        int xx = qx + ((winner >> 2) & 1) - ctx[12], zz = qz + (winner & 1) - ctx[13];
        return win[ctx[5] * cfg[3] + ((yy - lo) * 6 + zz) * 6 + xx];
    }

    /**
     * The quart around a block that vanilla's zoom picks, as {@link #zoomTie} computes it, without fp64 in all but rare cases.
     * @param zs zoom seed
     * @param i block X minus 2
     * @param j block Y minus 2
     * @param k block Z minus 2
     * @return winning corner, bit 2 X, bit 1 Y, bit 0 Z
     */
    @DeviceFunction
    public static int nearest(long zs, int i, int j, int k) {
        int qx = i >> 2, qy = j >> 2, qz = k >> 2;
        // Exact distances in integers. An offset is fiddle = 0.9 * (f - 512) / 1024 for f = (h >> 24) & 1023, and an axis term
        // is u / 4 + fiddle for u = 4 * (d - corner) in [-4, 3], so 10240 times it is the integer 2560 * u + 9 * (f - 512), at
        // most 14,848 in size, and the sum of three squares stays below 2^31. vanilla's fp64 distance is that real number within
        // about 1e-14, while two distinct integer distances differ by at least 1 / 10240^2, about 1e-8: so whenever the least
        // integer distance is unique, vanilla picks the same quart. Only a tie of integer distances, rare, needs vanilla's fp64
        // rounding (which may break it either way) and asks {@link #zoomTie}. On GeForce cards fp64 runs at 1/64 of the
        // fp32 rate, and these blocks were about a third of sbuild on a modded overworld.
        int ux = i & 3, uy = j & 3, uz = k & 3, least = Integer.MAX_VALUE, pick = 0;
        boolean tie = false;
        for (int n = 0; n < 8; n++) {
            int xx = qx + ((n >> 2) & 1), yy = qy + ((n >> 1) & 1), zz = qz + (n & 1);
            long h = lcg(zs, xx); h = lcg(h, yy); h = lcg(h, zz);
            h = lcg(h, xx); h = lcg(h, yy); h = lcg(h, zz);
            int fx = (int) ((h >> 24) & 1023L); h = lcg(h, zs); int fy = (int) ((h >> 24) & 1023L); h = lcg(h, zs);
            int fz = (int) ((h >> 24) & 1023L);
            int a = 2560 * (uz - 4 * (n & 1)) + 9 * (fz - 512);
            int b = 2560 * (uy - 4 * ((n >> 1) & 1)) + 9 * (fy - 512);
            int c = 2560 * (ux - 4 * ((n >> 2) & 1)) + 9 * (fx - 512);
            int distance = a * a + b * b + c * c;
            if (distance < least) { least = distance; pick = n; tie = false; }
            else if (distance == least) tie = true;
        }
        if (tie) return zoomTie(zs, i, j, k);
        return pick;
    }

    /**
     * Vanilla's fp64 choice among the eight quarts, for {@link #zoom}'s rare ties of exact distances.
     * @param zs zoom seed
     * @param i block X minus 2
     * @param j block Y minus 2
     * @param k block Z minus 2
     * @return winning corner, bit 2 X, bit 1 Y, bit 0 Z
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static int zoomTie(long zs, int i, int j, int k) {
        int qx = i >> 2, qy = j >> 2, qz = k >> 2;
        double dx = (double) (i & 3) / 4.0, dy = (double) (j & 3) / 4.0, dz = (double) (k & 3) / 4.0;
        double best = Double.POSITIVE_INFINITY;
        int winner = 0;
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
        return winner;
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
     * The column's sample of a slot: {@link #noise}'s, or sampled here when it left the slot missing, then kept for the column's
     * later blocks and marked seen for its surface biome, so later batches sample it in {@link #noise}. Marks are plain stores of 1;
     * racing columns store the same value.
     * @param perm noise permutations
     * @param oct octave data
     * @param cfg dimension layout
     * @param factors normalization factors
     * @param ctx private column context: column, column count and surface biome at 14, 15 and 16
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param slot column sample slot
     * @return FP64 value of {@code sample(noise, x, 0, z)}
     */
    @DeviceFunction
    public static double columnNoise(byte[] perm, double[] oct, int[] cfg, double[] factors, @Private int[] ctx, double[] noise,
                                     int[] seen, int slot) {
        double value = noise[slot * ctx[15] + ctx[14]];
        if (value == MISSING) value = columnMiss(perm, oct, cfg, factors, ctx, noise, seen, slot);
        return value;
    }

    /**
     * {@link #columnNoise} when {@link #noise} left the slot missing: samples it, keeps it for the column's later blocks and marks
     * it seen. Rare, and a full NormalNoise sample, so the many places that ask a column noise call it instead of holding it.
     * @param perm noise permutations
     * @param oct octave data
     * @param cfg dimension layout
     * @param factors normalization factors
     * @param ctx private column context
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param slot column sample slot
     * @return {@code sample(noise, x, 0, z)}
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static double columnMiss(byte[] perm, double[] oct, int[] cfg, double[] factors, @Private int[] ctx, double[] noise,
                                    int[] seen, int slot) {
        probe(cfg, seen, PROBE_SAMPLE);
        double value = sample(perm, oct, cfg, factors, slotNoise(cfg, slot), ctx[0], 0.0, ctx[2]);
        noise[slot * ctx[15] + ctx[14]] = value;
        seen[ctx[16] * (SLOTS + EXTRA_SLOTS) + slot] = 1;
        return value;
    }

    /**
     * A rule slot's column sample, for a generated run of range tests on one noise that reads it once.
     * @param perm noise permutations
     * @param oct octave records
     * @param cfg layout
     * @param factors noise factors
     * @param sp surface table
     * @param kind state kinds
     * @param blocks column ids
     * @param tops heightmap
     * @param win biome windows
     * @param ctx private block context
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param slot rule slot
     * @return {@code sample(noise, x, 0, z)}, as {@link #test} op 1 reads it
     */
    @DeviceFunction
    public static double sampleSlot(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                                    int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen, int slot) {
        probe(cfg, seen, 1);
        return columnNoise(perm, oct, cfg, factors, ctx, noise, seen, slot);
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
     * Whether the generated rules ask {@link #cheap} for a primitive condition instead of {@link #test}: the frequent ones whose
     * answer is a few ints of the block's context, a bit of a biome set or a column noise already sampled.
     * @param op predicate opcode
     * @param c third operand (stone depth: secondary range)
     * @param d fourth operand (stone depth: ceiling)
     * @return whether {@link #cheap} answers it
     */
    public static boolean isCheap(int op, int c, int d) {
        return op == 0 || op == 1 || op == 3 || op == 4 || op == 8 || op == 9 || op == 5 && c == 0 && d == 0;
    }

    /**
     * {@link #test} for the conditions {@link #isCheap} accepts, written into its caller, where the constant operands fold the
     * other opcodes' branches away. {@link #test} itself is never written into its callers: a modded overworld calls it about
     * 1,800 times, and the NVIDIA driver, inlining every copy of its thirteen branches, built the surface program for 150 s.
     * The cheap conditions are most of the ones asked, so they stay inline.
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
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param op predicate opcode
     * @param a first operand
     * @param b second operand
     * @param c third operand
     * @param d fourth operand
     * @param lo interval minimum
     * @param hi interval maximum
     * @return the same answer as {@link #test}
     */
    @DeviceFunction(inline = InlinePolicy.ALWAYS)
    public static boolean cheap(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                                int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen,
                                int op, int a, int b, int c, int d, double lo, double hi) {
        if (PROBE != 0) {
            probe(cfg, seen, op);
            if (op == 0 && ctx[10] < 0) probe(cfg, seen, PROBE_ZOOM);
        }
        // plain ifs: the frontend cannot structure javac's branches for || and ?: among early returns
        int y = ctx[1], depth = ctx[6], add = 0, surface = 0;
        if (c != 0) add = ctx[8];
        if (b != 0) surface = depth;
        boolean result;
        if (op == 0) {
            result = ((sp[cfg[5] + biome(sp, cfg, win, ctx) * cfg[6] + (a >> 5)] >>> (a & 31)) & 1) != 0;
        } else if (op == 1) {
            double value = columnNoise(perm, oct, cfg, factors, ctx, noise, seen, a);
            result = value >= lo && value <= hi;
        } else if (op == 3) {
            result = y + add >= a + depth * b;
        } else if (op == 4) {
            result = true;
            if (ctx[9] != Integer.MIN_VALUE) result = y + add >= ctx[9] + a + depth * b;
        } else if (op == 5) {
            result = ctx[8] <= 1 + a + surface;
        } else if (op == 8) {
            result = depth <= 0;
        } else {
            result = y >= ctx[7];
        }
        return result;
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
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param op predicate opcode
     * @param a first operand
     * @param b second operand
     * @param c third operand
     * @param d fourth operand
     * @param lo interval minimum
     * @param hi interval maximum
     * @return predicate result in vanilla operation order
     */
    @DeviceFunction(inline = InlinePolicy.NEVER)
    public static boolean test(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                               int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen,
                               int op, int a, int b, int c, int d, double lo, double hi) {
        int y = ctx[1], depth = ctx[6];
        if (PROBE != 0) {
            probe(cfg, seen, Math.min(op, 13));
            if ((op == 0 || op == 10) && ctx[10] < 0) probe(cfg, seen, PROBE_ZOOM);
            if (op == 10 && (sp[cfg[7] + biome(sp, cfg, win, ctx) * 2] & 4) != 0) probe(cfg, seen, PROBE_COLD_SIMPLEX);
            if (op == 10 && ctx[1] - sp[cfg[11]] > 80) probe(cfg, seen, PROBE_COLD_HIGH);
        }
        if (op == 0) {
            return ((sp[cfg[5] + biome(sp, cfg, win, ctx) * cfg[6] + (a >> 5)] >>> (a & 31)) & 1) != 0;
        } else if (op == 1) {
            double value = columnNoise(perm, oct, cfg, factors, ctx, noise, seen, a);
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
            if (c != 0) secondary = (int) (0.0 + ((columnNoise(perm, oct, cfg, factors, ctx, noise, seen, SLOTS) - -1.0)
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
     * @param noise the batch's column samples
     * @param seen per surface biome and slot, whether a column of the biome read the slot
     * @param op zero for vanilla, one for compat bands
     * @param slot extern table slot
     * @param scale compat noise multiplier
     * @param frequency compat float coordinate multiplier
     * @return surface state id
     */
    @DeviceFunction
    public static int band(byte[] perm, double[] oct, int[] cfg, double[] factors, int[] sp, byte[] kind, char[] blocks,
                           int[] tops, char[] win, @Private int[] ctx, double[] noise, int[] seen,
                           int op, int slot, int scale, float frequency) {
        probe(cfg, seen, op == 0 ? PROBE_BAND : PROBE_COMPAT_BAND);
        if (op == 0) {
            int shift = (int) round(columnNoise(perm, oct, cfg, factors, ctx, noise, seen, SLOTS + 1) * 4.0);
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
