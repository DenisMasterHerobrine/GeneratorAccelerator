package dev.denismasterherobrine.generatoraccelerator2.mixin;

import dev.denismasterherobrine.generatoraccelerator2.noise.Ga2BlendedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.Ga2ImprovedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.FusedNoise;
import dev.denismasterherobrine.generatoraccelerator2.noise.NoiseKernels;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.ImprovedNoise;
import net.minecraft.world.level.levelgen.synth.PerlinNoise;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BlendedNoise.class)
public abstract class BlendedNoiseMixin implements Ga2BlendedNoise {
    @Shadow @Final private PerlinNoise minLimitNoise;
    @Shadow @Final private PerlinNoise maxLimitNoise;
    @Shadow @Final private PerlinNoise mainNoise;
    @Shadow @Final private double xzMultiplier;
    @Shadow @Final private double yMultiplier;
    @Shadow @Final private double xzFactor;
    @Shadow @Final private double yFactor;
    @Shadow @Final private double smearScaleMultiplier;

    // Octave data in getOctaveNoise(i) order (index 0 = highest frequency). Null entries mirror vanilla's null levels.
    @Unique private int[][] ga2$mainPerm;
    @Unique private double[] ga2$mainXo, ga2$mainYo, ga2$mainZo;
    @Unique private int[][] ga2$minPerm;
    @Unique private double[] ga2$minXo, ga2$minYo, ga2$minZo;
    @Unique private int[][] ga2$maxPerm;
    @Unique private double[] ga2$maxXo, ga2$maxYo, ga2$maxZo;

    @Inject(
        method = "<init>(Lnet/minecraft/world/level/levelgen/synth/PerlinNoise;Lnet/minecraft/world/level/levelgen/synth/PerlinNoise;Lnet/minecraft/world/level/levelgen/synth/PerlinNoise;DDDDD)V",
        at = @At("RETURN")
    )
    private void ga2$captureOctaves(PerlinNoise min, PerlinNoise max, PerlinNoise main, double xzScale, double yScale, double xzF, double yF, double smear, CallbackInfo ci) {
        int[][] p = new int[8][];
        double[] xo = new double[8], yo = new double[8], zo = new double[8];
        ga2$fill(main, 8, p, xo, yo, zo);
        this.ga2$mainPerm = p; this.ga2$mainXo = xo; this.ga2$mainYo = yo; this.ga2$mainZo = zo;

        p = new int[16][]; xo = new double[16]; yo = new double[16]; zo = new double[16];
        ga2$fill(min, 16, p, xo, yo, zo);
        this.ga2$minPerm = p; this.ga2$minXo = xo; this.ga2$minYo = yo; this.ga2$minZo = zo;

        p = new int[16][]; xo = new double[16]; yo = new double[16]; zo = new double[16];
        ga2$fill(max, 16, p, xo, yo, zo);
        this.ga2$maxPerm = p; this.ga2$maxXo = xo; this.ga2$maxYo = yo; this.ga2$maxZo = zo;
    }

    /** Limit octaves GA2's copy of {@code compute} leaves out ({@link Ga2BlendedNoise}). */
    @Unique private int ga2$limitSkipped;
    /** Set while the count is still to be measured. {@code compute} runs it first. */
    @Unique private volatile Runnable ga2$pending;

    @Override
    public void ga2$setLimitSkip(int count) {
        this.ga2$limitSkipped = Math.max(0, Math.min(16, count));
    }

    @Override
    public void ga2$fixLimitSkip() {
        for (int j = 0; j < this.ga2$limitSkipped; j++) {
            ga2$dropOctave(this.minLimitNoise, j);
            ga2$dropOctave(this.maxLimitNoise, j);
        }
    }

    @Override
    public int ga2$limitOctavesSkipped() {
        return this.ga2$limitSkipped;
    }

    @Override
    public void ga2$setPending(Runnable pending) {
        this.ga2$pending = pending;
    }

    /** Removes the level {@code getOctaveNoise(octave)} returns. Vanilla reads a missing level as no contribution. */
    @Unique
    private static void ga2$dropOctave(PerlinNoise noise, int octave) {
        ImprovedNoise[] levels = ((PerlinNoiseAccessor) noise).ga2$noiseLevels();
        int index = levels.length - 1 - octave;
        if (index >= 0 && index < levels.length) {
            levels[index] = null;
        }
    }

