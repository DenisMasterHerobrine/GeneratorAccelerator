package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import java.util.Arrays;

/**
 * One noise of a Better Caves carver along a column of blocks. The mod asks its noise library block by block. In a column only the
 * height changes, so the cubic noise here keeps what it made of the lattice planes above and below the block for the next block. The
 * mod's caves scale heights by 0.15, so about seven blocks share the same planes. Every answer has the bits of the library's answer: the
 * same float operations run in the same order.
 */
public interface ColumnNoise {
    /**
     * The noise of the blocks {@code bottomY + at[0]} to {@code bottomY + at[count - 1]} at x and z. Each answer goes to {@code out} at the
     * block's entry of {@code at}.
     */
    void fill(int x, int z, int bottomY, int[] at, int count, double[] out, Buffers buffers);

    /** One thread's arrays for {@link #fill}. */
    final class Buffers {
        private float[] height = new float[0];
        private float[] single = new float[0];
        private float[] sum = new float[0];
        /** The cubic noise: four lattice planes by height & 3, with four values along z each, and the height each place holds. */
        private final float[] plane = new float[16];
        private final int[] planeAt = new int[4];

        private void size(int count) {
            if (this.height.length < count) {
                int length = Math.max(count, 512);
                this.height = new float[length];
                this.single = new float[length];
                this.sum = new float[length];
            }
        }
    }

    /** The settings of one of YUNG's {@code FastNoise} objects and the scale its carver gives the coordinates. */
    record Settings(int seed, float frequency, int octaves, float lacunarity, float gain, float xzScale, float yScale) {}

    /** {@code FastNoise.GetNoise} with ridged fractal simplex noise. */
    static ColumnNoise simplex(Settings settings) {
        return new Ridged(settings, false);
    }

    /** {@code FastNoise.GetNoise} with ridged fractal cubic noise. */
    static ColumnNoise cubic(Settings settings) {
        return new Ridged(settings, true);
    }

    /** {@code SingleSimplexFractalRigidMulti} and {@code SingleCubicFractalRigidMulti}. */
    final class Ridged implements ColumnNoise {
        private static final int X_PRIME = 1619;
        private static final int Y_PRIME = 31337;
        private static final int Z_PRIME = 6971;
        /** {@code GRAD_3D}. */
        private static final float[] GRAD_X = { 1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0, 1, 0, -1, 0 };
        private static final float[] GRAD_Y = { 1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1, 1, -1, 1, -1 };
        private static final float[] GRAD_Z = { 0, 0, 0, 0, 1, 1, -1, -1, 1, 1, -1, -1, 0, 1, 0, -1 };

        private final Settings settings;
        private final boolean cubic;

        private Ridged(Settings settings, boolean cubic) {
            this.settings = settings;
            this.cubic = cubic;
        }

        @Override
        public void fill(int x, int z, int bottomY, int[] at, int count, double[] out, Buffers buffers) {
            Settings s = this.settings;
            buffers.size(count);
            float[] height = buffers.height;
            float[] single = buffers.single;
            float[] sum = buffers.sum;
            float fx = (float) x * s.xzScale * s.frequency;
            float fz = (float) z * s.xzScale * s.frequency;
            for (int n = 0; n < count; n++) {
                height[n] = (float) (bottomY + at[n]) * s.yScale * s.frequency;
            }
            int seed = s.seed;
            this.single(seed, fx, fz, height, count, single, buffers);
            for (int n = 0; n < count; n++) {
                sum[n] = 1.0F - Math.abs(single[n]);
            }
            float amp = 1.0F;
            for (int octave = 1; octave < s.octaves; octave++) {
                fx *= s.lacunarity;
                fz *= s.lacunarity;
                for (int n = 0; n < count; n++) {
                    height[n] *= s.lacunarity;
                }
                amp *= s.gain;
                seed++;
                this.single(seed, fx, fz, height, count, single, buffers);
                for (int n = 0; n < count; n++) {
                    sum[n] -= (1.0F - Math.abs(single[n])) * amp;
                }
            }
            for (int n = 0; n < count; n++) {
                out[at[n]] = sum[n];
            }
        }

