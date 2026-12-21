package dev.denismasterherobrine.generatoraccelerator2.compat.structurify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import net.minecraft.world.level.LevelHeightAccessor;
import org.junit.jupiter.api.Test;

/** One {@link HeightRange} for all chunks of the same class and range. */
class HeightRangeTest {
    private record Chunk(int minY, int height, Object sections) implements LevelHeightAccessor {
        @Override
        public int getMinBuildHeight() {
            return this.minY;
        }

        @Override
        public int getHeight() {
            return this.height;
        }
    }

    @Test
    void sharedByRange() {
        LevelHeightAccessor range = HeightRange.of(new Chunk(-64, 384, new Object()));
        assertEquals(-64, range.getMinBuildHeight());
        assertEquals(384, range.getHeight());
        assertEquals(320, range.getMaxBuildHeight());
        assertSame(range, HeightRange.of(new Chunk(-64, 384, new Object())));
        assertSame(range, HeightRange.of(range));
        assertNotSame(range, HeightRange.of(new Chunk(0, 256, new Object())));
        assertNotSame(range, HeightRange.of(LevelHeightAccessor.create(-64, 384)));
        assertSame(null, HeightRange.of(null));
    }
}
