package dev.denismasterherobrine.generatoraccelerator2.dfc.runtime;

import dev.denismasterherobrine.generatoraccelerator2.dfc.DfcConfig;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.pipeline.Compiler;
import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.CacheAllInCellAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.NoiseChunkAccessor;
import dev.denismasterherobrine.generatoraccelerator2.noise.Ga2BlendedNoise;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * The approximation of the old blended noise ({@code base_3d_noise}): a router's blended noises lose their weakest limit octaves,
 * as many as the world's own terrain allows.
 *
 * <p>The noise is two sums of 16 octaves, blended by a third sum of 8. In {@code BlendedNoise.compute}'s loop, octave {@code j} is
 * weighted by {@code 2^j / 65536}. The first octaves are the finest and the weakest. Leaving out the first {@code k} of each limit
 * sum moves the noise by at most {@code bound * (2^k - 1) / 65536}: 0.006 for 8 octaves. The blending sum is kept whole, because it
 * decides which limit sum is read. A cell corner samples these octaves far below their frequency, so a corner sees them as a small
 * random offset.
 *
 * <p><b>How many octaves.</b> The same cut moves more blocks in some terrain than in other. In the overworld the noise is added to
 * the terrain's height term, which changes the density by far more per block than the cut does: 8 octaves change about 1.4 blocks
 * per chunk there, and about 6 in Amplified's steeper terrain. Where the noise is the terrain itself (the Nether, the End), every
 * surface is a place where the noise crosses a level, and the same cut moves many more blocks. So each world is measured once. The
 * first reader of a noise fills the cells of some sample chunks with the whole noise and with the cut noise, and counts the blocks
 * whose density changes sign. The largest cut of 8, 6, 4 or 2 octaves within the budget is taken
 * ({@code approximations.terrainNoiseBlockBudget}), or none. The samples' places come from the world's seed, so the same world
 * decides the same way every time. Other threads that reach the noise meanwhile wait.
 *
 * <p>The cut is a property of the noise object ({@link Ga2BlendedNoise}). Every reader computes the same noise: vanilla's method,
 * the compiled programs, the height probes and the GPU's tables. Terrain stays a function of the position alone.
 */
public final class TerrainDetail {
    private TerrainDetail() {}

    private static final int SAMPLE_CHUNKS = Integer.getInteger("generatoraccelerator2.approx.sampleChunks", 32);

    /** Threads that measure right now, and whether this thread is one. Their NoiseChunks must not share columns with real chunks. */
    private static final AtomicInteger MEASURING = new AtomicInteger();
    private static final ThreadLocal<Boolean> MEASURING_HERE = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /** Whether this thread fills sample chunks for a measurement. Their corner columns are computed with a noise that may not stay. */
    public static boolean measuringHere() {
        return MEASURING.get() != 0 && MEASURING_HERE.get();
    }

    /**
     * Sets up the cut for a new {@code RandomState}, once its programs are compiled. A forced count
     * ({@code -Dgeneratoraccelerator2.approx.terrainOctaves}) applies at once. Otherwise the count is measured when a candidate noise
     * is first read ({@link Pending}).
     */
    public static void plan(RandomState state, NoiseGeneratorSettings settings, long seed, ProgramSet set) {
        if (set == null || set.blendedSpecs().isEmpty() || BlendedSpec.foreign()) {
            return;
        }
        int forced = DfcConfig.terrainOctavesForced();
        int most = forced >= 0 ? forced : DfcConfig.terrainOctavesMax();
        if (most <= 0) {
            return;
        }
        List<BlendedSpec> specs = List.copyOf(set.blendedSpecs());
        if (forced >= 0) {
            for (BlendedSpec spec : specs) {
                spec.setLimitSkip(forced);
                spec.fixLimitSkip();
            }
            return;
        }
        if (set.column() == null || settings == null) {
            return;
        }
        Pending pending = new Pending(state, settings, seed, specs, most, DfcConfig.terrainBlockBudget());
        for (BlendedSpec spec : specs) {
            spec.pending = pending;
            ((Ga2BlendedNoise) spec.source).ga2$setPending(pending);
        }
    }

    /** What the last measurements decided, for {@code /ga2 dfc stats}. */
    private static final List<String> DECISIONS = new ArrayList<>();

    public static synchronized List<String> decisions() {
        return List.copyOf(DECISIONS);
    }

    /**
     * A {@code RandomState}'s cut that is not decided yet. Runs once, on the first thread that reads one of its noises. That thread
     * fills the sample chunks with the noises set to each count in turn, so it passes straight through here while it measures.
     */
    private static final class Pending implements Runnable {
        private final RandomState state;
        private final NoiseGeneratorSettings settings;
        private final long seed;
        private final List<BlendedSpec> specs;
        private final int most;
        private final double budget;
        private volatile Thread owner;
        private boolean done;

        Pending(RandomState state, NoiseGeneratorSettings settings, long seed, List<BlendedSpec> specs, int most, double budget) {
            this.state = state;
            this.settings = settings;
            this.seed = seed;
            this.specs = specs;
            this.most = most;
            this.budget = budget;
        }

