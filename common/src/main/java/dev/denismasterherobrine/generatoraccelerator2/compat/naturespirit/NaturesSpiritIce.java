package dev.denismasterherobrine.generatoraccelerator2.compat.naturespirit;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.FeatureTargets;
import dev.denismasterherobrine.generatoraccelerator2.features.fast.FeatureWraps;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;

/** Keeps the freeze test around the biomes whose water Nature's Spirit always freezes ({@link NaturesSpiritMixins#BIOME}). */
public final class NaturesSpiritIce {
    private NaturesSpiritIce() {}

    public static void register() {
        TagKey<Biome> forceIce = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath(NaturesSpiritMixins.MOD_ID, "force_ice"));
        FeatureWraps.freezes = biome -> biome.is(forceIce);
        CompatAdapters.register(FeatureTargets.compatKey(FeatureTargets.CLIMATE), NaturesSpiritMixins.BIOME, () -> true);
    }
}
