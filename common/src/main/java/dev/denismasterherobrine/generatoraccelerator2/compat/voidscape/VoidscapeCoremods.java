package dev.denismasterherobrine.generatoraccelerator2.compat.voidscape;

import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Voidscape's coremods ({@code nosnow.js}) in code that GA2 takes over, named as {@code compat.Coremods} names them
 * ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it.
 */
public final class VoidscapeCoremods {
    private VoidscapeCoremods() {}

    public static final String MOD_ID = "voidscape";
    /**
     * After each {@code true} that {@code Biome.shouldSnow} and {@code shouldFreeze} return, {@code ASMHooks.shouldSnow(true, biome,
     * level)} answers false for Voidscape's own biomes (read in 1.5.389). Both methods return false for a warm biome before any
     * {@code true}, and GA2 skips them only for biomes that warm.
     */
    public static final String CHANGE = "coremod tamaized/voidscape/asm/ASMHooks";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey("climate"), CHANGE, Set.of("shouldSnow"),
            "Voidscape still keeps snow and ice out of its own biomes. GA2 skips the snow and ice tests only where it is too warm for them."));
}
