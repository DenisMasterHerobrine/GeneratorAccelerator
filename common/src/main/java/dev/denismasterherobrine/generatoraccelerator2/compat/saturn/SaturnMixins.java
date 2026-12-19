package dev.denismasterherobrine.generatoraccelerator2.compat.saturn;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithium.LithiumMixins;
import java.util.List;

/** Saturn mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class SaturnMixins {
    private SaturnMixins() {}

    public static final String MOD_ID = "saturn";

    /**
     * Saturn's {@code leaks.biome_temperature_cache}. It overwrites {@code Biome.getTemperature} to return
     * {@code getHeightAdjustedTemperature}, and drops vanilla's per-thread cache of that value at the end of the constructor.
     * Lithium's {@code world.temperature_cache} does the same. Every temperature therefore stays vanilla's. GA2's GPU surface and
     * the snow and ice column check compute the height-adjusted temperature themselves, so they stay exact.
     */
    public static final String TEMPERATURE = "com.abdelaziz.saturn.mixin.leaks.biome_temperature_cache.BiomeMixin";
    /** The same mixin in Saturn 0.0. */
    public static final String OLD_TEMPERATURE = "com.abdelaziz.saturn.mixin.world.temperature_cache.BiomeMixin";

    private static final String SURFACE = "Saturn's biome temperature change still works. It gives the same values, so GA2's GPU surface stays exact.";
    private static final String CLIMATE = "Saturn's biome temperature change still works. It gives the same values, so GA2 still skips columns too warm to freeze.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, TEMPERATURE, LithiumMixins.GET_TEMPERATURE, SURFACE),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), TEMPERATURE, LithiumMixins.GET_TEMPERATURE, CLIMATE),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, OLD_TEMPERATURE, LithiumMixins.GET_TEMPERATURE, SURFACE),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), OLD_TEMPERATURE, LithiumMixins.GET_TEMPERATURE, CLIMATE));

    /** Nothing to set up. */
    public static void register() {
        for (KnownMixins.Entry e : ENTRIES) {
            CompatAdapters.register(e.hook(), e.mixin(), () -> true);
        }
    }
}
