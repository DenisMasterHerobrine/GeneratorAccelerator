package com.blackgear.vanillabackport.common.level.worldgen.surface;

import java.lang.reflect.Field;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/**
 * Stand-in for Vanilla Backport 1.2.2's spatial noise condition (same class name and fields, no {@code equals}), for GA2's tests without
 * the mod. The mod's context mixin hands out the noise at the block. Here the condition reads the block from the context itself.
 */
public class SpatialNoiseThresholdConditionSource implements SurfaceRules.ConditionSource {
    private final ResourceKey<NormalNoise.NoiseParameters> noise;
    private final double minThreshold;
    private final double maxThreshold;

    public SpatialNoiseThresholdConditionSource(ResourceKey<NormalNoise.NoiseParameters> noise, double minThreshold, double maxThreshold) {
        this.noise = noise;
        this.minThreshold = minThreshold;
        this.maxThreshold = maxThreshold;
    }

    @Override
    public KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() {
        throw new UnsupportedOperationException("test only");
    }

    @Override
    public SurfaceRules.Condition apply(SurfaceRules.Context context) {
        NormalNoise sampler = ((RandomState) read(context, "randomState")).getOrCreateNoise(noise);
        return () -> {
            double v = sampler.getValue((int) read(context, "blockX"), (int) read(context, "blockY"), (int) read(context, "blockZ"));
            return v >= minThreshold && v <= maxThreshold;
        };
    }

    private static Object read(SurfaceRules.Context context, String name) {
        try {
            Field f = SurfaceRules.Context.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(context);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
