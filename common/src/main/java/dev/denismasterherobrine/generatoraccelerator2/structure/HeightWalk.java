package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.CellAir;
import dev.denismasterherobrine.generatoraccelerator2.aquifer.Ga2Aquifer;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.CellSkipper;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.ChunkBinding;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FastFill;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.FillSteps;
import dev.denismasterherobrine.generatoraccelerator2.dfc.runtime.Ga2NoiseChunk;
import dev.denismasterherobrine.generatoraccelerator2.mixin.dfc.NoiseChunkAccessor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;

/**
 * The height of one column before structures ({@code NoiseBasedChunkGenerator.getBaseHeight}), for structure starts.
 *
 * <p>Vanilla computes the noise of the whole column first, from the bottom of the world to the top, and then walks down to the first
 * block the heightmap takes. Most of that noise is never read: the sky above the surface is air, and the walk stops at the surface.
 * This walk asks the same NoiseChunk the same questions in the same order, with two differences:
 * <ul>
 * <li>It starts at the first cell that the noise fill's own tests do not prove to be all air ({@code ChunkBinding.planProbe} and the
 * aquifer's {@link CellAir}). No heightmap takes air.</li>
 * <li>The noise at a cell's corners is computed when the walk reaches the cell ({@code ChunkBinding.probeRows}). A column on the cell's
 * edge reads the corners on that edge only. Structures mostly ask for the chunk's middle, which is a corner itself.</li>
 * </ul>
 * The noise at a corner depends on its position alone, so the answer is vanilla's. The aquifer is the NoiseChunk's own and answers
 * nobody else, so it computes only the fluid statuses this column can read ({@code Ga2Aquifer.ga2$oneColumn}).
 *
 * <p>Runs under the conditions of {@link HeightProbes}. The noise fill's own conditions must hold too ({@link FastFill}). Otherwise the
 * walk starts at the top with the whole column computed, as in vanilla. {@code -Dgeneratoraccelerator2.heightWalk=false} turns it off.
 * {@code -Dgeneratoraccelerator2.verify.heightWalk=N} compares every N-th height with vanilla's walk.
 */
public final class HeightWalk {
    private HeightWalk() {}

    /** Not final so the exactness test can compare both ways. */
    public static boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.heightWalk"));
    private static final int VERIFY_EVERY = Integer.getInteger("generatoraccelerator2.verify.heightWalk", 0);
    private static final AtomicLong VERIFY_SEEN = new AtomicLong();
    /** Set when a verified height differed. Vanilla walks for the rest of the run. */
    private static volatile boolean broken;

    /** Columns walked, those whose corners were computed on the way, and heights compared with vanilla's. */
    public static final LongAdder WALKS = new LongAdder();
    public static final LongAdder IN_PARTS = new LongAdder();
    /** Cells left out at the top of the columns because they are all air. */
    public static final LongAdder CELLS_SKY = new LongAdder();
    public static final LongAdder VERIFIED = new LongAdder();
    public static final LongAdder DIFFERING = new LongAdder();

    private static final BlockState AIR = Blocks.AIR.defaultBlockState();

    public static boolean on() {
        return ENABLED && !broken;
    }

    /** The y above the highest block {@code opaque} takes in the column, or {@code none}. */
    public static int height(NoiseGeneratorSettings settings, NoiseSettings noise, Aquifer.FluidPicker picker, RandomState random, int x, int z,
                             Predicate<BlockState> opaque, int none) {
        int cellHeight = noise.getCellHeight();
        int minCell = Mth.floorDiv(noise.minY(), cellHeight);
        int cells = Mth.floorDiv(noise.height(), cellHeight);
        if (cells <= 0) {
            return none;
        }
        WALKS.increment();
        int cellWidth = noise.getCellWidth();
        int x0 = Math.floorDiv(x, cellWidth) * cellWidth;
        int z0 = Math.floorDiv(z, cellWidth) * cellWidth;
        double dx = (double) Math.floorMod(x, cellWidth) / (double) cellWidth;
        double dz = (double) Math.floorMod(z, cellWidth) / (double) cellWidth;
        NoiseChunk chunk = new NoiseChunk(1, random, x0, z0, noise, DensityFunctions.BeardifierMarker.INSTANCE, settings, picker, Blender.empty());
        ChunkBinding binding = ((Ga2NoiseChunk) (Object) chunk).ga2$binding();
        int from = cells - 1;
        boolean parts = false;
        if (binding != null && FastFill.applies(chunk) && FillSteps.plan(chunk) == FillSteps.INLINE) {
            Aquifer aquifer = chunk.aquifer();
            if (aquifer instanceof Ga2Aquifer fast) {
                fast.ga2$oneColumn();
            }
            boolean skips = !opaque.test(AIR) && settings.defaultBlock().getFluidState().isEmpty();
            CellSkipper skipper = skips ? CellAir.of(aquifer) : null;
            int lowest = binding.planProbe(x0, z0, skipper == null ? null : CellAir.skyPicker(aquifer));
            parts = lowest != ChunkBinding.NO_PROBE;
            if (parts && skipper != null) {
                // the bounds say no solid block from there up. The aquifer may still keep fluid or a barrier in a cell
                while (from >= lowest && skipper.cellAir(x, (minCell + from) * cellHeight, z, 1, cellHeight)) {
                    from--;
                }
                CELLS_SKY.add(cells - 1 - from);
            }
        }
        if (parts) {
            IN_PARTS.increment();
        }
        NoiseChunkAccessor state = (NoiseChunkAccessor) chunk;
        BlockState defaultBlock = settings.defaultBlock();
        chunk.initializeForFirstCellX();
        chunk.advanceCellX(0);
        for (int cell = from; cell >= 0; cell--) {
            if (parts) {
                binding.probeRows(x0, z0, cell, dx != 0.0, dz != 0.0);
            }
            chunk.selectCellYZ(cell, 0);
            for (int i = cellHeight - 1; i >= 0; i--) {
                int y = (minCell + cell) * cellHeight + i;
                chunk.updateForY(y, (double) i / (double) cellHeight);
                chunk.updateForX(x, dx);
                chunk.updateForZ(z, dz);
                BlockState block = state.ga2$getInterpolatedState();
                if (opaque.test(block == null ? defaultBlock : block)) {
                    chunk.stopInterpolation();
                    return y + 1;
                }
            }
        }
        chunk.stopInterpolation();
        return none;
    }

    /** {@code height}, or vanilla's answer when the two are compared and differ. */
    public static int checked(int height, int x, int z, IntSupplier vanilla) {
        if (VERIFY_EVERY <= 0 || VERIFY_SEEN.incrementAndGet() % VERIFY_EVERY != 0) {
            return height;
        }
        VERIFIED.increment();
        int real = vanilla.getAsInt();
        if (real != height) {
            DIFFERING.increment();
            broken = true;
            Ga2Log.get("Verify").warn("column height mismatch at {}, {}: {} by the partial walk, {} by the whole column -> whole columns used", x, z, height, real);
        }
        return real;
    }

    public static String stats() {
        long verified = VERIFIED.sum();
        return "columns walked " + WALKS.sum() + ", with only the noise they read " + IN_PARTS.sum() + " (cells of air left out " + CELLS_SKY.sum()
            + ", corners computed " + ChunkBinding.PROBE_CORNERS.sum() + ")"
            + (!ENABLED ? " (off by -Dgeneratoraccelerator2.heightWalk=false)" : broken ? " (off: a verified height differed)" : "")
            + (verified > 0 ? "; verified " + verified + ", differing " + DIFFERING.sum() : "");
    }
}
