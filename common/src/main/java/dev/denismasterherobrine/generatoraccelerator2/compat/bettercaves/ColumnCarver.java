package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

/**
 * One carver of a Better Caves layer: which blocks of a column it digs, in the mod's order from the top down.
 *
 * <p>The mod carves a chunk in 4x4 columns. It asks its noises for every block of the four corner columns and interpolates the columns
 * between them, first along x, then along z. It does so for every carver of the layer up to the highest surface, although a column
 * takes at most one carver and stops at that carver's top. Here the corners are asked only for a carver that a column takes, and only as
 * high as those columns need ({@link #prepare}). The caves go further: a block is dug only when every noise reaches the threshold, and an
 * interpolated value never exceeds its corners. So where the first noise stays below the threshold at all four corners, the other
 * noises are not asked.
 */
abstract sealed class ColumnCarver permits ColumnCarver.Caves, ColumnCarver.Caverns {
    /** Columns along a side of the part of a chunk that shares its corners. */
    static final int SIZE = 4;
    /** {@code BCConstants.START_COEFFS} and {@code END_COEFFS}. */
    private static final float[] START = { 3 / 3.0F, 2 / 3.0F, 1 / 3.0F, 0 / 3.0F };
    private static final float[] END = { 0 / 3.0F, 1 / 3.0F, 2 / 3.0F, 3 / 3.0F };

    final ColumnNoise[] noises;
    final int bottomY;
    final int liquidAltitude;
    final float threshold;

    ColumnCarver(ColumnNoise[] noises, int bottomY, int liquidAltitude, float threshold) {
        this.noises = noises;
        this.bottomY = bottomY;
        this.liquidAltitude = liquidAltitude;
        this.threshold = threshold;
    }

    /** The noises at the corners of 4x4 columns, by height above the carver's bottom. */
    static final class Corners {
        /** Per noise the columns (0, 0), (0, 3), (3, 0) and (3, 3). */
        private double[][] values = new double[0][];
        private int height;
        /** Caves: the heights that matter, from the top down. */
        private int[] at = new int[0];
        private boolean[] can = new boolean[0];
        private int count;

        private void size(int noises, int height) {
            if (this.values.length < noises * 4 || this.at.length < height) {
                int length = Math.max(Math.max(height, this.at.length), 256);
                this.values = new double[Math.max(noises * 4, this.values.length)][length];
                this.at = new int[length];
                this.can = new boolean[length];
            }
            this.height = height;
        }

        /** The highest of a noise's four corners. */
        private double highest(int noise, int i) {
            double[][] v = this.values;
            return Math.max(Math.max(v[noise * 4][i], v[noise * 4 + 1][i]), Math.max(v[noise * 4 + 2][i], v[noise * 4 + 3][i]));
        }
    }

    /** One thread's arrays. */
    static final class Buffers {
        final ColumnNoise.Buffers noise = new ColumnNoise.Buffers();
        private int[] all = new int[0];
        private double[][] column = new double[0][];
        /** The heights of the blocks a column loses, from the top down. */
        int[] dug = new int[0];

        private void size(int noises, int height) {
            this.all = ColumnNoise.upTo(height, this.all);
            if (this.column.length < noises || this.dug.length < height) {
                int length = Math.max(Math.max(height, this.dug.length), 256);
                this.column = new double[Math.max(noises, this.column.length)][length];
                this.dug = new int[length];
            }
        }
    }

    /**
     * Asks the noises at the corners of the 4x4 columns from (x, z) on.
     *
     * @param top the highest {@code top} that a {@link #column} of them is asked with
     */
    abstract void prepare(Corners corners, int x, int z, int top, Buffers buffers);

    /**
     * The blocks the column (dx, dz) loses. Their heights go to {@code buffers.dug}.
     *
     * @param top       the column's surface, or the carver's top below it
     * @param smoothAmp how strongly the caverns carve here, less than 1 at the edge of their region
     * @param liquid    whether the column has a liquid. The mod stops above the liquid's altitude in a column without one
     * @return the number of blocks
     */
    abstract int column(Corners corners, int dx, int dz, int top, float smoothAmp, boolean liquid, Buffers buffers);

    /** Asks one noise at the four corners. */
    final void ask(Corners corners, int noise, int x, int z, int[] at, int count, Buffers buffers) {
        double[][] v = corners.values;
        ColumnNoise n = this.noises[noise];
        n.fill(x, z, this.bottomY, at, count, v[noise * 4], buffers.noise);
        n.fill(x, z + SIZE - 1, this.bottomY, at, count, v[noise * 4 + 1], buffers.noise);
        n.fill(x + SIZE - 1, z, this.bottomY, at, count, v[noise * 4 + 2], buffers.noise);
        n.fill(x + SIZE - 1, z + SIZE - 1, this.bottomY, at, count, v[noise * 4 + 3], buffers.noise);
    }

