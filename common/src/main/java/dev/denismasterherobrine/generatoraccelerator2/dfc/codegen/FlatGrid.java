package dev.denismasterherobrine.generatoraccelerator2.dfc.codegen;

import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.NoiseChunkAccessor;
import net.minecraft.world.level.levelgen.NoiseChunk;

/**
 * The quart columns whose {@code flat_cache} values a NoiseChunk stores: {@code side} by {@code side}, from {@code (quartX, quartZ)}.
 * A chunk stores the first columns of its neighbours too, so a column on a chunk border belongs to several grids.
 */
public record FlatGrid(int quartX, int quartZ, int side) {
    /** The grid of a program that belongs to no NoiseChunk. */
    public static final FlatGrid NONE = new FlatGrid(0, 0, 0);

    /** Whether the quart column {@code (quartX, quartZ)} is one of the grid's. */
    public boolean holds(int quartX, int quartZ) {
        int i = quartX - this.quartX, j = quartZ - this.quartZ;
        return i >= 0 && j >= 0 && i < this.side && j < this.side;
    }

    public static FlatGrid of(NoiseChunk chunk) {
        NoiseChunkAccessor acc = (NoiseChunkAccessor) chunk;
        // NoiseChunk.FlatCache holds [noiseSizeXZ + 1][noiseSizeXZ + 1] values from (firstNoiseX, firstNoiseZ)
        return new FlatGrid(acc.ga2$firstNoiseX(), acc.ga2$firstNoiseZ(), acc.ga2$noiseSizeXZ() + 1);
    }
}
