package dev.denismasterherobrine.generatoraccelerator2.compat.naturespirit;

import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Nature's Spirit mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin
 * plugin reads it.
 */
public final class NaturesSpiritMixins {
    private NaturesSpiritMixins() {}

    public static final String MOD_ID = "natures_spirit";
    /** Adds the sugi forest and stratified desert pillars at the top of every column ({@code injectPillars}). */
    public static final String SURFACE = "net.hibiscus.naturespirit.mixin.SurfaceBuilderMixin";
    /** {@link #SURFACE} in the package Nature's Spirit uses since 2.4. */
    public static final String SURFACE_RENAMED = "net.hibiscus.natures_spirit.mixin.SurfaceBuilderMixin";
    /**
     * In {@code Biome.shouldFreeze}, the temperature test says no where the biome at the position is in Nature's Spirit's
     * {@code force_ice} tag ({@code forceIceInTaggedBiomes}, around {@code warmEnoughToRain}). Water there freezes however warm the biome is
     * ({@code NaturesSpiritIce}).
     */
    public static final String BIOME = "net.hibiscus.naturespirit.mixin.BiomeMixin";

    private static final Set<String> PILLARS = Set.of("injectPillars");
    private static final String IN_SURFACE_STEP = "Nature's Spirit's pillars still generate. GA2 runs them inside its own faster surface step.";
    private static final String GPU_SURFACE_WHAT = "Nature's Spirit's pillars still generate. Chunks with its sugi forests and stratified deserts build "
        + "their surface on the processor, the rest on the graphics card.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_BUILD, SURFACE, PILLARS, IN_SURFACE_STEP),
        new KnownMixins.Entry(MOD_ID, HookTargets.SURFACE_BUILD, SURFACE_RENAMED, PILLARS, IN_SURFACE_STEP),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, SURFACE, PILLARS, GPU_SURFACE_WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.GPU_SURFACE, SURFACE_RENAMED, PILLARS, GPU_SURFACE_WHAT),
        new KnownMixins.Entry(MOD_ID, FeatureTargets.compatKey(FeatureTargets.CLIMATE), BIOME, Set.of("forceIceInTaggedBiomes"),
            "Nature's Spirit's icy biomes still freeze. GA2 skips the freeze test only where no such biome is near."));
}
