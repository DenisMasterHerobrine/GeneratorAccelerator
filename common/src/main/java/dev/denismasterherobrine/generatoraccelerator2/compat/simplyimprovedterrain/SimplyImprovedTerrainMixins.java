package dev.denismasterherobrine.generatoraccelerator2.compat.simplyimprovedterrain;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Simply Improved Terrain mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class SimplyImprovedTerrainMixins {
    private SimplyImprovedTerrainMixins() {}

    public static final String MOD_ID = "simplyimprovedterrain";
    /** Puts the mod's carving over every chunk's final density ({@link DensityCarving}) and keeps the result for its surface check. */
    public static final String NOISE_CHUNK = "jpg.k.simplyimprovedterrain.mixin.MixinNoiseChunk";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.NOISE_FINAL_DENSITY, NOISE_CHUNK, Set.of("carveFinalDensity", "captureBeardifiedFinalDensity"),
            "Simply Improved Terrain's smooth caves still generate. GA2 computes the terrain below them and runs the mod's own carving over it."));
}
