package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;

/** SinglePointContext surface walks and aquifer statuses, linked to generated FP64 router helpers. */
public final class APointKernel {
    /** Compiler-bound private memo capacity and floodedness capture slot, in elements. */
    public static int MEMOS, CAPTURE;
    /** Compiler-bound dimension geometry in blocks. */
    public static int MIN_Y, HEIGHT, CH;
    /** Compiler-bound aquifer grid rows/cells and zero/one policy switches. */
    public static int MIN_GRID_Y, CELLS_Y, CELLS, PER_CHUNK, FLOODED, FLUID_LAVA;
    /** Compiler-bound memo flags retained when only Y changes; one per private slot. */
    public static int[] KEEP;
    /** Compiler-bound fluid-picker triples and thirteen X/Z neighbour offsets in chunks. */
    public static int[] PICKER, OX, OZ;

    /** Prevents construction of the static device library. */
    private APointKernel() {}

    /**
     * Calls a linked point root, preserving lazy evaluation and marker effects.
     * @param root surface/erosion/depth/floodedness/spread/lava index
     * @param x sample X
     * @param y sample Y
     * @param z sample Z
     * @param permutations noise permutation bytes
     * @param octaves noise double records
     * @param splines spline float records
     * @param memo private memo values and captured floodedness
     * @param valid private memo flags
     * @param flat region flat planes
     * @param layout private flat origin/shape, chunk quart origin and capture flag
     * @param unused unused global buffer preserving the common graph context descriptor
     * @return linked FP64 value
     */
    @Extern
    @DeviceFunction
    public static double value(int root, int x, int y, int z, byte[] permutations, double[] octaves, float[] splines,
                               @Private double[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] unused) {
        return 0.0;
    }

    /**
     * Clears per-point memo flags, retaining XZ-only and WALK values when only Y changes.
     * Capture state belongs to the caller and survives all coordinate resets in computeFluid.
     * @param valid private memo flags
     * @param yOnly one for a vertical step, zero for a new XYZ
     */
    @DeviceFunction
    public static void reset(@Private byte[] valid, int yOnly) {
        for (int i = 0; i < MEMOS; i++) if (yOnly == 0 || KEEP[i] == 0) valid[i] = 0;
    }

    /**
     * Walks from the inclusive dimension ceiling to its floor in CH-block steps.
     * @param x column X in blocks
     * @param z column Z in blocks
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param flat region flat planes
     * @param memo private memo values
     * @param valid private memo flags
     * @param layout private point layout
     * @return first Y with initial density strictly above 0.390625, or Integer.MAX_VALUE
     */
    @DeviceFunction
    public static int walk(int x, int z, byte[] permutations, double[] octaves, float[] splines, double[] flat,
                           @Private double[] memo, @Private byte[] valid, @Private int[] layout) {
        for (int y = MIN_Y + HEIGHT; y >= MIN_Y; y -= CH) {
            reset(valid, 1);
            if (value(0, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, flat) > 0.390625) return y;
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Computes chunk-independent preliminary surfaces, with all points outside any chunk flat-cache view.
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param flat region flat planes
     * @param output shared surface heights
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param surfaceQx surface quart X origin
     * @param surfaceQz surface quart Z origin
     * @param surfaceX surface quart width
     * @param surfaceZ surface quart depth
     */
    @Kernel
    public static void surface(byte[] permutations, double[] octaves, float[] splines, double[] flat, int[] output,
                               int qx0, int qz0, int nqx, int nqz, int surfaceQx, int surfaceQz, int surfaceX, int surfaceZ) {
        int g = Gpu.getGlobalId(0);
        if (g >= surfaceX * surfaceZ) return;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[7];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz;
        layout[4] = 0x40000000; layout[5] = 0x40000000;
        output[g] = walk((surfaceQx + g / surfaceZ) << 2, (surfaceQz + g % surfaceZ) << 2,
            permutations, octaves, splines, flat, memo, valid, layout);
    }

    /**
     * Computes each region chunk's five-by-five preliminary surface view.
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param flat region flat planes
     * @param output per-chunk surface heights
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param cx0 first region chunk X
     * @param cz0 first region chunk Z
     * @param side region chunk depth
     * @param chunks active region chunks
     */
    @Kernel
    public static void surfaceIn(byte[] permutations, double[] octaves, float[] splines, double[] flat, int[] output,
                                 int qx0, int qz0, int nqx, int nqz, int cx0, int cz0, int side, int chunks) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * 25) return;
        int b = g / 25, col = g % 25;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[7];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz;
        layout[4] = (cx0 + b / side) * 4; layout[5] = (cz0 + b % side) * 4;
        output[g] = walk((layout[4] + col / 5) << 2, (layout[5] + col % 5) << 2,
            permutations, octaves, splines, flat, memo, valid, layout);
    }

