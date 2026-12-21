package dev.denismasterherobrine.generatoraccelerator2.compat.structurify;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.LevelHeightAccessor;

/**
 * What a structure's height probe reads of the chunk or level it is given: the lowest height and the number of blocks. One object stands for
 * all chunks of the same class and range, and it does not hold on to any of them.
 */
public record HeightRange(Class<?> of, int minY, int height) implements LevelHeightAccessor {
    private static final Map<HeightRange, HeightRange> KNOWN = new ConcurrentHashMap<>();

    public static LevelHeightAccessor of(LevelHeightAccessor heights) {
        if (heights == null || heights instanceof HeightRange) {
            return heights;
        }
        HeightRange range = new HeightRange(heights.getClass(), heights.getMinBuildHeight(), heights.getHeight());
        HeightRange known = KNOWN.putIfAbsent(range, range);
        return known != null ? known : range;
    }

    @Override
    public int getMinBuildHeight() {
        return this.minY;
    }

    @Override
    public int getHeight() {
        return this.height;
    }
}
