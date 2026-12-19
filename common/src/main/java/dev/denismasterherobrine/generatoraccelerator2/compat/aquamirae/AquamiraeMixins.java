package dev.denismasterherobrine.generatoraccelerator2.compat.aquamirae;

import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Aquamirae mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class AquamiraeMixins {
    private AquamiraeMixins() {}

    public static final String MOD_ID = "aquamirae";
    /**
     * {@code Biome.shouldFreeze} returns false at its start in the ice maze biomes ({@code preventFreezing} in 7.2.0,
     * {@code shouldFreeze$cancelFreezing} in 7.2.13). It only turns true into false and changes nothing else. GA2's freeze and snow skip answers false only where vanilla's test is false
     * already, so both hold together.
     */
    public static final String BIOME = "dev.obscuria.aquamirae.integration.mixin.MixinBiome";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), BIOME, Set.of("preventFreezing", "shouldFreeze$cancelFreezing"),
            "Aquamirae still keeps water in its ice maze from freezing. GA2 skips the freeze test only where it is too warm to freeze."));
}
