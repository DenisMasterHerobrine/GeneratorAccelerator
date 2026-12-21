package dev.denismasterherobrine.generatoraccelerator2.dfc.ir;

import dev.denismasterherobrine.generatoraccelerator2.mixin.BlendedNoiseAccessor;
import dev.denismasterherobrine.generatoraccelerator2.noise.Ga2BlendedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.Ga2ImprovedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.FusedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.NoiseKernels;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import java.util.Arrays;

/**
 * Flattened {@link BlendedNoise}; {@link #compute} mirrors the vanilla method operation by operation. Where another mod computes the
 * noise differently ({@link #foreign}), every value comes from the noise itself.
 */
public final class BlendedSpec {
    public final BlendedNoise source;
    // Octave data in getOctaveNoise(i) order (index 0 = highest frequency). Null entries mirror vanilla's null levels.
    public final int[][] mainPerm;
    public final double[] mainXo, mainYo, mainZo;
    public final int[][] minPerm;
    public final double[] minXo, minYo, minZo;
    public final int[][] maxPerm;
    public final double[] maxXo, maxYo, maxZo;
    public final double xzMultiplier, yMultiplier, xzFactor, yFactor, smearScaleMultiplier, maxValue;

    private BlendedSpec(BlendedNoise source) {
        BlendedNoiseAccessor b = (BlendedNoiseAccessor) source;
        this.source = source;
        this.mainPerm = new int[8][]; this.mainXo = new double[8]; this.mainYo = new double[8]; this.mainZo = new double[8];
        fill(b.ga2$mainNoise(), 8, mainPerm, mainXo, mainYo, mainZo);
        this.minPerm = new int[16][]; this.minXo = new double[16]; this.minYo = new double[16]; this.minZo = new double[16];
        fill(b.ga2$minLimitNoise(), 16, minPerm, minXo, minYo, minZo);
        this.maxPerm = new int[16][]; this.maxXo = new double[16]; this.maxYo = new double[16]; this.maxZo = new double[16];
        fill(b.ga2$maxLimitNoise(), 16, maxPerm, maxXo, maxYo, maxZo);
        this.xzMultiplier = b.ga2$xzMultiplier();
        this.yMultiplier = b.ga2$yMultiplier();
        this.xzFactor = b.ga2$xzFactor();
        this.yFactor = b.ga2$yFactor();
        this.smearScaleMultiplier = b.ga2$smearScaleMultiplier();
        this.maxValue = source.maxValue();
    }

    /** Holds the comparison of a fixed noise with its copy, made on first use. */
    private static final class Foreign {
        static final boolean VALUE = !NoiseKernels.PERLIN || !matches();

