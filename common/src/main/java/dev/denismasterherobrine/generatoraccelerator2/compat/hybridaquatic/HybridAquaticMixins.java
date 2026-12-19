package dev.denismasterherobrine.generatoraccelerator2.compat.hybridaquatic;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/**
 * Hybrid Aquatic mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it.
 *
 * <p>Hybrid Aquatic makes its decorative bubble column hold no fluid, by wrapping the block tests in {@code FlowingFluid.canHoldFluid}
 * ({@code decorativeBubbleColumn_givesAirParity}). That only says no. A still-water tick GA2 leaves out ({@code fluid.StillWater})
 * never asks that test.
 */
public final class HybridAquaticMixins {
    private HybridAquaticMixins() {}

    public static final String MOD_ID = "hybrid_aquatic";
    public static final String FLOWING_FLUID = "dev.hybridlabs.aquatic.mixin.FlowingFluidMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.FLUID_POST_PROCESS, FLOWING_FLUID, Set.of("decorativeBubbleColumn_givesAirParity"),
            "Hybrid Aquatic's decorative bubble columns still hold no water. Water that cannot flow anywhere never gets that far, so GA2 still leaves its tick out."));
}
