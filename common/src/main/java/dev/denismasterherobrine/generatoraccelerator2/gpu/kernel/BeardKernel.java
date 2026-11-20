package dev.denismasterherobrine.generatoraccelerator2.gpu.kernel;

import com.sixik.gpu.api.annotations.DeviceFunction;

/** Primitive device implementation of vanilla and enhanced structure terrain adaptation over GA2's packed batch buffers. */
public final class BeardKernel {
    /** Prevents construction of the device library. */
    private BeardKernel() {}

    /**
     * Evaluates all pieces and junctions belonging to a listed chunk, in their original accumulation order.
     * Vanilla pieces use eight ints (minXYZ,maxXYZ,adjustment,ground delta), junctions three ints (XYZ).
     * The eight-int batch index stores piece start/count, junction start/count and enhanced entry count.
     * Enhanced entries follow vanilla pieces and refer to ten-int adaptation headers in {@code enhanced}.
     * Override masks are applied by block evaluation; corner evaluation consumes only this density.
     * @param pieces packed vanilla pieces followed by enhanced entries per chunk
     * @param junctions packed vanilla junction positions
     * @param index eight ints per listed chunk
     * @param kernel vanilla 24-cubed Gaussian float table, indexed Z/X/Y
     * @param enhanced adaptation headers followed by float kernel bits
     * @param listedChunk index in the batch's list, nonnegative
     * @param x sampled block X
     * @param y sampled block Y
     * @param z sampled block Z
     * @return FP64 density, preserving vanilla then enhanced accumulation and rounding order
     */
    @DeviceFunction
    public static double density(int[] pieces, int[] junctions, int[] index, float[] kernel, int[] enhanced,
                                 int listedChunk, int x, int y, int z) {
        int b = listedChunk * 8;
        int start = index[b], end = start + index[b + 1];
        double sum = 0.0;
        for (int p = start; p < end; p++) {
            int at = p * 8;
            int dx = Math.max(0, Math.max(pieces[at] - x, x - pieces[at + 3]));
            int dz = Math.max(0, Math.max(pieces[at + 2] - z, z - pieces[at + 5]));
            int baseY = pieces[at + 1] + pieces[at + 7], relativeY = y - baseY;
            int adjustment = pieces[at + 6];
            int dy = 0;
            if (adjustment == 1 || adjustment == 2) dy = relativeY;
            else if (adjustment == 3) dy = Math.max(0, Math.max(baseY - y, y - pieces[at + 4]));
            else if (adjustment != 0) dy = Math.max(0, Math.max(pieces[at + 1] - y, y - pieces[at + 4]));
            double value = 0.0;
            if (adjustment == 1) value = bury((double) dx, (double) dy / 2.0, (double) dz);
            else if (adjustment == 2 || adjustment == 3) value = contribution(kernel, dx, dy, dz, relativeY) * 0.8;
            else if (adjustment != 0) value = bury((double) dx / 2.0, (double) dy / 2.0, (double) dz / 2.0) * 0.8;
            sum += value;
        }
        int junctionStart = index[b + 2], junctionEnd = junctionStart + index[b + 3];
        for (int q = junctionStart; q < junctionEnd; q++) {
            int at = q * 3;
            int dx = x - junctions[at], dy = y - junctions[at + 1], dz = z - junctions[at + 2];
            sum += contribution(kernel, dx, dy, dz, dy) * 0.4;
        }
        int enhancedEnd = end + index[b + 4];
        for (int p = end; p < enhancedEnd; p++) {
            int at = p * 8;
            int adaptation = pieces[at + 6];
            if (adaptation < 0) continue;
            int flags = pieces[at + 7];
            double value;
            if ((flags & 1) != 0) {
                int dx = x - pieces[at], dz = z - pieces[at + 2];
                int dy = (flags & 2) != 0 ? pieces[at + 1] - y : y - pieces[at + 1];
                value = enhancedFactor(enhanced, adaptation * 10, dx, dy, dz, dy) * 0.4;
            } else {
                int dx = Math.max(0, Math.max(pieces[at] - x, x - pieces[at + 3]));
                int dy = Math.max(0, Math.max(pieces[at + 1] - y, y - pieces[at + 4]));
                int dz = Math.max(0, Math.max(pieces[at + 2] - z, z - pieces[at + 5]));
                int relativeY = (flags & 2) != 0 ? pieces[at + 4] - y : y - pieces[at + 1];
                value = enhancedFactor(enhanced, adaptation * 10, dx, dy, dz, relativeY) * 0.8;
            }
            sum += value;
        }
        return sum;
    }

