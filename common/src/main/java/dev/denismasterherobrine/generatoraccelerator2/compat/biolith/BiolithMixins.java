package dev.denismasterherobrine.generatoraccelerator2.compat.biolith;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Biolith mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class BiolithMixins {
    private BiolithMixins() {}

    public static final String MOD_ID = "biolith";
    /**
     * Runs the surface builders that mods register with Biolith around two of the per-column biome tests. These are the
     * eroded badlands test ({@code injectSurfaceBuilders}) and the frozen ocean test after the rule walk
     * ({@code injectLateSurfaceBuilders}). In Biolith 1.0 they are the frozen ocean test and the deep frozen ocean test.
     */
    public static final String SURFACE = "com.terraformersmc.biolith.impl.mixin.MixinSurfaceBuilder";
    /** {@link #SURFACE} under its name since Biolith 3.6. */
    public static final String SURFACE_SYSTEM = "com.terraformersmc.biolith.impl.mixin.MixinSurfaceSystem";
    /**
     * On the first {@code MultiNoiseBiomeSource.parameters()} call, builds the overworld and nether parameter lists with
     * Biolith's biomes injected ({@code injectEntries}). Later calls return that list. Every call enters the biome source's
     * monitor.
     */
    public static final String PARAMETERS = "com.terraformersmc.biolith.impl.mixin.MixinMultiNoiseBiomeSource";

    private static final Set<String> SURFACE_HANDLERS = Set.of("injectSurfaceBuilders", "injectLateSurfaceBuilders");
    private static final String IN_SURFACE_STEP = "Biolith's custom surfaces still generate. GA2 runs them inside its own faster surface step.";
    private static final String GPU_SURFACE_WHAT = "Biolith's custom surfaces still generate. Chunks build their surface on the CPU while a mod has "
        + "registered such a surface.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_BUILD, SURFACE, SURFACE_HANDLERS, IN_SURFACE_STEP),
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_BUILD, SURFACE_SYSTEM, SURFACE_HANDLERS, IN_SURFACE_STEP),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, SURFACE, SURFACE_HANDLERS, GPU_SURFACE_WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, SURFACE_SYSTEM, SURFACE_HANDLERS, GPU_SURFACE_WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.BIOME_PARAMETERS, PARAMETERS, Set.of("injectEntries"),
            "Biolith's added biomes still appear. Once the biome list is built, GA2 reuses it without waiting on a lock."),
        // its lookup (getBiome) searches the climate tree and places its replacements by the position and the world's seed
        new KnownMixins.Entry(MOD_ID, HookTargets.BIOME_ANSWERS, PARAMETERS, Set.of("getBiome", "injectEntries"),
            "Biolith's biomes still appear. A biome that other mods ask for outside the chunks being decorated is looked up once "
                + "with Biolith's code and kept."));
}