    /** The noise in the column (dx, dz) at the heights {@code at[from..to)}, with the mod's sums and products in its order. */
    private static void interpolate(Corners corners, int noise, int dx, int dz, int[] at, int from, int to, double[] out) {
        double[] v00 = corners.values[noise * 4];
        double[] v03 = corners.values[noise * 4 + 1];
        double[] v30 = corners.values[noise * 4 + 2];
        double[] v33 = corners.values[noise * 4 + 3];
        double xStart = START[dx], xEnd = END[dx], zStart = START[dz], zEnd = END[dz];
        boolean atX = dx == 0 || dx == SIZE - 1;
        boolean atZ = dz == 0 || dz == SIZE - 1;
        if (atX && atZ) {
            double[] corner = dx == 0 ? dz == 0 ? v00 : v03 : dz == 0 ? v30 : v33;
            for (int n = from; n < to; n++) {
                out[at[n]] = corner[at[n]];
            }
        } else if (atZ) {
            double[] a = dz == 0 ? v00 : v03, b = dz == 0 ? v30 : v33;
            for (int n = from; n < to; n++) {
                int i = at[n];
                out[i] = a[i] * xStart + b[i] * xEnd;
            }
        } else if (atX) {
            double[] a = dx == 0 ? v00 : v30, b = dx == 0 ? v03 : v33;
            for (int n = from; n < to; n++) {
                int i = at[n];
                out[i] = a[i] * zStart + b[i] * zEnd;
            }
        } else {
            for (int n = from; n < to; n++) {
                int i = at[n];
                out[i] = (v00[i] * xStart + v30[i] * xEnd) * zStart + (v03[i] * xStart + v33[i] * xEnd) * zEnd;
            }
        }
    }

    /** {@code CaveCarver}: digs where every noise reaches the threshold. */
    static final class Caves extends ColumnCarver {
        private final boolean adjust;
        private final double keepAbove, takeAbove, keepTwoAbove, takeTwoAbove;
        /** The threshold of the blocks 0, 1, 2... below the column's top, where the mod raises it. */
        private final float[] nearTop;
        /**
         * Below this at all four corners, no block between them reaches a threshold. The interpolation's weights add up to a little more
         * than 1, by less than the share taken off here. Negative infinity where a threshold may be lower than the setting.
         */
        private final double limit;

        /** @param surfaceCutoff the mod raises the threshold over this many blocks below the column's top */
        Caves(ColumnNoise[] noises, int bottomY, int liquidAltitude, float threshold, int surfaceCutoff, boolean adjust, float adjustAbove,
              float adjustTwoAbove) {
            super(noises, bottomY, liquidAltitude, threshold);
            this.adjust = adjust;
            this.keepAbove = 1.0F - adjustAbove;
            this.takeAbove = adjustAbove;
            this.keepTwoAbove = 1.0F - adjustTwoAbove;
            this.takeTwoAbove = adjustTwoAbove;
            this.nearTop = new float[Math.max(0, surfaceCutoff + 1)];
            for (int below = 0; below < this.nearTop.length; below++) {
                // not a number for the top block without a cutoff. The mod digs that block
                this.nearTop[below] = threshold * (1.0F + 0.3F * ((float) (surfaceCutoff - below) / (float) surfaceCutoff));
            }
            this.limit = threshold > 0.0F && surfaceCutoff != 0 ? threshold * 0.999999 : Double.NEGATIVE_INFINITY;
        }

        @Override
        void prepare(Corners corners, int x, int z, int top, Buffers buffers) {
            int height = top - this.bottomY + 1;
            if (height <= 0) {
                corners.count = 0;
                return;
            }
            int noises = this.noises.length;
            corners.size(noises, height);
            buffers.size(noises, height);
            boolean[] can = corners.can;
            this.ask(corners, 0, x, z, buffers.all, height, buffers);
            for (int i = 0; i < height; i++) {
                can[i] = !(corners.highest(0, i) < this.limit);
            }
            this.collect(corners);
            for (int noise = 1; noise < noises && corners.count > 0; noise++) {
                this.ask(corners, noise, x, z, corners.at, corners.count, buffers);
                for (int n = 0; n < corners.count; n++) {
                    int i = corners.at[n];
                    can[i] &= !(corners.highest(noise, i) < this.limit);
                }
                this.collect(corners);
            }
        }

