package dev.denismasterherobrine.generatoraccelerator2.compat.mininghelmet;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import java.util.List;
import java.util.Set;

/** Mining Helmet mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it. */
public final class MiningHelmetMixins {
    private MiningHelmetMixins() {}

    public static final String MOD_ID = "mining_helmet";
    /**
     * {@code BlockLightEngine.getEmission}: the helmet's light where the client's dynamic light map has a source (read in 2.1.3). Only a
     * client fills that map. A dedicated server keeps vanilla's emission, which GA2's parallel light reads. In singleplayer the
     * server's engine would see the helmet's light, so the parallel light stays off there.
     */
    public static final String EMISSION = "com.legacy.mining_helmet.mixin.BlockLightEngineMixin";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.LIGHT_PARALLEL, EMISSION, Set.of("modifyLightValue"),
            "Mining Helmet's light still works for players. On a dedicated server it changes no light, so GA2's faster lighting stays on there."));

    public static void register() {
        // the client's main class is missing from a dedicated server
        boolean dedicated = Reflect.type("net.minecraft.client.Minecraft") == null;
        CompatAdapters.register(HookTargets.LIGHT_PARALLEL, EMISSION, () -> dedicated,
            "Mining Helmet adds its moving light to the light of a singleplayer world, so the light is worked out one block at a time there");
    }
}