    /**
     * Packs a fluid status without allocating an object or struct.
     * @param level exclusive fluid ceiling Y in blocks
     * @param type canonical fluid id
     * @return level in high 32 bits, type in low 32 bits
     */
    @DeviceFunction
    public static long pack(int level, int type) { return ((long) level << 32) | ((long) type & 0xffffffffL); }

    /**
     * Looks up the global fluid picker, retaining its type even above the fluid ceiling.
     * @param y queried block Y
     * @return packed level and canonical type; the first interval also covers Y below its start
     */
    @DeviceFunction
    public static long picker(int y) {
        for (int i = PICKER.length - 3; i > 0; i -= 3) if (y >= PICKER[i]) return pack(PICKER[i + 1], PICKER[i + 2]);
        return pack(PICKER[1], PICKER[2]);
    }

    /**
     * Reads a preliminary surface through the current chunk's flat-cache view.
     * @param surface shared surface plane
     * @param surfaceIn per-chunk surface planes
     * @param b region chunk index
     * @param surfaceQx shared quart X origin
     * @param surfaceQz shared quart Z origin
     * @param surfaceZ shared quart depth
     * @param x queried block X
     * @param z queried block Z
     * @param layout private point layout
     * @return preliminary surface Y, possibly Integer.MAX_VALUE
     */
    @DeviceFunction
    public static int surfaceAt(int[] surface, int[] surfaceIn, int b, int surfaceQx, int surfaceQz, int surfaceZ,
                                int x, int z, @Private int[] layout) {
        if (PER_CHUNK != 0) {
            int ix = (x >> 2) - layout[4], iz = (z >> 2) - layout[5];
            if (ix >= 0 && ix < 5 && iz >= 0 && iz < 5) return surfaceIn[b * 25 + ix * 5 + iz];
        }
        return surface[((x >> 2) - surfaceQx) * surfaceZ + ((z >> 2) - surfaceQz)];
    }

    /**
     * Mirrors NoiseBasedAquifer.computeFluid, including early returns, deep-dark tests and Java int overflow.
     * Flood thresholds use map(v,a,b,c,d)=c+((v-a)/(b-a))*(d-c) in vanilla operation order.
     * @param x cell centre X in blocks
     * @param y cell centre Y in blocks
     * @param z cell centre Z in blocks
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param flat region flat planes
     * @param surface shared surfaces
     * @param surfaceIn per-chunk surfaces
     * @param b region chunk index
     * @param surfaceQx shared quart X origin
     * @param surfaceQz shared quart Z origin
     * @param surfaceZ shared quart depth
     * @param memo private memo and capture values
     * @param valid private memo flags
     * @param layout private point layout and capture flag
     * @return packed fluid level and canonical type
     */
    @DeviceFunction
    public static long computeFluid(int x, int y, int z, byte[] permutations, double[] octaves, float[] splines,
                                    double[] flat, int[] surface, int[] surfaceIn, int b, int surfaceQx, int surfaceQz, int surfaceZ,
                                    @Private double[] memo, @Private byte[] valid, @Private int[] layout) {
        long gp = picker(y); int minimum = Integer.MAX_VALUE, above = y + 12, below = y - 12, flag = 0;
        for (int o = 0; o < 13; o++) {
            int s = surfaceAt(surface, surfaceIn, b, surfaceQx, surfaceQz, surfaceZ, x + OX[o] * 16, z + OZ[o] * 16, layout);
            int ceiling = s + 8, own = 0;
            if (OX[o] == 0 && OZ[o] == 0) own = 1;
            if (own != 0 && below > ceiling) return gp;
            int reaches = above > ceiling ? 1 : 0;
            if (reaches != 0 || own != 0) {
                long neighbour = picker(ceiling);
                if (ceiling < (int) (neighbour >> 32) && (int) neighbour != 0) {
                    if (own != 0) flag = 1;
                    if (reaches != 0) return neighbour;
                }
            }
            minimum = Math.min(minimum, s);
        }
        reset(valid, 0);
        double d0, d1;
        int deep = 0;
        if (value(1, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, flat) < (double) -0.225f) {
            if (value(2, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, flat) > (double) 0.9f) deep = 1;
        }
        if (deep != 0) { d0 = -1.0; d1 = -1.0; }
        else {
            int distance = minimum + 8 - y;
            double d2 = flag != 0 ? NoiseKernel.clampedMap((double) distance, 0.0, 64.0, 1.0, 0.0) : 0.0;
            double v = value(3, x, y, z, permutations, octaves, splines, memo, valid, flat, layout, flat);
            double d3 = v < -1.0 ? -1.0 : Math.min(v, 1.0);
            double d4 = -0.3 + ((d2 - 1.0) / (0.0 - 1.0)) * (0.8 - -0.3);
            double d5 = -0.8 + ((d2 - 1.0) / (0.0 - 1.0)) * (0.4 - -0.8);
            d0 = d3 - d5; d1 = d3 - d4;
        }
        int level;
        if (d1 > 0.0) level = (int) (gp >> 32);
        else if (d0 > 0.0) {
            int k = Math.floorDiv(x, 16), l = Math.floorDiv(y, 40), i = Math.floorDiv(z, 16);
            reset(valid, 0);
            double spread = value(4, k, l, i, permutations, octaves, splines, memo, valid, flat, layout, flat) * 10.0;
            level = Math.min(minimum, l * 40 + 20 + NoiseKernel.floor(spread / 3.0) * 3);
        } else level = -32512;
        int type = (int) gp, lava = type == 3 ? 1 : 0;
        if (FLUID_LAVA != 0 && type == 2) lava = 1;
        if (level <= -10 && level != -32512 && lava == 0) {
            reset(valid, 0);
            double lv = value(5, Math.floorDiv(x, 64), Math.floorDiv(y, 40), Math.floorDiv(z, 64),
                permutations, octaves, splines, memo, valid, flat, layout, flat);
            if (Math.abs(lv) > 0.3) type = 3;
        }
        return pack(level, type);
    }

