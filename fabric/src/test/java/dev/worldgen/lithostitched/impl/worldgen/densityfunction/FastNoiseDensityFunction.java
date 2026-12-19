package dev.worldgen.lithostitched.impl.worldgen.densityfunction;

import dev.worldgen.lithostitched.api.worldgen.densityfunction.fastnoise.FastNoiseConfig;
import net.minecraft.core.Holder;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/** Stand-in for Lithostitched 1.8.1's {@code fast_noise} (same class name, record shape and code), for GA2's tests without the mod. */
public record FastNoiseDensityFunction(Holder<FastNoiseConfig> config, double xzScale, double yScale, DensityFunction shiftX, DensityFunction shiftY,
                                       DensityFunction shiftZ) implements DensityFunction {
    @Override
    public double compute(FunctionContext context) {
        return this.config.value().sample((double) context.blockX() * this.xzScale + this.shiftX.compute(context),
            (double) context.blockY() * this.yScale + this.shiftY.compute(context), (double) context.blockZ() * this.xzScale + this.shiftZ.compute(context));
    }

    @Override
    public void fillArray(double[] doubles, ContextProvider contextProvider) {
        contextProvider.fillAllDirectly(doubles, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return new FastNoiseDensityFunction(this.config, this.xzScale, this.yScale, this.shiftX.mapAll(visitor), this.shiftY.mapAll(visitor), this.shiftZ.mapAll(visitor));
    }

    @Override
    public double minValue() {
        return -1.0;
    }

    @Override
    public double maxValue() {
        return 1.0;
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return null;
    }
}
