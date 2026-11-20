package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;

/** FP64 block decisions over generated DFC callbacks, existing corner planes and packed aquifer/structure data. */
public final class BlockKernel {
    /** Compiler-bound private scratch capacity and first reserved double slot, in elements. */
    public static int MEMOS, RESERVED;
    /** Compiler-bound density-cell width/height and dimension minimum Y/height, in blocks. */
    public static int CW, CH, MIN_Y, HEIGHT;
    /** Compiler-bound corner root count, block-hoist root count and aquifer cells per chunk. */
    public static int ROOTS, HOISTS, CELLS, MIN_GRID_Y;
    /** Compiler-bound switches; integer zero/one keeps the host ABI restricted to 32-bit scalars. */
    public static int PER_CHUNK, BEARD, AQUIFERS, VEINS, FLUID_LAVA, LIQUIDS, WRITE_DENSITY, RECHECK;
    /** Compiler-bound canonical state ids, indexed by the pre-canonical id. */
    public static int[] CANONICAL;
    /** Compiler-bound global fluid intervals: fromY, level, id triples, ascending by fromY. */
    public static int[] PICKER;

    /** Prevents construction of the static device library. */
    private BlockKernel() {}

    /**
     * Calls a linked graph root. Private scratch is reused only within one evaluation context.
     * @param root final density=0, barrier=1, vein toggle/ridged/gap=2/3/4
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations expanded noise permutations
     * @param octaves primitive noise records
     * @param splines packed spline pairs
     * @param memo private memo values and reserved beard/hoist values
     * @param valid private lazy memo flags
     * @param flat region flat planes
     * @param layout private flat/corner indices and reached-beard flag
     * @param corners shared or per-chunk FP64 corners
     * @return linked density function value
     */
    @Extern
    @DeviceFunction
    public static double value(int root, int x, int y, int z, byte[] permutations, double[] octaves, float[] splines,
                               @Private double[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] corners) {
        return 0.0;
    }

    /**
     * Interpolates one root without contracting or reordering arithmetic. Block fill uses X/Y/Z; vein reads use Y/X/Z.
     * Each lerp is {@code a+t*(b-a)}. dx/dy/dz are block offsets divided by their density-cell size.
     * @param corners corner buffer
     * @param base low XYZ corner index including the root plane offset
     * @param sx X corner stride in elements
     * @param sz Z corner stride in elements; Y stride is one
     * @param dx X fraction in [0,1)
     * @param dy Y fraction in [0,1)
     * @param dz Z fraction in [0,1)
     * @param vein one for Y/X/Z order, zero for X/Y/Z order
     * @return FP64 interpolated value
     */
    @DeviceFunction
    public static double interpolate(double[] corners, int base, int sx, int sz, double dx, double dy, double dz, int vein) {
        double a, b, c, d;
        if (vein != 0) {
            a = corners[base] + dy * (corners[base + 1] - corners[base]);
            b = corners[base + sx] + dy * (corners[base + sx + 1] - corners[base + sx]);
            c = corners[base + sz] + dy * (corners[base + sz + 1] - corners[base + sz]);
            d = corners[base + sx + sz] + dy * (corners[base + sx + sz + 1] - corners[base + sx + sz]);
            double lo = a + dx * (b - a), hi = c + dx * (d - c);
            return lo + dz * (hi - lo);
        }
        a = corners[base] + dx * (corners[base + sx] - corners[base]);
        b = corners[base + 1] + dx * (corners[base + sx + 1] - corners[base + 1]);
        c = corners[base + sz] + dx * (corners[base + sx + sz] - corners[base + sz]);
        d = corners[base + sz + 1] + dx * (corners[base + sx + sz + 1] - corners[base + sz + 1]);
        double lo = a + dy * (b - a), hi = c + dy * (d - c);
        return lo + dz * (hi - lo);
    }

