package dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.Test;

/** {@link ArchShape} hands over the same blocks in the same order as Oh The Biomes We've Gone's own loop. */
class ArchShapeTest {
    private static int same(long seed, int radius, double frequency, BlockPos center, BoundingBox area) {
        LongArrayList expected = new LongArrayList(), got = new LongArrayList();
        ArchShape.modsLoop(seed, radius, frequency, center, area, p -> expected.add(p.asLong()));
        ArchShape.ball(seed, radius, frequency, center, area, p -> {
            got.add(p.asLong());
            // a caller may move the position it is given
            ((BlockPos.MutableBlockPos) p).move(3, -5, 7);
        });
        assertEquals(expected, got, () -> "radius " + radius + " at " + center + " in " + area);
        return got.size();
    }

    @Test
    void piecesOfOneChunk() {
        Random random = new Random(5);
        int blocks = 0, empty = 0;
        for (int i = 0; i < 600; i++) {
            BlockPos center = new BlockPos(random.nextInt(-40000, 40000), random.nextInt(-60, 300), random.nextInt(-40000, 40000));
            int radius = random.nextInt(0, 31);
            int x = (center.getX() + random.nextInt(-24, 25)) & ~15, z = (center.getZ() + random.nextInt(-24, 25)) & ~15;
            int y0 = center.getY() + random.nextInt(-45, 20);
            int got = same(random.nextLong(), radius, 0.01 + random.nextDouble() * 0.2, center,
                new BoundingBox(x, y0, z, x + 15, y0 + random.nextInt(0, 80), z + 15));
            blocks += got;
            empty += got == 0 ? 1 : 0;
        }
        assertTrue(blocks > 100_000, "too few blocks compared: " + blocks);
        assertTrue(empty > 50 && empty < 550, "empty pieces: " + empty);
    }

    @Test
    void withoutABox() {
        for (int radius = 0; radius <= 24; radius++) {
            assertTrue(same(radius * 31L, radius, 0.05, new BlockPos(-17, 90, 33), BoundingBox.infinite()) > 0 || radius == 0);
        }
    }

    /** The noise is kept per thread for the last seed. */
    @Test
    void seedsInTurn() {
        BoundingBox box = new BoundingBox(0, 60, 0, 15, 120, 15);
        for (int i = 0; i < 12; i++) {
            same(i % 3, 18, 0.08, new BlockPos(5 + i, 80, 9), box);
        }
    }

    @Test
    void onlyWholeRadii() {
        assertTrue(ArchShape.fits(0));
        assertTrue(ArchShape.fits(30));
        assertFalse(ArchShape.fits(12.5));
        assertFalse(ArchShape.fits(-1));
        assertFalse(ArchShape.fits(Double.NaN));
        assertFalse(ArchShape.fits(1e9));
    }

    @Test
    void reachIsTheLastOffsetInside() {
        for (int limit = 1; limit < 200_000; limit++) {
            int z = ArchShape.reach(limit);
            assertTrue(z * z < limit && (z + 1) * (z + 1) >= limit);
        }
    }
}
