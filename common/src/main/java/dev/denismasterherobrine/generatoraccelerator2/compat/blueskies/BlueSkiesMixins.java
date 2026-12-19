package dev.denismasterherobrine.generatoraccelerator2.compat.blueskies;

import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Blue Skies mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class BlueSkiesMixins {
    private BlueSkiesMixins() {}

    public static final String MOD_ID = "blue_skies";
    /**
     * {@code Biome.shouldSnow} returns false at its start above y 145 inside the nature dungeon ({@code preventSnow}, read in 1.3.31).
     * It only turns true into false and changes nothing else. GA2's freeze and snow skip answers false only where vanilla's test is
     * false already, so both hold together.
     */
    public static final String BIOME = "com.legacy.blue_skies.mixin.BiomeMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), BIOME, Set.of("preventSnow"),
            "Blue Skies still keeps snow out of its nature dungeons. GA2 skips the snow test only where it is too warm to snow."));
}