        private static boolean matches() {
            BlendedNoise noise = new BlendedNoise(new LegacyRandomSource(0x6A2L), 0.25, 0.125, 80.0, 160.0, 8.0);
            BlendedSpec copy = new BlendedSpec(noise);
            for (int i = 0; i < 24; i++) {
                int x = i * 1117 - 9000;
                int y = i * 13 - 64;
                int z = 7000 - i * 733;
                if (!NoiseKernels.same(noise.compute(new DensityFunction.SinglePointContext(x, y, z)), copy.sums(x, y, z))) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Whether the game's old blended noise gives other values than this copy. */
    public static boolean foreign() {
        return Foreign.VALUE;
    }

    public static BlendedSpec of(BlendedNoise noise) {
        return new BlendedSpec(noise);
    }

    /** The limit noises' octaves as vanilla made them. {@link #minPerm} and {@link #maxPerm} lose the ones left out. */
    private int[][] fullMinPerm;
    private int[][] fullMaxPerm;
    /** Limit octaves left out of both limit sums ({@link #setLimitSkip}), 0 for vanilla's noise. */
    private int limitSkipped;
    /**
     * Set while the number of octaves to leave out is still to be measured ({@code TerrainDetail}). Every reader of the octaves runs
     * it first. It decides the number, sets it here and clears this field. Other threads wait inside it meanwhile.
     */
    public volatile Runnable pending;

    public int limitOctavesSkipped() {
        return limitSkipped;
    }

    /** Runs {@link #pending}, if any. Call before reading the octave arrays from outside this class. */
    public void resolve() {
        Runnable p = pending;
        if (p != null) {
            p.run();
        }
    }

    /**
     * Leaves out the limit octaves below {@code count} (index 0 is the finest, as in {@code BlendedNoise.compute}'s loop), here and
     * in GA2's copy of vanilla's method ({@link Ga2BlendedNoise}). A left-out octave reads as a level vanilla never made, so this
     * spec, the programs compiled from it and tables built from it later all compute the same noise. A smaller count brings octaves
     * back. Only the thread deciding the count may call it while others could read ({@link #pending}).
     */
    public void setLimitSkip(int count) {
        int n = Math.max(0, Math.min(16, count));
        if (fullMinPerm == null) {
            fullMinPerm = minPerm.clone();
            fullMaxPerm = maxPerm.clone();
        }
        for (int j = 0; j < 16; j++) {
            minPerm[j] = j < n ? null : fullMinPerm[j];
            maxPerm[j] = j < n ? null : fullMaxPerm[j];
        }
        limitSkipped = n;
        ((Ga2BlendedNoise) source).ga2$setLimitSkip(n);
    }

    /** Makes the current count final: the source noise drops the octaves from its own levels, for vanilla's method and other readers. */
    public void fixLimitSkip() {
        ((Ga2BlendedNoise) source).ga2$fixLimitSkip();
    }

    private static void fill(PerlinNoise noise, int count, int[][] perm, double[] xo, double[] yo, double[] zo) {
        for (int i = 0; i < count; i++) {
            ImprovedNoise level = noise.getOctaveNoise(i);
            if (level != null) {
                perm[i] = ((Ga2ImprovedNoise) (Object) level).ga2$perm();
                xo[i] = level.xo;
                yo[i] = level.yo;
                zo[i] = level.zo;
            }
        }
    }

    public Column newColumn() {
        return new Column(this);
    }

    /**
     * A bound of {@link #compute}'s magnitude, far below vanilla's {@code maxValue} (which bounds the sums before their scaling).
     * An octave of {@code ImprovedNoise.noise} is a convex combination of its corners' gradient terms. The smear replaces the y
     * distance {@code fy} by {@code fy - d6} with {@code 0 <= d6 <= d7 + e * yScale}, where {@code d7 <= fy} and {@code e} is
     * vanilla's 1e-7. So both corners' y distances stay within {@code 1 + e * yScale}, and an octave stays within
     * {@link FusedNoise#SMEARED_BOUND} plus that excess. Each limit sum then stays within its octaves' weighted bounds, and the
     * result lies between the two sums, scaled down by 512 and 128. Widened for the roundings. Infinite for a smear that is not a
     * positive number, which vanilla's codec never makes.
     */
    public double bound() {
        if (foreign()) {
            return maxValue;
        }
        double smear = yMultiplier * smearScaleMultiplier;
        if (!(smear >= 0.0) || !Double.isFinite(smear)) {
            return Double.POSITIVE_INFINITY;
        }
        double min = 0.0;
        double max = 0.0;
        double weight = 1.0;
        for (int j = 0; j < 16; j++) {
            // the octave's yScale is the smear divided by its weight
            double octave = FusedNoise.SMEARED_BOUND + 1.1E-7 * smear / weight;
            if (minPerm[j] != null) {
                min += octave * weight;
            }
            if (maxPerm[j] != null) {
                max += octave * weight;
            }
            weight *= 2.0;
        }
        return Math.max(min, max) / 512.0 / 128.0 * (1.0 + 1e-6);
    }

    /** Per-column state for {@link #compute}: x/z halves of all 40 octaves once per column, y half per corner. */
    public static final class Column {
        private final BlendedSpec s;
        private final int[] mA = new int[8], mB = new int[8], mZ = new int[8];
        private final double[] mfx = new double[8], mfxm = new double[8], mfz = new double[8], mfzm = new double[8], msx = new double[8], msz = new double[8];
        private final int[] nA = new int[16], nB = new int[16], nZ = new int[16];
        private final double[] nfx = new double[16], nfxm = new double[16], nfz = new double[16], nfzm = new double[16], nsx = new double[16], nsz = new double[16];
        private final int[] xA = new int[16], xB = new int[16], xZ = new int[16];
        private final double[] xfx = new double[16], xfxm = new double[16], xfz = new double[16], xfzm = new double[16], xsx = new double[16], xsz = new double[16];
        /** Per octave the lattice y of its gradient terms (MIN_VALUE: none since prepare) and the terms ({@link FusedNoise#terms}). */
        private final int[] mTy = new int[8], nTy = new int[16], xTy = new int[16];
        private final double[] mT = new double[8 * FusedNoise.TERMS], nT = new double[16 * FusedNoise.TERMS], xT = new double[16 * FusedNoise.TERMS];
        /**
         * Per octave: whether the octave's last corner also missed its stored cell. As in {@link NoiseSpec}'s branches, fine
         * octaves then skip the terms.
         */
        private final boolean[] mMiss = new boolean[8], nMiss = new boolean[16], xMiss = new boolean[16];

        /** The prepared column of a {@link #foreign} noise. */
        private int x;
        private int z;

        private Column(BlendedSpec s) {
            this.s = s;
        }

        private static void prep(int[] perm, double xo, double zo, double wx, double wz, int i, int[] A, int[] B, int[] Z,
                                 double[] fx, double[] fxm, double[] fz, double[] fzm, double[] sx, double[] sz) {
            double dx = wx + xo;
            double dz = wz + zo;
            int ix = FusedNoise.floor(dx);
            int iz = FusedNoise.floor(dz);
            double ffx = dx - (double) ix;
            double ffz = dz - (double) iz;
            int X = ix & 255;
            A[i] = perm[X];
            B[i] = perm[X + 1];
            Z[i] = iz & 255;
            fx[i] = ffx;
            fxm[i] = ffx - 1.0;
            fz[i] = ffz;
            fzm[i] = ffz - 1.0;
            sx[i] = FusedNoise.smooth(ffx);
            sz[i] = FusedNoise.smooth(ffz);
        }

        public void prepare(int bx, int bz) {
            if (foreign()) {
                x = bx;
                z = bz;
                return;
            }
            Runnable pending = s.pending;
            if (pending != null) {
                pending.run();
            }
            Arrays.fill(mTy, Integer.MIN_VALUE);
            Arrays.fill(nTy, Integer.MIN_VALUE);
            Arrays.fill(xTy, Integer.MIN_VALUE);
            Arrays.fill(mMiss, false);
            Arrays.fill(nMiss, false);
            Arrays.fill(xMiss, false);
            double d0 = (double) bx * s.xzMultiplier;
            double d2 = (double) bz * s.xzMultiplier;
            double d3 = d0 / s.xzFactor;
            double d5 = d2 / s.xzFactor;
            double d11 = 1.0;
            for (int i = 0; i < 8; i++) {
                if (s.mainPerm[i] != null) {
                    prep(s.mainPerm[i], s.mainXo[i], s.mainZo[i], FusedNoise.wrap(d3 * d11), FusedNoise.wrap(d5 * d11), i, mA, mB, mZ, mfx, mfxm, mfz, mfzm, msx, msz);
                }
                d11 /= 2.0;
            }
            d11 = 1.0;
            for (int j = 0; j < 16; j++) {
                double w0 = FusedNoise.wrap(d0 * d11);
                double w2 = FusedNoise.wrap(d2 * d11);
                if (s.minPerm[j] != null) {
                    prep(s.minPerm[j], s.minXo[j], s.minZo[j], w0, w2, j, nA, nB, nZ, nfx, nfxm, nfz, nfzm, nsx, nsz);
                }
                if (s.maxPerm[j] != null) {
                    prep(s.maxPerm[j], s.maxXo[j], s.maxZo[j], w0, w2, j, xA, xB, xZ, xfx, xfxm, xfz, xfzm, xsx, xsz);
                }
                d11 /= 2.0;
            }
        }

        /**
         * The y half of {@link FusedNoise#noiseY} for one octave, over the gradient terms of its lattice cell. The terms are
         * kept while the octave stays in that cell.
         */
        private static double octaveY(int[] perm, double yo, double wy, double yScale, double yMax, int i, int[] A, int[] B, int[] Z,
                                      double[] fx, double[] fxm, double[] fz, double[] fzm, double[] sx, double[] sz, int[] termY, double[] terms,
                                      boolean[] missed) {
            double dy = wy + yo;
            int iy = FusedNoise.floor(dy);
            double fy = dy - (double) iy;
            double d6;
            if (yScale != 0.0) {
                double d7 = (yMax >= 0.0 && yMax < fy) ? yMax : fy;
                d6 = (double) FusedNoise.floor(d7 / yScale + SHIFT_UP_EPSILON) * yScale;
            } else {
                d6 = 0.0;
            }
            int t = i * FusedNoise.TERMS;
            if (FusedNoise.TERM_CACHE != FusedNoise.TERMS_NEVER && termY[i] == iy) {
                missed[i] = false;
                return FusedNoise.cornersTerms(terms, t, sx[i], sz[i], fy - d6, fy);
            }
            if (FusedNoise.TERM_CACHE == FusedNoise.TERMS_NEVER || FusedNoise.TERM_CACHE == FusedNoise.TERMS_AUTO && missed[i]) {
                // a fine octave: the kernel straight from the hashes, the same operations as the terms' path
                return FusedNoise.cornersColumn(perm, A[i], B[i], Z[i], fx[i], fxm[i], fz[i], fzm[i], sx[i], sz[i], iy, fy - d6, fy);
            }
            missed[i] = true;
            FusedNoise.terms(perm, A[i], B[i], Z[i], iy, fx[i], fxm[i], fz[i], fzm[i], terms, t);
            termY[i] = iy;
            return FusedNoise.cornersTerms(terms, t, sx[i], sz[i], fy - d6, fy);
        }

        public double value(int by) {
            if (foreign()) {
                return s.source.compute(new DensityFunction.SinglePointContext(x, by, z));
            }
            double d1 = (double) by * s.yMultiplier;
            double d4 = d1 / s.yFactor;
            double d6 = s.yMultiplier * s.smearScaleMultiplier;
            double d7 = d6 / s.yFactor;
            double d8 = 0.0;
            double d9 = 0.0;
            double d10 = 0.0;
            double d11 = 1.0;
            for (int i = 0; i < 8; i++) {
                if (s.mainPerm[i] != null) {
                    d10 += octaveY(s.mainPerm[i], s.mainYo[i], FusedNoise.wrap(d4 * d11), d7 * d11, d4 * d11, i, mA, mB, mZ, mfx, mfxm, mfz, mfzm, msx, msz, mTy, mT, mMiss) / d11;
                }
                d11 /= 2.0;
            }
            double d16 = (d10 / 10.0 + 1.0) / 2.0;
            boolean flag1 = d16 >= 1.0;
            boolean flag2 = d16 <= 0.0;
            d11 = 1.0;
            for (int j = 0; j < 16; j++) {
                double d13 = FusedNoise.wrap(d1 * d11);
                double d15 = d6 * d11;
                if (!flag1 && s.minPerm[j] != null) {
                    d8 += octaveY(s.minPerm[j], s.minYo[j], d13, d15, d1 * d11, j, nA, nB, nZ, nfx, nfxm, nfz, nfzm, nsx, nsz, nTy, nT, nMiss) / d11;
                }
                if (!flag2 && s.maxPerm[j] != null) {
                    d9 += octaveY(s.maxPerm[j], s.maxYo[j], d13, d15, d1 * d11, j, xA, xB, xZ, xfx, xfxm, xfz, xfzm, xsx, xsz, xTy, xT, xMiss) / d11;
                }
                d11 /= 2.0;
            }
            double lo = d8 / 512.0;
            double hi = d9 / 512.0;
            double r;
            if (d16 < 0.0) {
                r = lo;
            } else if (d16 > 1.0) {
                r = hi;
            } else {
                r = lo + d16 * (hi - lo);
            }
            return r / 128.0;
        }
    }

    private static final double SHIFT_UP_EPSILON = (double) 1.0E-7F;

    /** Bit-exact {@code BlendedNoise.compute}. */
    public double compute(int bx, int by, int bz) {
        return foreign() ? source.compute(new DensityFunction.SinglePointContext(bx, by, bz)) : sums(bx, by, bz);
    }

    private double sums(int bx, int by, int bz) {
        Runnable pending = this.pending;
        if (pending != null) {
            pending.run();
        }
        double d0 = (double) bx * this.xzMultiplier;
        double d1 = (double) by * this.yMultiplier;
        double d2 = (double) bz * this.xzMultiplier;
        double d3 = d0 / this.xzFactor;
        double d4 = d1 / this.yFactor;
        double d5 = d2 / this.xzFactor;
        double d6 = this.yMultiplier * this.smearScaleMultiplier;
        double d7 = d6 / this.yFactor;
        double d8 = 0.0;
        double d9 = 0.0;
        double d10 = 0.0;
        double d11 = 1.0;
        for (int i = 0; i < 8; i++) {
            int[] perm = mainPerm[i];
            if (perm != null) {
                d10 += FusedNoise.noiseY(perm, mainXo[i], mainYo[i], mainZo[i],
                    FusedNoise.wrap(d3 * d11), FusedNoise.wrap(d4 * d11), FusedNoise.wrap(d5 * d11), d7 * d11, d4 * d11) / d11;
            }
            d11 /= 2.0;
        }
        double d16 = (d10 / 10.0 + 1.0) / 2.0;
        boolean flag1 = d16 >= 1.0;
        boolean flag2 = d16 <= 0.0;
        d11 = 1.0;
        for (int j = 0; j < 16; j++) {
            double d12 = FusedNoise.wrap(d0 * d11);
            double d13 = FusedNoise.wrap(d1 * d11);
            double d14 = FusedNoise.wrap(d2 * d11);
            double d15 = d6 * d11;
            if (!flag1) {
                int[] perm = minPerm[j];
                if (perm != null) {
                    d8 += FusedNoise.noiseY(perm, minXo[j], minYo[j], minZo[j], d12, d13, d14, d15, d1 * d11) / d11;
                }
            }
            if (!flag2) {
                int[] perm = maxPerm[j];
                if (perm != null) {
                    d9 += FusedNoise.noiseY(perm, maxXo[j], maxYo[j], maxZo[j], d12, d13, d14, d15, d1 * d11) / d11;
                }
            }
            d11 /= 2.0;
        }
        double lo = d8 / 512.0;
        double hi = d9 / 512.0;
        double r;
        if (d16 < 0.0) {
            r = lo;
        } else if (d16 > 1.0) {
            r = hi;
        } else {
            r = lo + d16 * (hi - lo);
        }
        return r / 128.0;
    }
}
