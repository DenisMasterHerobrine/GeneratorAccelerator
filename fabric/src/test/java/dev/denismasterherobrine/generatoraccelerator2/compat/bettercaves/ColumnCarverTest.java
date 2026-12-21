package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The blocks {@link ColumnCarver} digs, against those of Better Caves 1.20.1-2.0.10 with YUNG's API 4.0.6. The expected hashes come from the
 * mod's own {@code NoiseGen.interpolateNoiseCube} and {@code carveColumn}, run with the same settings, positions and tops. The first two
 * caves and the first two caverns have the settings of a modpack.
 */
class ColumnCarverTest {
    private static final int LIQUID_ALTITUDE = -55;
    /** A carver whose dug blocks leave the blocks above them alone. */
    private static final float NONE = -1.0F;

    private record Case(boolean caverns, boolean cubic, int seed, int generators, int octaves, float gain, float frequency, float xz, float y, int bottom,
                        int top, float threshold, int cutoff, float above, float twoAbove, boolean floored, int blocks, long hash) {
        ColumnCarver carver() {
            ColumnNoise[] noises = IntStream.rangeClosed(1, this.generators).mapToObj(i -> {
                ColumnNoise.Settings settings = new ColumnNoise.Settings(this.seed + 1111 * i, this.frequency, this.octaves, 2.0F, this.gain, this.xz, this.y);
                return this.cubic ? ColumnNoise.cubic(settings) : ColumnNoise.simplex(settings);
            }).toArray(ColumnNoise[]::new);
            return this.caverns
                ? new ColumnCarver.Caverns(noises, this.bottom, LIQUID_ALTITUDE, this.threshold, this.floored)
                : new ColumnCarver.Caves(noises, this.bottom, LIQUID_ALTITUDE, this.threshold, this.cutoff, this.above != NONE, this.above, this.twoAbove);
        }
    }

    private static final List<Case> CASES = List.of(
        new Case(false, true, 1234567, 2, 1, 0.3F, 0.03F, 1.6F, 5.0F, -63, 72, 0.95F, 15, 0.9F, 0.9F, false, 7673, 8080241209826351056L),
        new Case(false, false, 1234567, 2, 1, 0.3F, 0.025F, 0.9F, 2.2F, -63, 72, 0.82F, 15, 0.95F, 0.5F, false, 10815, -1914155042392157962L),
        new Case(false, true, -77, 1, 3, 0.5F, 0.02F, 1.1F, 3.0F, -60, 100, 0.7F, 0, NONE, NONE, false, 926, 6225960250170178493L),
        new Case(false, false, 99, 3, 2, 0.4F, 0.04F, 0.7F, 1.5F, -40, 60, 0.5F, 30, 0.6F, 0.2F, false, 5031, 4617053942621271123L),
        new Case(false, false, 5, 1, 1, 0.3F, 0.03F, 1.0F, 1.0F, -63, 20, -0.2F, 10, 0.9F, 0.9F, false, 49232, 3756892626175292531L),
        new Case(true, false, 1234567, 2, 1, 0.3F, 0.03F, 0.6F, 1.1F, -63, -18, 0.6F, 0, NONE, NONE, false, 11215, 5167574589007192505L),
        new Case(true, false, 1234567, 2, 1, 0.3F, 0.028F, 0.7F, 1.3F, -63, -28, 0.6F, 0, NONE, NONE, true, 5204, -429685621479583162L),
        new Case(true, true, -4242, 3, 2, 0.5F, 0.05F, 1.2F, 2.0F, -50, 30, 0.8F, 0, NONE, NONE, true, 45644, -586418189805562324L));

    @Test
    void digsTheModsBlocks() {
        ColumnCarver.Buffers buffers = new ColumnCarver.Buffers();
        ColumnCarver.Corners corners = new ColumnCarver.Corners();
        for (int index = 0; index < CASES.size(); index++) {
            Case c = CASES.get(index);
            ColumnCarver carver = c.carver();
            SplittableRandom random = new SplittableRandom(index);
            long hash = 0;
            int blocks = 0;
            for (int part = 0; part < 60; part++) {
                int x = random.nextInt(-3000, 3000) * 4, z = random.nextInt(-3000, 3000) * 4;
                int[] tops = new int[16];
                float[] amps = new float[16];
                boolean[] liquids = new boolean[16];
                for (int column = 0; column < 16; column++) {
                    tops[column] = random.nextInt(3) == 0 ? c.top : random.nextInt(c.bottom - 3, c.top + 1);
                    amps[column] = random.nextBoolean() ? 1.0F : (float) random.nextDouble();
                    liquids[column] = random.nextBoolean();
                }
                carver.prepare(corners, x, z, IntStream.of(tops).max().getAsInt(), buffers);
                for (int column = 0; column < 16; column++) {
                    int dug = carver.column(corners, column / 4, column % 4, tops[column], amps[column], liquids[column], buffers);
                    hash = hash * 31 + 7;
                    for (int n = 0; n < dug; n++) {
                        hash = hash * 31 + buffers.dug[n];
                    }
                    blocks += dug;
                }
            }
            assertEquals(c.blocks, blocks, "blocks of case " + index);
            assertEquals(c.hash, hash, "case " + index);
        }
    }

    /** The table of another chunk with the same place takes over, and the first one's is gone. */
    @Test
    void liquidTablesKeepTheLastChunks() {
        LiquidTables tables = new LiquidTables();
        Object first = new Object(), second = new Object();
        tables.put(-3, 70, first);
        assertEquals(first, tables.get(-3, 70));
        assertEquals(null, tables.get(-3, 6));
        assertEquals(null, tables.get(70, -3));
        tables.put(-3 + 64, 70 - 128, second);
        assertEquals(second, tables.get(61, -58));
        assertEquals(null, tables.get(-3, 70));
    }
}
