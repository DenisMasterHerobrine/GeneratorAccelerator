package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import dev.denismasterherobrine.generatoraccelerator2.gpu.GpuAquifer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Marks GA2's GPU aquifer for the mixin plugin, which adds Better Caves' {@code ILiquidRegionsProvider} to it
 * ({@code BetterCavesMixins.provideRegions}). GA2 compiles without the mod, so the interface cannot be named here.
 */
@Mixin(GpuAquifer.class)
public abstract class GpuAquiferMixin {}