    /**
     * Decides one block per work-item, retaining GA2's [listed chunk][X][Z][Y] byte output and optional region density probe.
     * @param permutations packed noise permutations
     * @param octaves packed noise records
     * @param splines packed spline pairs
     * @param flat region flat planes
     * @param corners shared or per-chunk FP64 corner planes
     * @param hoist interleaved block-column values
     * @param output decided id in bits 0..6 and aquifer update flag in bit 7
     * @param density optional region-indexed FP64 probe, written only when WRITE_DENSITY is bound to one
     * @param listed region chunk indices in batch order
     * @param cells packed aquifer centres, levels and fluid ids
     * @param pieces packed structure pieces
     * @param junctions packed structure junctions
     * @param index eight-int metadata per listed chunk
     * @param beardKernel vanilla Gaussian float table
     * @param enhanced enhanced adaptation headers and kernel bits
     * @param liquids Better Caves liquid-region entries, or a nonempty dummy buffer
     * @param qx0 first flat quart X
     * @param qz0 first flat quart Z
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param bx0 first region block X
     * @param bz0 first region block Z
     * @param ncz shared corner columns along Z
     * @param ncy vertical corner count
     * @param side region width and depth in chunks
     * @param count active listed chunks
     * @param oreLo positional ore factory low seed
     * @param oreHi positional ore factory high seed
     * @param recheckList listed uncertain density-cell indices, unused for full evaluation
     * @param recheckCounts certified counters, with active cell count at zero; unused for full evaluation
     * @param recheckCapacity logical cell-list capacity, zero for full evaluation
     */
    @Kernel(compilationProperties = "exact=true;opt=2")
    public static void block(byte[] permutations, double[] octaves, float[] splines, double[] flat, double[] corners, double[] hoist,
                             byte[] output, double[] density, int[] listed, int[] cells, int[] pieces, int[] junctions, int[] index,
                             float[] beardKernel, int[] enhanced, int[] liquids, int qx0, int qz0, int nqx, int nqz, int bx0, int bz0,
                             int ncz, int ncy, int side, int count, long oreLo, long oreHi, int[] recheckList, int[] recheckCounts, int recheckCapacity) {
        int g = Gpu.getGlobalId(0);
        if (RECHECK != 0) {
            int cellBlocks = CW * CW * CH, k = g / cellBlocks;
            if (k >= Math.min(recheckCounts[0], recheckCapacity)) return;
            int q = g % cellBlocks, iy = q % CH, iz = (q / CH) % CW, ix = q / (CH * CW);
            int cell = recheckList[k], cy = cell % (HEIGHT / CH), t = cell / (HEIGHT / CH), perSide = 16 / CW;
            int cz = t % perSide; t /= perSide;
            int cx = t % perSide, li = t / perSide;
            g = li * 256 * HEIGHT + ((cx * CW + ix) * 16 + cz * CW + iz) * HEIGHT + cy * CH + iy;
        }
        if (g >= count * 256 * HEIGHT) return;
        int li = g / (256 * HEIGHT), remainder = g % (256 * HEIGHT), localY = remainder % HEIGHT;
        int localZ = (remainder / HEIGHT) & 15, localX = (remainder / HEIGHT) >> 4;
        int chunk = listed[li], rx = chunk / side * 16 + localX, rz = chunk % side * 16 + localZ;
        int x = bx0 + rx, y = MIN_Y + localY, z = bz0 + rz, per = 16 / CW, width = per + 1;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[9];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz;
        if (PER_CHUNK != 0) {
            layout[4] = li * ROOTS * width * width * ncy + ((localX / CW) * width + localZ / CW) * ncy + localY / CH;
            layout[5] = width * width * ncy; layout[6] = width * ncy;
        } else {
            layout[4] = ((rx / CW) * ncz + rz / CW) * ncy + localY / CH;
            layout[5] = ncz * ncz * ncy; layout[6] = ncz * ncy;
        }
        layout[7] = ncy;
        for (int h = 0; h < HOISTS; h++) memo[RESERVED + 1 + h] = hoist[(rx * (side * 16) + rz) * HOISTS + h];
        if (BEARD != 0) memo[RESERVED] = BeardKernel.density(pieces, junctions, index, beardKernel, enhanced, li, x, y, z);
        double d = value(0, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners);
        if (WRITE_DENSITY != 0) density[chunk * 256 * HEIGHT + (localX * 16 + localZ) * HEIGHT + localY] = d;
        int result = 255;
        if (AQUIFERS != 0) result = aquifer(d, cells, chunk * CELLS, bx0 / 16 + chunk / side, bz0 / 16 + chunk % side,
            x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners);
        else result = d > 0.0 ? 255 : fluidAt(y);
        int id = result & 255, flag = result & 256;
        if (LIQUIDS != 0 && liquids[li * 257] != Integer.MIN_VALUE && id != 255 && y <= liquids[li * 257]) {
            int entry = liquids[li * 257 + 1 + localX * 16 + localZ], liquid = entry & 255;
            if (liquid == 255) id = 255;
            else {
                int keep = 0;
                if (id == 0 && (entry & 1024) != 0) keep = 1;
                if (id == 2 && (entry & 256) != 0) keep = 1;
                if (id == 3 && (entry & 512) != 0) keep = 1;
                if (keep == 0) id = liquid;
            }
        }
        if (id == 255) {
            if (VEINS != 0) {
                // Vein interpolation has a different rounding order; its memo cannot reuse block-context values.
                for (int i = 0; i < RESERVED; i++) valid[i] = 0;
                id = vein(oreLo, oreHi, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners);
            }
            if (id == 255) id = 1;
        }
        if (layout[8] != 0) {
            int fluid = 0;
            if (id == 2) fluid = 1;
            if (id == 3) fluid = 1;
            if (fluid != 0 && BeardKernel.overrides(pieces, index, enhanced, li, x, y, z) != 0) id = index[li * 8 + 5];
        }
        output[g] = (byte) (CANONICAL[id] | (flag >> 1));
    }

