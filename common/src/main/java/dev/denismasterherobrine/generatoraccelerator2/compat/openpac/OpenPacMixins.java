package dev.denismasterherobrine.generatoraccelerator2.compat.openpac;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;

/** Open Parties and Claims mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class OpenPacMixins {
    private OpenPacMixins() {}

    public static final String MOD_ID = "openpartiesandclaims";
    /**
     * {@code FlowingFluid.canMaybePassThrough}: a true answer turns false where claim protection stops fluids crossing into a claim
     * ({@code ServerCore.replaceFluidCanPassThrough}, read in 0.26.2 and 0.34.1). A false answer stays false. The water whose
     * post-processing tick GA2 leaves out cannot pass anywhere in vanilla ({@code fluid.StillWater}), so the tick still changes nothing.
     */
    public static final String FLUID_PASS = "xaero.pac.common.mixin.MixinFlowingFluid";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.FLUID_POST_PROCESS, FLUID_PASS, Set.of("onMaybeCanPassThrough"),
            "Open Parties and Claims still keeps fluids out of claims. The water GA2 leaves alone cannot flow anywhere anyway."));
}
