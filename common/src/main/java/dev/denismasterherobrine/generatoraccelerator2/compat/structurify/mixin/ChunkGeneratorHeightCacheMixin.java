package dev.denismasterherobrine.generatoraccelerator2.compat.structurify.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.structurify.HeightRange;
import net.minecraft.world.level.LevelHeightAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Structurify keeps the last 16,384 structure heights of every thread. Each kept height holds the chunk it was asked for, with all its
 * sections, so tens of thousands of unfinished chunks stay in memory. The height depends on the chunk's height range only, so here the
 * range stands in for the chunk ({@link HeightRange}). Two chunks that ask for the same column then share the answer.
 */
@Mixin(targets = "com.faboslav.structurify.common.world.level.chunk.ChunkGeneratorHeightCache", remap = false)
public abstract class ChunkGeneratorHeightCacheMixin {
    @ModifyVariable(method = { "get", "put" }, at = @At("HEAD"), argsOnly = true, require = 0)
    private static LevelHeightAccessor ga2$rangeOnly(LevelHeightAccessor heights) {
        return HeightRange.of(heights);
    }
}
