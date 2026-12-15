package dev.denismasterherobrine.generatoraccelerator2.dfc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.TerrainDetail;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.Ga2RandomState;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.Locale;
import java.util.Random;
import java.util.function.Supplier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * The cut of the old blended noise ({@link TerrainDetail}): one noise for every reader, a small bounded change of its value, and
 * few changed blocks where it applies.
 */
public class TerrainDetailTest {
    private static final String PROPERTY = "generatoraccelerator2.approx.terrainOctaves";
    private static final String MAX = "generatoraccelerator2.approx.terrainOctavesMax";
    /** {@code -Dga2.fuzz=full} runs every preset, cut and seed. The default is a sample that takes a few seconds. */
    private static final boolean FULL = "full".equals(System.getProperty("ga2.fuzz"));

    private static <T> T withCut(int octaves, Supplier<T> make) {
        String was = System.getProperty(PROPERTY);
        System.setProperty(PROPERTY, Integer.toString(octaves));
        try {
            return make.get();
        } finally {
            if (was == null) {
                System.clearProperty(PROPERTY);
            } else {
                System.setProperty(PROPERTY, was);
            }
        }
    }

    /** Vanilla's method, the spec's point form and its column form give the same bits for a cut noise, and the cut stays within its bound. */
    @Test
    void everyReaderComputesTheCutNoise() {
        Random random = new Random(11);
        for (int octaves : FULL ? new int[] { 4, 6, 8 } : new int[] { 8 }) {
            TerrainHarness.World exact = new TerrainHarness.World(TerrainHarness.Preset.OVERWORLD, 1234567L);
            TerrainHarness.World cut = withCut(octaves, () -> new TerrainHarness.World(TerrainHarness.Preset.OVERWORLD, 1234567L));
            BlendedSpec whole = ((Ga2RandomState) (Object) exact.randomState).ga2$programs().blendedSpecs().get(0);
            BlendedSpec spec = ((Ga2RandomState) (Object) cut.randomState).ga2$programs().blendedSpecs().get(0);
            assertEquals(0, whole.limitOctavesSkipped());
            assertEquals(octaves, spec.limitOctavesSkipped());
            double limit = whole.bound() * (double) ((1 << octaves) - 1) / 65535.0 * 1.0001;
            BlendedSpec.Column column = spec.newColumn();
            double moved = 0.0;
            for (int i = 0; i < (FULL ? 4000 : 600); i++) {
                int x = (random.nextInt(2_000_000) - 1_000_000) & ~3;
                int z = (random.nextInt(2_000_000) - 1_000_000) & ~3;
                column.prepare(x, z);
                for (int y = -64; y <= 320; y += 8) {
                    double point = spec.compute(x, y, z);
                    double vanilla = spec.source.compute(new DensityFunction.SinglePointContext(x, y, z));
                    assertEquals(Double.doubleToLongBits(point), Double.doubleToLongBits(vanilla), "vanilla's method at " + x + "," + y + "," + z);
                    assertEquals(Double.doubleToLongBits(point), Double.doubleToLongBits(column.value(y)), "the column form at " + x + "," + y + "," + z);
                    double d = Math.abs(point - whole.compute(x, y, z));
                    moved = Math.max(moved, d);
                    assertTrue(d <= limit, octaves + " octaves moved the noise by " + d + " past " + limit);
                }
            }
            assertTrue(spec.bound() <= whole.bound(), "the cut noise's bound");
            System.out.println(String.format(Locale.ROOT, "TerrainDetailTest: %d octaves move the noise by at most %.6f (bound %.6f)", octaves, moved, limit));
        }
    }