    /**
     * Tests the enhanced pieces that mark a block for aquifer override; call only after the graph reaches its beardifier node.
     * @param pieces packed structure pieces and enhanced entries
     * @param index eight-int metadata per listed chunk
     * @param enhanced packed adaptation headers and kernel bits
     * @param listedChunk active index in the batch list
     * @param x sampled block X
     * @param y sampled block Y
     * @param z sampled block Z
     * @return one if a nonzero enhanced contribution has its override bit set, otherwise zero
     */
    @DeviceFunction
    public static int overrides(int[] pieces, int[] index, int[] enhanced, int listedChunk, int x, int y, int z) {
        int b = listedChunk * 8, start = index[b] + index[b + 1], end = start + index[b + 4];
        for (int p = start; p < end; p++) {
            int at = p * 8, adaptation = pieces[at + 6];
            if (adaptation < 0 || enhanced[adaptation * 10 + 8] == 0) continue;
            int flags = pieces[at + 7];
            double value;
            if ((flags & 1) != 0) {
                int dx = x - pieces[at], dz = z - pieces[at + 2];
                int dy = (flags & 2) != 0 ? pieces[at + 1] - y : y - pieces[at + 1];
                value = enhancedFactor(enhanced, adaptation * 10, dx, dy, dz, dy) * 0.4;
            } else {
                int dx = Math.max(0, Math.max(pieces[at] - x, x - pieces[at + 3]));
                int dy = Math.max(0, Math.max(pieces[at + 1] - y, y - pieces[at + 4]));
                int dz = Math.max(0, Math.max(pieces[at + 2] - z, z - pieces[at + 5]));
                int relativeY = (flags & 2) != 0 ? pieces[at + 4] - y : y - pieces[at + 1];
                value = enhancedFactor(enhanced, adaptation * 10, dx, dy, dz, relativeY) * 0.8;
            }
            if (value != 0.0) return 1;
        }
        return 0;
    }

    /**
     * Computes {@code clamp(1 - sqrt(x*x+y*y+z*z)/6, 0, 1)} using vanilla's clamped-map operation order.
     * @param x horizontal distance in blocks
     * @param y scaled vertical distance in blocks
     * @param z horizontal distance in blocks
     * @return bury density in [0,1]
     */
    @DeviceFunction
    public static double bury(double x, double y, double z) {
        return NoiseKernel.clampedMap(Math.sqrt(x * x + y * y + z * z), 0.0, 6.0, 1.0, 0.0);
    }

    /**
     * Computes vanilla's one-step inverse-square-root approximation with the original long bit reinterpretation.
     * With {@code h=n/2}, {@code i=6910469410427058090-(rawBits(n)>>1)}, and {@code x=doubleBits(i)},
     * the returned value is {@code x*(1.5-h*x*x)}. Reassociation would change its result.
     * @param n positive squared distance divided by two
     * @return approximate inverse square root with vanilla's exact bit pattern
     */
    @DeviceFunction
    public static double fastInvSqrt(double n) {
        double half = 0.5 * n;
        long bits = Double.doubleToRawLongBits(n);
        double value = Double.longBitsToDouble(6910469410427058090L - (bits >> 1));
        return value * (1.5 - half * value * value);
    }

    /**
     * Computes {@code -h*fastInvSqrt((dx*dx+h*h+dz*dz)/2)/2 * kernel[z,x,y]}, where h=relativeY+0.5.
     * Kernel coordinates are the integer distances plus radius 12; outside the cube the contribution is zero.
     * @param kernel vanilla 24-cubed Gaussian table
     * @param dx integer X distance in blocks
     * @param dy integer Y kernel distance in blocks
     * @param dz integer Z distance in blocks
     * @param relativeY signed Y distance to the piece's ground level
     * @return unscaled beard contribution
     */
    @DeviceFunction
    public static double contribution(float[] kernel, int dx, int dy, int dz, int relativeY) {
        int i = dx + 12, j = dy + 12, k = dz + 12;
        if (i < 0 || i >= 24 || j < 0 || j >= 24 || k < 0 || k >= 24) return 0.0;
        double h = (double) relativeY + 0.5;
        double squared = (double) dx * (double) dx + h * h + (double) dz * (double) dz;
        double factor = -h * fastInvSqrt(squared / 2.0) / 2.0;
        return factor * (double) kernel[k * 576 + i * 24 + j];
    }

    /**
     * Applies an enhanced adaptation's float kernel to its signed or absolute beard factor.
     * With h=relativeY+0.5, root is inverse sqrt of (dx²+h²+dz²)/2, exact or approximate as the header specifies.
     * YUNG uses abs(h*root/2) times its top/bottom modifier; Integrated uses -h*root/2 and carve/beard gates.
     * @param table packed ten-int headers and Gaussian float bits
     * @param header adaptation header offset in ints
     * @param dx X kernel distance in blocks
     * @param dy Y kernel distance in blocks
     * @param dz Z kernel distance in blocks
     * @param relativeY signed Y relative to the adaptation's chosen base
     * @return unscaled enhanced contribution, zero outside its kernel or when disabled by its gates
     */
    @DeviceFunction
    public static double enhancedFactor(int[] table, int header, int dx, int dy, int dz, int relativeY) {
        int size = table[header], radius = size / 2;
        int i = dx + radius, j = dy + radius, k = dz + radius;
        if (i < 0 || i >= size || j < 0 || j >= size || k < 0 || k >= size) return 0.0;
        float value = Float.intBitsToFloat(table[table[header + 1] + k * size * size + i * size + j]);
        double h = (double) relativeY + 0.5;
        double squared = (double) dx * (double) dx + h * h + (double) dz * (double) dz;
        double root = (table[header + 7] & 2) != 0 ? 1.0 / Math.sqrt(squared / 2.0) : fastInvSqrt(squared / 2.0);
        if ((table[header + 7] & 1) == 0) {
            double factor = Math.abs((h * root) / 2.0);
            int modifier = h > 0.0 ? table[header + 2] : table[header + 3];
            return (factor * (double) value) * (double) modifier;
        }
        double factor = ((-h) * root) / 2.0;
        if (factor > 0.0 && table[header + 5] == 0) return 0.0;
        if (factor < 0.0 && table[header + 4] == 0) return 0.0;
        return factor * (double) value;
    }
}
