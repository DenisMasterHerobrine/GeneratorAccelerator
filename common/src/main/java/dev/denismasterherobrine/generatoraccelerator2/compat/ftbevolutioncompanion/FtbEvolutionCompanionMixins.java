package dev.denismasterherobrine.generatoraccelerator2.compat.ftbevolutioncompanion;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * FTB Evolution Companion mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin
 * reads it.
 */
public final class FtbEvolutionCompanionMixins {
    private FtbEvolutionCompanionMixins() {}

    public static final String MOD_ID = "ftbevolutioncompanion";
    /**
     * The spawn pyramid's biome. {@code getNoiseBiome} of the overworld's source answers the pack's pyramid biome inside a
     * configured block box ({@code PyramidBiome.override}). The box and the source are set when the level loads. So the answer
     * depends on the position alone, and a kept answer stays right.
     */
    public static final String MULTI_NOISE_SOURCE = "dev.ftb.mods.ftbevolutioncompanion.mixin.MultiNoiseBiomeSourceMixin";
    /** The same override on Lithostitched's biome injector source, which wraps the overworld's source. */
    public static final String INJECTOR_SOURCE = "dev.ftb.mods.ftbevolutioncompanion.mixin.InjectorBiomeSourceMixin";
    /** Mixin merges {@code ftbevolutioncompanion$pyramidBiome} as {@code handler$...$ftbevolutioncompanion$pyramidBiome}. */
    private static final String HANDLER = "pyramidBiome";
    private static final String WHAT = "The spawn pyramid keeps its biome. A biome that other mods ask for outside the chunks being "
        + "decorated is looked up once with the mod's code and kept.";

    private static final String GPU = "The spawn pyramid keeps its biome. The GPU fills the biomes of every chunk outside its box, the CPU those inside.";

    /**
     * {@code propagateIncreases} reads a stored light level through {@code ftbevo$skipMissingSection}: a section without light data
     * answers 16, which no queued level matches, so the entry is skipped instead of failing (read in 26.1.2.24). GA2's light paths skip
     * such entries the same way ({@code mixin.light.LightEngineMixin}, {@code parallellight.Propagator}).
     */
    public static final String MISSING_SECTION_GUARD = "dev.ftb.mods.ftbevolutioncompanion.mixin.LightEngineMissingSectionGuardMixin";
    private static final String LIGHT = "Light updates still skip sections without light data, as FTB Evolution Companion makes them. GA2's faster light does the same.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.BIOME_ANSWERS, MULTI_NOISE_SOURCE, Set.of(HANDLER), WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.BIOME_ANSWERS, INJECTOR_SOURCE, Set.of(HANDLER), WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_BIOMES, MULTI_NOISE_SOURCE, Set.of(HANDLER), GPU),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_BIOMES, INJECTOR_SOURCE, Set.of(HANDLER), GPU),
        new KnownMixins.Entry(MOD_ID, HookTargets.LIGHT_ENGINE, MISSING_SECTION_GUARD, Set.of("skipMissingSection"), LIGHT),
        new KnownMixins.Entry(MOD_ID, HookTargets.LIGHT_PARALLEL, MISSING_SECTION_GUARD, Set.of("skipMissingSection"), LIGHT));
}
