package dev.denismasterherobrine.generatoraccelerator2.compat.atmospheric;

import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Atmospheric mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class AtmosphericMixins {
    private AtmosphericMixins() {}

    public static final String MOD_ID = "atmospheric";
    /**
     * {@code Biome.shouldSnow}: at its start, where {@code warmEnoughToRain} is false, Atmospheric swaps a cactus under the snow for its
     * snowy one, written through the level ({@code shouldSnow}, read in 7.0.1 and 7.1.1). It answers nothing itself. GA2 skips the
     * method only for biomes where {@code warmEnoughToRain} holds at every height ({@code features.fast.WarmBiomes}).
     */
    public static final String BIOME = "com.teamabnormals.atmospheric.core.mixin.BiomeMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), BIOME, Set.of("shouldSnow"),
            "Atmospheric's snowy cacti still generate. GA2 only skips the snow check where it is too warm for snow."));
}
