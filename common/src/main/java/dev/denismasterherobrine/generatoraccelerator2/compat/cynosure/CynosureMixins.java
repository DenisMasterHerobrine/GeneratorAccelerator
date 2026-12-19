package dev.denismasterherobrine.generatoraccelerator2.compat.cynosure;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Cynosure mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class CynosureMixins {
    private CynosureMixins() {}

    public static final String MOD_ID = "cynosure";
    /**
     * {@code PoiTypes.forState}: where vanilla has no POI type for a state, the one mods registered through Cynosure
     * ({@code PoiHelpers.ADDITIONAL_POI_STATE_PAIRS}, filled at registration, read in 1.0.0 and 1.0.7). The answer depends on the state alone.
     * GA2's per-state answer calls {@code forState}, which runs Cynosure's handler. The second handler is on {@code hasPoi}, which
     * GA2 does not replace.
     */
    public static final String POI_TYPES = "dev.mayaqq.cynosure.mixin.PoiTypesMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.STATE_POI_SKIP, POI_TYPES, Set.of("addCynosurePoiInjectsForStates", "addCynosurePoiInjectsForBlocks"),
            "Points of interest added through Cynosure still work. GA2 asks for each block's POI type with Cynosure's code."));
}