        private void single(int seed, float x, float z, float[] y, int count, float[] out, Buffers buffers) {
            if (this.cubic) {
                cubic(seed, x, z, y, count, out, buffers.plane, buffers.planeAt);
            } else {
                for (int n = 0; n < count; n++) {
                    out[n] = simplex(seed, x, y[n], z);
                }
            }
        }

        /** {@code FastFloor}, one too low for a whole negative number, as the library has it. */
        private static int floor(float f) {
            return f >= 0.0F ? (int) f : (int) f - 1;
        }

        private static float value(int hash) {
            return (float) (hash * hash * hash * 60493) / 2.1474836E9F;
        }

        private static float lerp(float a, float b, float c, float d, float t) {
            float p = d - c - (a - b);
            return t * t * t * p + t * t * (a - b - p) + t * (c - a) + b;
        }

        /**
         * {@code SingleCubic}. It interpolates 4x4x4 lattice values along x, then y, then z. The four values left after x belong to a lattice
         * plane and do not depend on the block's height. Neither do the coefficients along y of the blocks between the same two planes.
         */
        private static void cubic(int seed, float x, float z, float[] y, int count, float[] out, float[] plane, int[] planeAt) {
            int x1 = floor(x);
            int z1 = floor(z);
            float xs = x - (float) x1;
            float zs = z - (float) z1;
            int hx0 = seed ^ X_PRIME * (x1 - 1);
            int hx1 = seed ^ X_PRIME * x1;
            int hx2 = seed ^ X_PRIME * (x1 + 1);
            int hx3 = seed ^ X_PRIME * (x1 + 2);
            // no place holds a height that belongs there
            planeAt[0] = 1;
            planeAt[1] = 0;
            planeAt[2] = 0;
            planeAt[3] = 0;
            int cell = 0;
            boolean none = true;
            float p0 = 0, q0 = 0, r0 = 0, b0 = 0, p1 = 0, q1 = 0, r1 = 0, b1 = 0;
            float p2 = 0, q2 = 0, r2 = 0, b2 = 0, p3 = 0, q3 = 0, r3 = 0, b3 = 0;
            for (int n = 0; n < count; n++) {
                float fy = y[n];
                int y1 = floor(fy);
                if (none || y1 != cell) {
                    none = false;
                    cell = y1;
                    for (int j = y1 - 1; j <= y1 + 2; j++) {
                        int place = j & 3;
                        if (planeAt[place] == j) {
                            continue;
                        }
                        planeAt[place] = j;
                        int hy = Y_PRIME * j;
                        for (int k = 0; k < 4; k++) {
                            int hyz = hy ^ Z_PRIME * (z1 - 1 + k);
                            plane[place * 4 + k] = lerp(value(hx0 ^ hyz), value(hx1 ^ hyz), value(hx2 ^ hyz), value(hx3 ^ hyz), xs);
                        }
                    }
                    int a = (y1 - 1 & 3) * 4, b = (y1 & 3) * 4, c = (y1 + 1 & 3) * 4, d = (y1 + 2 & 3) * 4;
                    p0 = plane[d] - plane[c] - (plane[a] - plane[b]);
                    q0 = plane[a] - plane[b] - p0;
                    r0 = plane[c] - plane[a];
                    b0 = plane[b];
                    p1 = plane[d + 1] - plane[c + 1] - (plane[a + 1] - plane[b + 1]);
                    q1 = plane[a + 1] - plane[b + 1] - p1;
                    r1 = plane[c + 1] - plane[a + 1];
                    b1 = plane[b + 1];
                    p2 = plane[d + 2] - plane[c + 2] - (plane[a + 2] - plane[b + 2]);
                    q2 = plane[a + 2] - plane[b + 2] - p2;
                    r2 = plane[c + 2] - plane[a + 2];
                    b2 = plane[b + 2];
                    p3 = plane[d + 3] - plane[c + 3] - (plane[a + 3] - plane[b + 3]);
                    q3 = plane[a + 3] - plane[b + 3] - p3;
                    r3 = plane[c + 3] - plane[a + 3];
                    b3 = plane[b + 3];
                }
                float t = fy - (float) y1;
                float tt = t * t;
                float ttt = tt * t;
                float v0 = ttt * p0 + tt * q0 + t * r0 + b0;
                float v1 = ttt * p1 + tt * q1 + t * r1 + b1;
                float v2 = ttt * p2 + tt * q2 + t * r2 + b2;
                float v3 = ttt * p3 + tt * q3 + t * r3 + b3;
                out[n] = lerp(v0, v1, v2, v3, zs) * 0.2962963F;
            }
        }

