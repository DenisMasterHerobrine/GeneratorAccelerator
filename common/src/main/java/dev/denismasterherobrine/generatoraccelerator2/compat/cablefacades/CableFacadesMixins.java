package dev.denismasterherobrine.generatoraccelerator2.compat.cablefacades;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Cable Facades mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class CableFacadesMixins {
    private CableFacadesMixins() {}

    public static final String MOD_ID = "cable_facades";
    /**
     * {@code LightEngine.getState}: at a block with a facade, the facade's full block (read in 2.1.4). The facades of a server level live in
     * its saved data, and in a level without any the answer is vanilla's. GA2's fast light engine and parallel light run only while the
     * level has none ({@link CableFacadesLight}), batch by batch. Once one is placed, the level's light runs vanilla's code with the mod's.
     */
    public static final String LIGHT_ENGINE = "com.portingdeadmods.cable_facades.mixins.LightEngineMixin";

    private static final String WHAT = "Cable facades still block light like the block they show. GA2's faster light runs only in levels without facades.";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.LIGHT_ENGINE, LIGHT_ENGINE, Set.of("facadeAwareGetState"), WHAT),
        new KnownMixins.Entry(MOD_ID, HookTargets.LIGHT_PARALLEL, LIGHT_ENGINE, Set.of("facadeAwareGetState"), WHAT));
}