        /**
         * The heights a column has to look at: those that can be dug, and one and two blocks above them. A block that is dug passes a share
         * of its noise to those two, which can then be dug as well.
         */
        private void collect(Corners corners) {
            boolean[] can = corners.can;
            int[] at = corners.at;
            int count = 0;
            for (int i = corners.height - 1; i >= 0; i--) {
                if (can[i] || this.adjust && (i > 0 && can[i - 1] || i > 1 && can[i - 2])) {
                    at[count++] = i;
                }
            }
            corners.count = count;
        }

        @Override
        int column(Corners corners, int dx, int dz, int top, float smoothAmp, boolean liquid, Buffers buffers) {
            int[] at = corners.at;
            int count = corners.count;
            int last = top - this.bottomY;
            int from = 0;
            while (from < count && at[from] > last) {
                from++;
            }
            if (from == count) {
                return 0;
            }
            double[][] v = buffers.column;
            int noises = this.noises.length;
            for (int noise = 0; noise < noises; noise++) {
                interpolate(corners, noise, dx, dz, at, from, count, v[noise]);
            }
            if (this.adjust) {
                for (int n = from; n < count; n++) {
                    int i = at[n];
                    if (this.reaches(v, noises, i, last)) {
                        this.passOn(v, noises, i, last);
                    }
                }
            }
            int[] dug = buffers.dug;
            int found = 0;
            for (int n = from; n < count; n++) {
                int i = at[n];
                int y = this.bottomY + i;
                if (!liquid && y <= this.liquidAltitude) {
                    break;
                }
                if (this.reaches(v, noises, i, last)) {
                    dug[found++] = y;
                }
            }
            return found;
        }

        private boolean reaches(double[][] v, int noises, int i, int last) {
            int below = last - i;
            double needed = below < this.nearTop.length ? this.nearTop[below] : this.threshold;
            for (int noise = 0; noise < noises; noise++) {
                if (v[noise][i] < needed) {
                    return false;
                }
            }
            return true;
        }

        /** {@code preprocessCaveNoiseCol} for a block that is dug: its noise passes to the one and two blocks above. */
        private void passOn(double[][] v, int noises, int i, int last) {
            if (i < last) {
                for (int noise = 0; noise < noises; noise++) {
                    double[] c = v[noise];
                    c[i + 1] = this.keepAbove * c[i + 1] + this.takeAbove * c[i];
                }
            }
            if (i < last - 1) {
                for (int noise = 0; noise < noises; noise++) {
                    double[] c = v[noise];
                    c[i + 2] = this.keepTwoAbove * c[i + 2] + this.takeTwoAbove * c[i];
                }
            }
        }
    }

    /** {@code CavernCarver}: digs where the product of the noises stays below the threshold. */
    static final class Caverns extends ColumnCarver {
        private final int bottomBoundary;

        Caverns(ColumnNoise[] noises, int bottomY, int liquidAltitude, float threshold, boolean floored) {
            super(noises, bottomY, liquidAltitude, threshold);
            this.bottomBoundary = !floored ? bottomY + 3 : bottomY < liquidAltitude ? liquidAltitude + 8 : bottomY + 7;
        }

        @Override
        void prepare(Corners corners, int x, int z, int top, Buffers buffers) {
            int height = top - 2 - this.bottomY + 1;
            if (height <= 0) {
                return;
            }
            int noises = this.noises.length;
            corners.size(noises, height);
            buffers.size(noises, height);
            for (int noise = 0; noise < noises; noise++) {
                this.ask(corners, noise, x, z, buffers.all, height, buffers);
            }
        }

        @Override
        int column(Corners corners, int dx, int dz, int top, float smoothAmp, boolean liquid, Buffers buffers) {
            int topY = top - 2;
            int lowest = liquid ? this.bottomY : Math.max(this.bottomY, this.liquidAltitude + 1);
            if (topY < lowest) {
                return 0;
            }
            double[][] v = buffers.column;
            int noises = this.noises.length;
            for (int noise = 0; noise < noises; noise++) {
                interpolate(corners, noise, dx, dz, buffers.all, lowest - this.bottomY, topY - this.bottomY + 1, v[noise]);
            }
            int topBoundary = topY - 6;
            int[] dug = buffers.dug;
            int found = 0;
            for (int y = topY; y >= lowest; y--) {
                float noise = 1.0F;
                for (int n = 0; n < noises; n++) {
                    noise *= (float) v[n][y - this.bottomY];
                }
                float needed = this.threshold;
                if (y >= topBoundary) {
                    needed *= (float) (y - topY) / (float) (topBoundary - topY);
                }
                if (y < this.bottomBoundary) {
                    needed *= (float) (y - this.bottomY) / (float) (this.bottomBoundary - this.bottomY);
                }
                if (smoothAmp < 1.0F) {
                    needed *= smoothAmp;
                }
                if (noise < needed) {
                    dug[found++] = y;
                }
            }
            return found;
        }
    }
}