        @Override
        public void run() {
            if (owner == Thread.currentThread()) {
                return;
            }
            synchronized (this) {
                if (done) {
                    return;
                }
                owner = Thread.currentThread();
                int skip = 0;
                MEASURING.incrementAndGet();
                MEASURING_HERE.set(Boolean.TRUE);
                try {
                    skip = measure();
                } catch (RuntimeException | LinkageError e) {
                    Compiler.LOGGER.warn("old blended noise: measurement failed -> exact noise", e);
                    skip = 0;
                } finally {
                    MEASURING_HERE.set(Boolean.FALSE);
                    MEASURING.decrementAndGet();
                    for (BlendedSpec spec : specs) {
                        spec.setLimitSkip(skip);
                        if (skip > 0) {
                            spec.fixLimitSkip();
                        }
                    }
                    // readers that find no pending work read the arrays as they are now
                    for (BlendedSpec spec : specs) {
                        ((Ga2BlendedNoise) spec.source).ga2$setPending(null);
                        spec.pending = null;
                    }
                    done = true;
                    owner = null;
                }
            }
        }

        private void set(int skip) {
            for (BlendedSpec spec : specs) {
                spec.setLimitSkip(skip);
            }
        }

        /** The largest count within the budget, 0 for none. */
        private int measure() {
            long t0 = System.nanoTime();
            NoiseSettings noise = settings.noiseSettings();
            int width = noise.getCellWidth();
            if (width <= 0 || 16 % width != 0 || SAMPLE_CHUNKS <= 0) {
                return 0;
            }
            Random random = new Random(seed ^ 0x5DEECE66DL);
            int[] xs = new int[SAMPLE_CHUNKS];
            int[] zs = new int[SAMPLE_CHUNKS];
            for (int i = 0; i < SAMPLE_CHUNKS; i++) {
                xs[i] = random.nextInt(8192) - 4096;
                zs[i] = random.nextInt(8192) - 4096;
            }
            set(0);
            long[][] exact = new long[SAMPLE_CHUNKS][];
            for (int i = 0; i < SAMPLE_CHUNKS; i++) {
                exact[i] = signs(xs[i], zs[i], width, noise);
                if (exact[i] == null) {
                    Compiler.LOGGER.info("old blended noise: the final density's cells are not readable -> exact noise");
                    return 0;
                }
            }
            long allowed = (long) Math.floor(budget * SAMPLE_CHUNKS);
            StringBuilder tried = new StringBuilder();
            for (int skip = most; skip > 0; skip -= 2) {
                set(skip);
                long flips = 0;
                for (int i = 0; i < SAMPLE_CHUNKS && flips <= allowed; i++) {
                    long[] cut = signs(xs[i], zs[i], width, noise);
                    for (int w = 0; w < cut.length; w++) {
                        flips += Long.bitCount(cut[w] ^ exact[i][w]);
                    }
                }
                if (flips <= allowed) {
                    String line = String.format(Locale.ROOT, "old blended noise: %d weakest limit octaves left out, %.2f blocks per chunk change in %d sample chunks"
                        + " (budget %.2f%s, %d ms)", skip, (double) flips / SAMPLE_CHUNKS, SAMPLE_CHUNKS, budget, tried, (System.nanoTime() - t0) / 1_000_000L);
                    Compiler.LOGGER.info(line);
                    remember(line);
                    return skip;
                }
                tried.append(", ").append(skip).append(" octaves past it");
            }
            String line = String.format(Locale.ROOT, "old blended noise: kept whole, every cut changes more than %.2f blocks per chunk (%d ms)",
                budget, (System.nanoTime() - t0) / 1_000_000L);
            Compiler.LOGGER.info(line);
            remember(line);
            return 0;
        }

        /** One bit per block of the chunk: whether its final density is positive. Null when the chunk's cell cache cannot be read. */
        private long[] signs(int chunkX, int chunkZ, int width, NoiseSettings noise) {
            int cells = 16 / width;
            NoiseChunk chunk = new NoiseChunk(cells, state, chunkX << 4, chunkZ << 4, noise, DensityFunctions.BeardifierMarker.INSTANCE, settings,
                picker(settings), Blender.empty());
            if (!((Object) chunk instanceof FastFill.Rules rules) || !(rules.ga2$finalDensityCache() instanceof CacheAllInCellAccessor cache)) {
                return null;
            }
            double[] values = cache.ga2$values();
            int cellCountY = ((NoiseChunkAccessor) chunk).ga2$cellCountY();
            long[] bits = new long[(cells * cells * cellCountY * values.length + 63) >> 6];
            int n = 0;
            chunk.initializeForFirstCellX();
            for (int cx = 0; cx < cells; cx++) {
                chunk.advanceCellX(cx);
                for (int cz = 0; cz < cells; cz++) {
                    for (int cy = cellCountY - 1; cy >= 0; cy--) {
                        chunk.selectCellYZ(cy, cz);
                        for (double v : values) {
                            if (v > 0.0) {
                                bits[n >> 6] |= 1L << n;
                            }
                            n++;
                        }
                    }
                }
                chunk.swapSlices();
            }
            chunk.stopInterpolation();
            return bits;
        }
    }

    private static synchronized void remember(String line) {
        if (DECISIONS.size() >= 16) {
            DECISIONS.remove(0);
        }
        DECISIONS.add(line);
    }

    /** Vanilla's fluid picker rule. The sample chunks only need an aquifer to exist. */
    private static Aquifer.FluidPicker picker(NoiseGeneratorSettings settings) {
        Aquifer.FluidStatus lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
        int sea = settings.seaLevel();
        Aquifer.FluidStatus water = new Aquifer.FluidStatus(sea, settings.defaultFluid());
        return (x, y, z) -> y < Math.min(-54, sea) ? lava : water;
    }
}