        private static float gradient(int seed, int x, int y, int z, float dx, float dy, float dz) {
            int hash = seed ^ X_PRIME * x;
            hash ^= Y_PRIME * y;
            hash ^= Z_PRIME * z;
            hash = hash * hash * hash * 60493;
            hash = hash >> 13 ^ hash;
            int g = hash & 15;
            return dx * GRAD_X[g] + dy * GRAD_Y[g] + dz * GRAD_Z[g];
        }

        /** {@code SingleSimplex}. */
        private static float simplex(int seed, float x, float y, float z) {
            float t = (x + y + z) * 0.33333334F;
            int i = floor(x + t);
            int j = floor(y + t);
            int k = floor(z + t);
            t = (float) (i + j + k) * 0.16666667F;
            float x0 = x - ((float) i - t);
            float y0 = y - ((float) j - t);
            float z0 = z - ((float) k - t);
            int i1, j1, k1, i2, j2, k2;
            if (x0 >= y0) {
                if (y0 >= z0) {
                    i1 = 1;
                    j1 = 0;
                    k1 = 0;
                    i2 = 1;
                    j2 = 1;
                    k2 = 0;
                } else if (x0 >= z0) {
                    i1 = 1;
                    j1 = 0;
                    k1 = 0;
                    i2 = 1;
                    j2 = 0;
                    k2 = 1;
                } else {
                    i1 = 0;
                    j1 = 0;
                    k1 = 1;
                    i2 = 1;
                    j2 = 0;
                    k2 = 1;
                }
            } else if (y0 < z0) {
                i1 = 0;
                j1 = 0;
                k1 = 1;
                i2 = 0;
                j2 = 1;
                k2 = 1;
            } else if (x0 < z0) {
                i1 = 0;
                j1 = 1;
                k1 = 0;
                i2 = 0;
                j2 = 1;
                k2 = 1;
            } else {
                i1 = 0;
                j1 = 1;
                k1 = 0;
                i2 = 1;
                j2 = 1;
                k2 = 0;
            }
            float x1 = x0 - (float) i1 + 0.16666667F;
            float y1 = y0 - (float) j1 + 0.16666667F;
            float z1 = z0 - (float) k1 + 0.16666667F;
            float x2 = x0 - (float) i2 + 0.33333334F;
            float y2 = y0 - (float) j2 + 0.33333334F;
            float z2 = z0 - (float) k2 + 0.33333334F;
            float x3 = x0 + -0.5F;
            float y3 = y0 + -0.5F;
            float z3 = z0 + -0.5F;
            float n0 = 0.0F, n1 = 0.0F, n2 = 0.0F, n3 = 0.0F;
            t = 0.6F - x0 * x0 - y0 * y0 - z0 * z0;
            if (!(t < 0.0F)) {
                t *= t;
                n0 = t * t * gradient(seed, i, j, k, x0, y0, z0);
            }
            t = 0.6F - x1 * x1 - y1 * y1 - z1 * z1;
            if (!(t < 0.0F)) {
                t *= t;
                n1 = t * t * gradient(seed, i + i1, j + j1, k + k1, x1, y1, z1);
            }
            t = 0.6F - x2 * x2 - y2 * y2 - z2 * z2;
            if (!(t < 0.0F)) {
                t *= t;
                n2 = t * t * gradient(seed, i + i2, j + j2, k + k2, x2, y2, z2);
            }
            t = 0.6F - x3 * x3 - y3 * y3 - z3 * z3;
            if (!(t < 0.0F)) {
                t *= t;
                n3 = t * t * gradient(seed, i + 1, j + 1, k + 1, x3, y3, z3);
            }
            return 32.0F * (n0 + n1 + n2 + n3);
        }
    }

    /** The numbers from 0 up, at least {@code length} of them: the heights of a whole column. */
    static int[] upTo(int length, int[] kept) {
        if (kept.length >= length) {
            return kept;
        }
        int[] all = new int[Math.max(length, 512)];
        Arrays.setAll(all, i -> i);
        return all;
    }
}
