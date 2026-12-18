package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.carver.ModdedCarvers;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Carves one at a time with a modded carver that keeps state between carves ({@link ModdedCarvers}). GA2's carver runner
 * and vanilla's own loop both carve through this method.
 */
@Mixin(value = ConfiguredWorldCarver.class, priority = 5000)
public abstract class ConfiguredWorldCarverMixin {
    @Shadow
    @Final
    private WorldCarver<?> worldCarver;

    @WrapMethod(method = "carve")
    private boolean ga2$sharedState(CarvingContext context, ChunkAccess chunk, Function<BlockPos, Holder<Biome>> biomes, RandomSource random,
                                    Aquifer aquifer, ChunkPos source, CarvingMask mask, Operation<Boolean> original) {
        Object lock = ModdedCarvers.lock(worldCarver);
        if (lock == null) {
            return original.call(context, chunk, biomes, random, aquifer, source, mask);
        }
        synchronized (lock) {
            ModdedCarvers.SERIALIZED.increment();
            return original.call(context, chunk, biomes, random, aquifer, source, mask);
        }
    }
}