    /**
     * Produces packed cell centres/statuses and optional bitwise CACHE_2D conflict masks.
     * @param permutations noise bytes
     * @param octaves noise doubles
     * @param splines spline floats
     * @param flat region flat planes
     * @param surface shared surfaces
     * @param surfaceIn per-chunk surfaces
     * @param cells output x/y/z/level/type records
     * @param conflicts output masks, used only when FLOODED is one
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat quart width
     * @param nqz flat quart depth
     * @param surfaceQx shared quart X origin
     * @param surfaceQz shared quart Z origin
     * @param surfaceZ shared quart depth
     * @param cx0 first region chunk X
     * @param cz0 first region chunk Z
     * @param side region chunk depth
     * @param chunks active region chunks
     * @param aqLo aquifer positional factory low seed
     * @param aqHi aquifer positional factory high seed
     */
    @Kernel
    public static void status(byte[] permutations, double[] octaves, float[] splines, double[] flat, int[] surface, int[] surfaceIn,
                              int[] cells, int[] conflicts, int qx0, int qz0, int nqx, int nqz, int surfaceQx, int surfaceQz, int surfaceZ,
                              int cx0, int cz0, int side, int chunks, long aqLo, long aqHi) {
        int g = Gpu.getGlobalId(0);
        if (g >= chunks * CELLS) return;
        int b = g / CELLS, ci = g % CELLS, row = ci / 9;
        int cx = cx0 + b / side, cz = cz0 + b % side;
        int gx = cx - 1 + ci % 3, gz = cz - 1 + (ci / 3) % 3, gy = MIN_GRID_Y + row;
        double[] memo = new double[MEMOS]; byte[] valid = new byte[MEMOS]; int[] layout = new int[7]; long[] rng = new long[2];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz; layout[4] = cx * 4; layout[5] = cz * 4;
        RngKernel.at(rng, aqLo, aqHi, gx, gy, gz);
        int x = gx * 16 + RngKernel.nextInt(rng, 10), y = gy * 12 + RngKernel.nextInt(rng, 9), z = gz * 16 + RngKernel.nextInt(rng, 10);
        long fluid = computeFluid(x, y, z, permutations, octaves, splines, flat, surface, surfaceIn, b, surfaceQx, surfaceQz, surfaceZ, memo, valid, layout);
        cells[g * 5] = x; cells[g * 5 + 1] = y; cells[g * 5 + 2] = z; cells[g * 5 + 3] = (int) (fluid >> 32); cells[g * 5 + 4] = (int) fluid;
        if (FLOODED != 0) {
            int conflict = 0;
            if (layout[6] != 0) {
                long own = Double.doubleToRawLongBits(memo[CAPTURE]);
                for (int r = 0; r < CELLS_Y && conflict == 0; r++) {
                    if (r == row) continue;
                    int otherY = MIN_GRID_Y + r;
                    RngKernel.at(rng, aqLo, aqHi, gx, otherY, gz);
                    int x2 = gx * 16 + RngKernel.nextInt(rng, 10), y2 = otherY * 12 + RngKernel.nextInt(rng, 9), z2 = gz * 16 + RngKernel.nextInt(rng, 10);
                    if (x2 != x || z2 != z) continue;
                    layout[6] = 0;
                    computeFluid(x2, y2, z2, permutations, octaves, splines, flat, surface, surfaceIn, b, surfaceQx, surfaceQz, surfaceZ, memo, valid, layout);
                    if (layout[6] != 0 && Double.doubleToRawLongBits(memo[CAPTURE]) != own) conflict = 1;
                }
            }
            conflicts[g] = conflict;
        }
    }
}