    @Unique
    private static void ga2$fill(PerlinNoise noise, int count, int[][] perm, double[] xo, double[] yo, double[] zo) {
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

    /** Vanilla's loops over the levels' own method, for a level another mod computes differently. */
    @Unique
    private double ga2$levels(DensityFunction.FunctionContext ctx) {
        double d0 = (double) ctx.blockX() * this.xzMultiplier;
        double d1 = (double) ctx.blockY() * this.yMultiplier;
        double d2 = (double) ctx.blockZ() * this.xzMultiplier;
        double d3 = d0 / this.xzFactor;
        double d4 = d1 / this.yFactor;
        double d5 = d2 / this.xzFactor;
        double d6 = this.yMultiplier * this.smearScaleMultiplier;
        double d7 = d6 / this.yFactor;
        double lo = 0.0;
        double hi = 0.0;
        double main = 0.0;
        double f = 1.0;
        for (int i = 0; i < 8; i++) {
            ImprovedNoise level = this.mainNoise.getOctaveNoise(i);
            if (level != null) {
                main += level.noise(PerlinNoise.wrap(d3 * f), PerlinNoise.wrap(d4 * f), PerlinNoise.wrap(d5 * f), d7 * f, d4 * f) / f;
            }
            f /= 2.0;
        }
        double t = (main / 10.0 + 1.0) / 2.0;
        f = 1.0;
        for (int j = 0; j < 16; j++) {
            double x = PerlinNoise.wrap(d0 * f);
            double y = PerlinNoise.wrap(d1 * f);
            double z = PerlinNoise.wrap(d2 * f);
            if (!(t >= 1.0)) {
                ImprovedNoise level = this.minLimitNoise.getOctaveNoise(j);
                if (level != null) {
                    lo += level.noise(x, y, z, d6 * f, d1 * f) / f;
                }
            }
            if (!(t <= 0.0)) {
                ImprovedNoise level = this.maxLimitNoise.getOctaveNoise(j);
                if (level != null) {
                    hi += level.noise(x, y, z, d6 * f, d1 * f) / f;
                }
            }
            f /= 2.0;
        }
        return Mth.clampedLerp(lo / 512.0, hi / 512.0, t) / 128.0;
    }

    /** The body of {@code compute(ctx)}. Same arithmetic as the original compute(), with the octave kernels fused in. Bit-exact. */
    @Unique
    private double ga2$compute(DensityFunction.FunctionContext ctx) {
        if (!NoiseKernels.PERLIN) {
            return this.ga2$levels(ctx);
        }
        Runnable pending = this.ga2$pending;
        if (pending != null) {
            pending.run();
        }
        double d0 = (double) ctx.blockX() * this.xzMultiplier;
        double d1 = (double) ctx.blockY() * this.yMultiplier;
        double d2 = (double) ctx.blockZ() * this.xzMultiplier;
        double d3 = d0 / this.xzFactor;
        double d4 = d1 / this.yFactor;
        double d5 = d2 / this.xzFactor;
        double d6 = this.yMultiplier * this.smearScaleMultiplier;
        double d7 = d6 / this.yFactor;
        double d8 = 0.0;
        double d9 = 0.0;
        double d10 = 0.0;
        double d11 = 1.0;

        int[][] mainPerm = this.ga2$mainPerm;
        double[] mainXo = this.ga2$mainXo, mainYo = this.ga2$mainYo, mainZo = this.ga2$mainZo;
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

        int[][] minPerm = this.ga2$minPerm, maxPerm = this.ga2$maxPerm;
        double[] minXo = this.ga2$minXo, minYo = this.ga2$minYo, minZo = this.ga2$minZo;
        double[] maxXo = this.ga2$maxXo, maxYo = this.ga2$maxYo, maxZo = this.ga2$maxZo;
        // a left-out octave adds nothing, as a level vanilla never made
        int skip = this.ga2$limitSkipped;
        for (int j = 0; j < 16; j++) {
            if (j >= skip) {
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
            }
            d11 /= 2.0;
        }

        // Mth.clampedLerp(d8 / 512.0, d9 / 512.0, d16) / 128.0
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
