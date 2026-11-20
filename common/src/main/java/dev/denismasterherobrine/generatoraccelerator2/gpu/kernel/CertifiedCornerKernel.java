package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import static dev.denismasterherobrine.generatoraccelerator2.gpu.kernel.CertifiedMathKernel.*;
import com.sixik.gpu.api.Gpu;
import com.sixik.gpu.api.annotations.DeviceFunction;
import com.sixik.gpu.api.annotations.Extern;
import com.sixik.gpu.api.annotations.Kernel;
import com.sixik.gpu.api.annotations.Private;

/** Shared and per-listed-chunk certified corner producers over generated DFC callbacks. */
public final class CertifiedCornerKernel {
    /** Compiler-bound float memo capacity, lazy flag count and reserved beard pair offset. */
    public static int MEMOS, FLAGS, BEARD_BASE, RESULTS;
    /** Compiler-bound root count, hoist stride, density-cell geometry and minimum block Y. */
    public static int ROOTS, HOISTS, CW, CH, MIN_Y;
    /** Compiler-bound zero/one context switches. */
    public static int PER_CHUNK, BEARD;

    /** Prevents construction. */
    private CertifiedCornerKernel() {}

    /**
     * Calls one generated certified root.
     * @param root corner plane index
     * @param x block X
     * @param y block Y
     * @param z block Z
     * @param permutations noise permutation bytes
     * @param octaves FP64 noise records, retained for a common table ABI
     * @param records certified noise and spline floats
     * @param memo private value/error pairs and reserved structure/coordinate values
     * @param valid private memo flags
     * @param flat region flat planes
     * @param layout private flat/hoist layout, uncertainty and axis-specific lattice scratch
     * @param hoist region hoisted values
     * @param corners unused corner values, sharing the block callback signature
     * @param cornerErrors unused corner errors, sharing the block callback signature
     * @return packed float value/error
     */
    @Extern
    @DeviceFunction
    public static long value(int root, int x, int y, int z, byte[] permutations, double[] octaves, float[] records,
                             @Private float[] memo, @Private byte[] valid, double[] flat, @Private int[] layout, double[] hoist,
                             float[] corners, float[] cornerErrors) { return 0L; }

    /**
     * Writes the same shared or listed-chunk planes as k_corner32/k_corner32_pc, including negative uncertainty masks.
     * All roots are evaluated before storing errors so one uncertain root marks every root at this sample.
     * @param permutations noise bytes
     * @param octaves FP64 records
     * @param records certified float tables
     * @param flat region flat planes
     * @param hoist interleaved density-column hoists
     * @param output certified values
     * @param errors certified errors or negative uncertainty masks
     * @param qx0 flat quart X origin
     * @param qz0 flat quart Z origin
     * @param nqx flat width
     * @param nqz flat depth
     * @param bx0 region block X origin
     * @param bz0 region block Z origin
     * @param ncx shared corner width
     * @param ncz shared corner depth
     * @param ncy vertical corner count
     * @param side region side in chunks
     * @param count listed chunk count, unused by shared mode
     * @param listed borrowed region indices
     * @param pieces structure piece ints
     * @param junctions structure junction ints
     * @param index eight-int per-listed-chunk structure metadata
     * @param beardKernel vanilla Gaussian table
     * @param enhanced enhanced adaptation records
     */
    @Kernel
    public static void corner(byte[] permutations, double[] octaves, float[] records, double[] flat, double[] hoist, float[] output, float[] errors,
                               int qx0, int qz0, int nqx, int nqz, int bx0, int bz0, int ncx, int ncz, int ncy, int side, int count,
                               int[] listed, int[] pieces, int[] junctions, int[] index, float[] beardKernel, int[] enhanced) {
        int g = Gpu.getGlobalId(0), width = 16 / CW + 1, pc = width * width;
        int samples = PER_CHUNK != 0 ? count * pc * ncy : ncx * ncz * ncy;
        if (g >= samples) return;
        int li = 0, col = g / ncy, cy = g % ncy;
        int x = bx0 + (col / ncz) * CW, z = bz0 + (col % ncz) * CW, hbase = col * HOISTS;
        if (PER_CHUNK != 0) {
            li = g / (pc * ncy); col = (g % (pc * ncy)) / ncy;
            int b = listed[li], ix = b / side, iz = b % side, lx = col / width, lz = col % width;
            x = bx0 + ix * 16 + lx * CW; z = bz0 + iz * 16 + lz * CW;
            hbase = ((ix * (16 / CW) + lx) * ncz + iz * (16 / CW) + lz) * HOISTS;
        }
        int y = MIN_Y + cy * CH;
        float[] memo = new float[MEMOS]; byte[] valid = new byte[FLAGS]; int[] layout = new int[12]; float[] result = new float[RESULTS];
        layout[0] = qx0; layout[1] = qz0; layout[2] = nqz; layout[3] = nqx * nqz; layout[4] = hbase;
        if (PER_CHUNK != 0 && BEARD != 0) {
            long beard = rounded(BeardKernel.density(pieces, junctions, index, beardKernel, enhanced, li, x, y, z));
            memo[BEARD_BASE] = hi(beard); memo[BEARD_BASE + 1] = lo(beard);
        }
        for (int root = 0; root < ROOTS; root++) {
            long value = value(root, x, y, z, permutations, octaves, records, memo, valid, flat, layout, hoist, output, errors);
            result[root * 2] = hi(value); result[root * 2 + 1] = lo(value);
        }
        for (int root = 0; root < ROOTS; root++) {
            int at = PER_CHUNK != 0 ? ((li * ROOTS + root) * pc + col) * ncy + cy : root * samples + g;
            float error = result[root * 2 + 1];
            output[at] = result[root * 2]; errors[at] = layout[5] != 0 ? -(float) layout[5] : !(error < 1e30f) ? -1.0f : safe(error);
        }
    }
}
