package dev.denismasterherobrine.generatoraccelerator2.compat.terrablender.mixin;

import com.google.common.base.Suppliers;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import org.spongepowered.asm.mixin.Dynamic;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Vanilla's biome source keeps its set of possible biomes. TerraBlender replaces it with a supplier that makes the set again from a
 * list on every call, and every chunk's decoration asks for it: 3.5 to 5.7% of the workers' time. The list never changes once
 * TerraBlender set the supplier, so this mixin keeps the first set, in the same order. Callers get it unmodifiable, as vanilla's
 * is. Applied only with the TerraBlender code it was written against ({@code TerraBlenderMixins.biomeListKnown}). It has a higher
 * priority than TerraBlender's mixin, so it can inject into the merged method.
 */
@Mixin(value = BiomeSource.class, priority = 2000)
public abstract class BiomeSourceBiomesMixin {
    @Shadow
    @Final
    @Mutable
    private Supplier<Set<Holder<Biome>>> possibleBiomes;

    @Dynamic("merged by TerraBlender's MixinBiomeSource")
    @Inject(method = "appendDeferredBiomesList", at = @At("RETURN"), require = 0)
    private void ga2$keepBiomes(List<Holder<Biome>> added, CallbackInfo ci) {
        Supplier<Set<Holder<Biome>>> made = this.possibleBiomes;
        this.possibleBiomes = Suppliers.memoize(() -> Collections.unmodifiableSet(made.get()));
    }
}