    /**
     * Returns the global picker's block id at one height, respecting the interval's exclusive fluid level.
     * @param y block Y
     * @return air or the chosen fluid state id
     */
    @DeviceFunction
    public static int fluidAt(int y) {
        for (int i = PICKER.length - 3; i >= 0; i -= 3) if (y >= PICKER[i]) return y < PICKER[i + 1] ? PICKER[i + 2] : 0;
        return 0;
    }

    /**
     * Classifies the actual fluid state, accounting for a lava default fluid.
     * @param id pre-canonical state id
     * @return whether that id is lava
     */
    @DeviceFunction
    public static boolean lava(int id) { return id == 3 || (FLUID_LAVA != 0 && id == 2); }

    /**
     * Computes the distance similarity used by the three nearest aquifer centres.
     * @param a squared block distance to one centre
     * @param b squared block distance to another centre
     * @return {@code 1-abs(b-a)/25}, retaining Java integer subtraction and absolute value
     */
    @DeviceFunction
    public static double similarity(int a, int b) { return 1.0 - (double) Math.abs(b - a) / 25.0; }

    /**
     * Decides the aquifer state and update bit using the original nearest-centre tie order and lazy barrier callback.
     * @param d final density
     * @param cells packed aquifer cells
     * @param base first cell for the chunk, in cells
     * @param cx chunk X
     * @param cz chunk Z
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations noise permutations
     * @param octaves noise records
     * @param splines spline pairs
     * @param memo private memo values
     * @param valid private memo flags
     * @param flat region flat planes
     * @param layout private context
     * @param corners corner planes
     * @return state id in low byte and update flag in bit 8; 255 denotes solid
     */
    @DeviceFunction
    public static int aquifer(double d, int[] cells, int base, int cx, int cz, int x, int y, int z,
                               byte[] permutations, double[] octaves, float[] splines, @Private double[] memo,
                               @Private byte[] valid, double[] flat, @Private int[] layout, double[] corners) {
        if (d > 0.0) return 255;
        if (lava(fluidAt(y))) return 3;
        int gx = Math.floorDiv(x - 5, 16), gy = Math.floorDiv(y + 1, 12), gz = Math.floorDiv(z - 5, 16);
        int distance1 = Integer.MAX_VALUE, distance2 = Integer.MAX_VALUE, distance3 = Integer.MAX_VALUE;
        int a = 0, b = 0, c = 0;
        for (int dx = 0; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = 0; dz <= 1; dz++) {
            int cell = ((gy + dy - MIN_GRID_Y) * 3 + gz + dz - (cz - 1)) * 3 + gx + dx - (cx - 1);
            int source = (base + cell) * 5;
            int ex = cells[source] - x, ey = cells[source + 1] - y, ez = cells[source + 2] - z;
            int distance = ex * ex + ey * ey + ez * ez;
            if (distance1 >= distance) { c = b; b = a; a = cell; distance3 = distance2; distance2 = distance1; distance1 = distance; }
            else if (distance2 >= distance) { c = b; b = cell; distance3 = distance2; distance2 = distance; }
            else if (distance3 >= distance) { c = cell; distance3 = distance; }
        }
        a = (base + a) * 5; b = (base + b) * 5; c = (base + c) * 5;
        int id = y < cells[a + 3] ? cells[a + 4] : 0;
        double ab = similarity(distance1, distance2);
        if (ab <= 0.0) return id | (ab >= similarity(100, 144) ? 256 : 0);
        if (FLUID_LAVA == 0 && id == 2 && lava(fluidAt(y - 1))) return id | 256;
        double[] barrier = new double[1]; barrier[0] = Double.NaN;
        if (d + ab * pressure(cells, a, b, y, barrier, x, z, permutations, octaves, splines, memo, valid, flat, layout, corners) > 0.0) return 255;
        double ac = similarity(distance1, distance3);
        if (ac > 0.0 && d + ab * ac * pressure(cells, a, c, y, barrier, x, z, permutations, octaves, splines, memo, valid, flat, layout, corners) > 0.0) return 255;
        double bc = similarity(distance2, distance3);
        if (bc > 0.0 && d + ab * bc * pressure(cells, b, c, y, barrier, x, z, permutations, octaves, splines, memo, valid, flat, layout, corners) > 0.0) return 255;
        return id | 256;
    }