    /** With a cut noise the noise fill in place and vanilla's fill still leave the same chunk. */
    @Test
    void fastFillMatchesVanillaWithTheCut() {
        int[][] chunks = FULL ? new int[][] { { 0, 0 }, { 1, 0 }, { 17, -5 }, { -300, 412 }, { 123, 456 }, { 640, -1290 } } : new int[][] { { 0, 0 }, { 1, 0 }, { -300, 412 } };
        for (TerrainHarness.Preset preset : FULL ? new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD, TerrainHarness.Preset.AMPLIFIED }
            : new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD }) {
            TerrainHarness.World a = withCut(8, () -> new TerrainHarness.World(preset, 99L));
            TerrainHarness.World b = withCut(8, () -> new TerrainHarness.World(preset, 99L));
            for (int[] c : chunks) {
                ProtoChunk fast = a.noise(c[0], c[1]);
                ProtoChunk vanilla;
                try {
                    FastFill.ENABLED = false;
                    vanilla = b.noise(c[0], c[1]);
                } finally {
                    FastFill.ENABLED = true;
                }
                NoiseCellBoundsTest.sameChunk(vanilla, fast, preset + " chunk " + c[0] + "," + c[1] + " with 8 octaves cut");
            }
        }
    }

    /** Blocks that differ from the exact terrain, per preset and forced cut: the table behind the budget. Only with {@code -Dga2.fuzz=full}. */
    @Test
    @EnabledIfSystemProperty(named = "ga2.fuzz", matches = "full")
    void theCutMovesFewBlocks() {
        int side = Integer.getInteger("ga2.detail.side", 8);
        for (TerrainHarness.Preset preset : TerrainHarness.Preset.values()) {
            for (int octaves : new int[] { 4, 6, 8 }) {
                long changed = 0, tops = 0, columns = 0, worst = 0;
                int chunks = 0;
                for (long seed : new long[] { 1234567L, -42L }) {
                    TerrainHarness.World exact = new TerrainHarness.World(preset, seed);
                    TerrainHarness.World cut = withCut(octaves, () -> new TerrainHarness.World(preset, seed));
                    Random random = new Random(seed ^ 77);
                    for (int patch = 0; patch < 2; patch++) {
                        int x0 = patch == 0 ? -side / 2 : random.nextInt(200_000) - 100_000;
                        int z0 = patch == 0 ? -side / 2 : random.nextInt(200_000) - 100_000;
                        for (int dx = 0; dx < side; dx++) {
                            for (int dz = 0; dz < side; dz++) {
                                long[] d = diff(exact.noise(x0 + dx, z0 + dz), cut.noise(x0 + dx, z0 + dz));
                                changed += d[0];
                                tops += d[1];
                                columns += 256;
                                worst = Math.max(worst, d[0]);
                                chunks++;
                            }
                        }
                    }
                }
                double perChunk = (double) changed / chunks;
                System.out.println(String.format(Locale.ROOT, "TerrainDetailTest: %s, %d octaves: %.3f blocks per chunk over %d chunks (worst %d), %.3f%% of column tops",
                    preset, octaves, perChunk, chunks, worst, 100.0 * tops / columns));
                if ((preset == TerrainHarness.Preset.OVERWORLD || preset == TerrainHarness.Preset.LARGE_BIOMES) && octaves == 8) {
                    assertTrue(perChunk < 2.5, preset + " with 8 octaves cut changed " + perChunk + " blocks per chunk");
                }
            }
        }
    }

    /** Each world measures its own cut: the vanilla overworld takes 8 octaves, Amplified's steeper terrain fewer, the same way every time. */
    @Test
    void eachWorldMeasuresItsCut() {
        String was = System.getProperty(MAX);
        System.setProperty(MAX, "8");
        try {
            for (TerrainHarness.Preset preset : FULL ? TerrainHarness.Preset.values()
                : new TerrainHarness.Preset[] { TerrainHarness.Preset.OVERWORLD, TerrainHarness.Preset.AMPLIFIED }) {
                int first = -1;
                for (int round = 0; round < (FULL || preset == TerrainHarness.Preset.OVERWORLD ? 2 : 1); round++) {
                    TerrainHarness.World world = new TerrainHarness.World(preset, 1234567L);
                    var specs = ((Ga2RandomState) (Object) world.randomState).ga2$programs().blendedSpecs();
                    int skipped = 0;
                    for (BlendedSpec spec : specs) {
                        // any read decides the count
                        spec.compute(0, 64, 0);
                        skipped = Math.max(skipped, spec.limitOctavesSkipped());
                        double point = spec.compute(37, 70, -91);
                        double vanilla = spec.source.compute(new DensityFunction.SinglePointContext(37, 70, -91));
                        assertEquals(Double.doubleToLongBits(point), Double.doubleToLongBits(vanilla), preset + ": vanilla's method after the measurement");
                    }
                    if (round == 0) {
                        first = skipped;
                    } else {
                        assertEquals(first, skipped, preset + " decides the same way again");
                    }
                }
                // what the measured cut changes in other chunks than the samples
                System.clearProperty(MAX);
                TerrainHarness.World exact = new TerrainHarness.World(preset, 1234567L);
                System.setProperty(MAX, "8");
                TerrainHarness.World cut = new TerrainHarness.World(preset, 1234567L);
                long changed = 0;
                int chunks = 0;
                Random random = new Random(5);
                int side = FULL ? 6 : 4;
                for (int patch = 0; patch < (FULL ? 4 : 1); patch++) {
                    int x0 = random.nextInt(60_000) - 30_000;
                    int z0 = random.nextInt(60_000) - 30_000;
                    for (int dx = 0; dx < side; dx++) {
                        for (int dz = 0; dz < side; dz++) {
                            changed += diff(exact.noise(x0 + dx, z0 + dz), cut.noise(x0 + dx, z0 + dz))[0];
                            chunks++;
                        }
                    }
                }
                double perChunk = (double) changed / chunks;
                System.out.println(String.format(Locale.ROOT, "TerrainDetailTest: %s measured a cut of %d octaves, %.3f blocks per chunk differ over %d other chunks",
                    preset, first, perChunk, chunks));
                assertTrue(perChunk <= 4.0, preset + ": the measured cut changed " + perChunk + " blocks per chunk, budget 2");
                switch (preset) {
                    case OVERWORLD, LARGE_BIOMES -> assertEquals(8, first, preset + " takes the whole cut");
                    case AMPLIFIED -> assertTrue(first > 0 && first < 8, "Amplified takes a smaller cut, got " + first);
                    default -> { }
                }
            }
        } finally {
            if (was == null) {
                System.clearProperty(MAX);
            } else {
                System.setProperty(MAX, was);
            }
        }
    }

    /** Blocks that differ between two chunks, and columns whose highest non-air block differs. */
    private static long[] diff(ProtoChunk a, ProtoChunk b) {
        long changed = 0;
        long tops = 0;
        int minY = a.getMinBuildHeight();
        int maxY = a.getMaxBuildHeight();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                if (a.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG).getFirstAvailable(x, z)
                    != b.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG).getFirstAvailable(x, z)) {
                    tops++;
                }
                for (int y = minY; y < maxY; y++) {
                    BlockState sa = a.getSection(a.getSectionIndex(y)).getBlockState(x, y & 15, z);
                    BlockState sb = b.getSection(b.getSectionIndex(y)).getBlockState(x, y & 15, z);
                    if (sa != sb) {
                        changed++;
                    }
                }
            }
        }
        return new long[] { changed, tops };
    }
}
