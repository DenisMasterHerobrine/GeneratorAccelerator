package dev.denismasterherobrine.generatoraccelerator2.mixin.features;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureHooks;
import dev.denismasterherobrine.generatoraccelerator2.features.fast.RawPlace;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureCopies;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.ModdedFeatures;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.SeededStatics;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.FarReads;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Some modded features share state between placements in their code ({@link ModdedFeatures}). During decoration on a
 * generation region, their placements run one at a time, or on the thread's own copy of the feature when the state is only
 * the feature's own fields, assigned anew in every placement ({@link FeatureCopies}). Every other feature still decorates in
 * parallel. Placements
 * outside world generation, such as a sapling growing on the server thread, are untouched. Vanilla never ordered those
 * placements against decoration either.
 */
@Mixin(value = Feature.class, priority = 5000)
public abstract class FeatureSharedStateMixin {
    @WrapMethod(method = "place(Lnet/minecraft/world/level/levelgen/feature/configurations/FeatureConfiguration;Lnet/minecraft/world/level/WorldGenLevel;"
        + "Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z")
    @SuppressWarnings("unchecked")
    private boolean ga2$sharedState(FeatureConfiguration config, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin,
                                    Operation<Boolean> original) {
        ModdedFeatures.Profile profile = level instanceof WorldGenRegion && FeatureHooks.enabled() ? ModdedFeatures.of(this.getClass()) : null;
        if (profile == null) {
            return ga2$place(config, level, generator, random, origin, original);
        }
        if (profile.copies()) {
            // the placement runs on this thread's copy, which comes back here as itself
            Object copy = FeatureCopies.forThread(this);
            if (copy != null && copy != (Object) this) {
                return ((Feature<FeatureConfiguration>) copy).place(config, level, generator, random, origin);
            }
            if (copy != null) {
                ModdedFeatures.placed(profile);
                return ga2$place(config, level, generator, random, origin, original);
            }
        }
        ModdedFeatures.placed(profile);
        if (profile.lock() == null) {
            return ga2$place(config, level, generator, random, origin, original);
        }
        // State written once from the world's seed. Runs in parallel once a locked placement has built and published it.
        SeededStatics.Init init = profile.init();
        if (init == null || !init.ready(this, level)) {
            synchronized (profile.lock()) {
                // the placement this one waited for may have made the state
                if (init == null || !init.ready(this, level)) {
                    ModdedFeatures.lockUsed(profile);
                    FarReads.lockHeld(1);
                    try {
                        boolean placed = original.call(config, level, generator, random, origin);
                        ModdedFeatures.placedUnderLock(profile, this, level);
                        return placed;
                    } finally {
                        FarReads.lockHeld(-1);
                    }
                }
            }
        }
        return original.call(config, level, generator, random, origin);
    }

    /** The commonest features through their fast paths without the context vanilla makes for the call ({@link RawPlace}), else vanilla's. */
    @Unique
    private boolean ga2$place(FeatureConfiguration config, WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin,
                             Operation<Boolean> original) {
        Boolean placed = RawPlace.place((Feature<?>) (Object) this, config, level, random, origin);
        return placed != null ? placed : original.call(config, level, generator, random, origin);
    }
}