    /**
     * Evaluates the pressure between two cell statuses, invoking the barrier root only in its original [-2,2] pressure band.
     * @param cells packed aquifer statuses
     * @param a first cell's int offset
     * @param b second cell's int offset
     * @param y block Y
     * @param barrier private one-element cache; NaN means the callback must be evaluated
     * @param x block X
     * @param z block Z
     * @param permutations noise permutations
     * @param octaves noise records
     * @param splines spline pairs
     * @param memo private memo values
     * @param valid private memo flags
     * @param flat region flat planes
     * @param layout private context
     * @param corners corner planes
     * @return pressure in the same FP64 operation order as vanilla
     */
    @DeviceFunction
    public static double pressure(int[] cells, int a, int b, int y, @Private double[] barrier, int x, int z,
                                  byte[] permutations, double[] octaves, float[] splines, @Private double[] memo,
                                  @Private byte[] valid, double[] flat, @Private int[] layout, double[] corners) {
        int ia = y < cells[a + 3] ? cells[a + 4] : 0, ib = y < cells[b + 3] ? cells[b + 4] : 0;
        if ((lava(ia) && FLUID_LAVA == 0 && ib == 2) || (FLUID_LAVA == 0 && ia == 2 && lava(ib))) return 2.0;
        int j = Math.abs(cells[a + 3] - cells[b + 3]);
        if (j == 0) return 0.0;
        double centre = 0.5 * (double) (cells[a + 3] + cells[b + 3]);
        double dy = (double) y + 0.5 - centre, half = (double) j / 2.0, distance = half - Math.abs(dy), q;
        if (dy > 0.0) { double v = 0.0 + distance; q = v > 0.0 ? v / 1.5 : v / 2.5; }
        else { double v = 3.0 + distance; q = v > 0.0 ? v / 3.0 : v / 10.0; }
        double noise = 0.0;
        if (!(q < -2.0) && !(q > 2.0)) {
            if (barrier[0] != barrier[0]) barrier[0] = value(1, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners);
            noise = barrier[0];
        }
        return 2.0 * (noise + q);
    }

    /**
     * Applies vanilla ore-vein thresholds and random draws, with generated vein roots linked through value.
     * @param seedLo ore positional factory low seed
     * @param seedHi ore positional factory high seed
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations noise permutations
     * @param octaves noise records
     * @param splines spline pairs
     * @param memo private memo values
     * @param valid private memo flags, cleared after the block context
     * @param flat region flat planes
     * @param layout private context
     * @param corners corner planes
     * @return ore/filler state id or 255 when the rule leaves the default solid block
     */
    @DeviceFunction
    public static int vein(long seedLo, long seedHi, int x, int y, int z, byte[] permutations, double[] octaves, float[] splines,
                           @Private double[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] corners) {
        double toggle = value(2, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners);
        boolean copper = toggle > 0.0;
        int upper = (copper ? 50 : -8) - y, lower = y - (copper ? 0 : -60);
        if (lower < 0 || upper < 0) return 255;
        double magnitude = Math.abs(toggle);
        if (magnitude + NoiseKernel.clampedMap(Math.min(upper, lower), 0.0, 20.0, -0.2, 0.0) < (double) 0.4f) return 255;
        long[] random = new long[2]; RngKernel.at(random, seedLo, seedHi, x, y, z);
        if (RngKernel.nextFloat(random) > 0.7f) return 255;
        if (value(3, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners) >= 0.0) return 255;
        double chance = NoiseKernel.clampedMap(magnitude, (double) 0.4f, (double) 0.6f, (double) 0.1f, (double) 0.3f);
        if ((double) RngKernel.nextFloat(random) < chance
            && value(4, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, corners) > (double) -0.3f) {
            return RngKernel.nextFloat(random) < 0.02f ? (copper ? 5 : 8) : (copper ? 4 : 7);
        }
        return copper ? 6 : 9;
    }
}
