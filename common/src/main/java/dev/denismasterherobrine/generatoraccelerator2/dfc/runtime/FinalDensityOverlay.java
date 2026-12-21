package dev.denismasterherobrine.generatoraccelerator2.dfc.runtime;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import org.jetbrains.annotations.Nullable;

/**
 * What another mod puts over the router's final density in every {@code NoiseChunk}, below the beardifier. The compiled cell program
 * computes the router's final density, the mod's own function runs over each value, and the beardifier comes last, as in the
 * chunk's own functions. One per chunk, used by the chunk's thread.
 */
public final class FinalDensityOverlay implements DensityFunction.FunctionContext {
    /** Each gives the mod's function over another input, or null for a function it does not know. */
    private static final List<Function<Request, DensityFunction>> SOURCES = new CopyOnWriteArrayList<>();

    /** @param function the function in the chunk's final density, @param input what it has to read in place of the router's final density */
    public record Request(DensityFunction function, DensityFunction input) {}

    /** Call before the first world loads, for a mod whose change of the final density {@code HookTargets.NOISE_FINAL_DENSITY} lets through. */
    public static void register(Function<Request, DensityFunction> source) {
        SOURCES.add(source);
    }

    /** Whether some mod changes the final density, so that {@link #of} has to know the chunk's. */
    public static boolean used() {
        return !SOURCES.isEmpty();
    }

    private final Slot slot = new Slot();
    private final DensityFunction beardifier;
    private DensityFunction function;
    private int x;
    private int y;
    private int z;

    private FinalDensityOverlay(DensityFunction beardifier) {
        this.beardifier = beardifier;
    }

    /** The overlay of a chunk whose final-density cell cache holds {@code filler}, or null when no source knows its function. */
    @Nullable
    static FinalDensityOverlay of(DensityFunction filler, DensityFunction beardifier) {
        if (!(filler instanceof DensityFunctions.TwoArgumentSimpleFunction add) || add.type() != DensityFunctions.TwoArgumentSimpleFunction.Type.ADD
            || add.argument2() != beardifier) {
            return null;
        }
        FinalDensityOverlay overlay = new FinalDensityOverlay(beardifier);
        for (Function<Request, DensityFunction> source : SOURCES) {
            overlay.function = source.apply(new Request(add.argument1(), overlay.slot));
            if (overlay.function != null) {
                return overlay;
            }
        }
        return null;
    }

    /** The functions at the top of a cell cache, for diagnostics. */
    static String describe(DensityFunction cache) {
        DensityFunction inner = cache instanceof DensityFunctions.MarkerOrMarked m ? m.wrapped() : cache;
        return inner instanceof DensityFunctions.TwoArgumentSimpleFunction two
            ? two.type() + "(" + two.argument1().getClass().getName() + ", " + two.argument2().getClass().getName() + ")" : inner.getClass().getName();
    }

    /** Turns the final densities of a cell, in the cell cache's order, into the chunk's. {@code beard} is false where the beardifier gives 0. */
    void apply(double[] values, int x0, int y0, int z0, int cellWidth, int cellHeight, boolean beard) {
        int i = 0;
        for (int dy = cellHeight - 1; dy >= 0; dy--) {
            this.y = y0 + dy;
            for (int dx = 0; dx < cellWidth; dx++) {
                this.x = x0 + dx;
                for (int dz = 0; dz < cellWidth; dz++, i++) {
                    this.z = z0 + dz;
                    this.slot.value = values[i];
                    values[i] = this.function.compute(this) + (beard ? this.beardifier.compute(this) : 0.0);
                }
            }
        }
    }

    @Override
    public int blockX() {
        return this.x;
    }

    @Override
    public int blockY() {
        return this.y;
    }

    @Override
    public int blockZ() {
        return this.z;
    }

    /** The router's final density at the current block. */
    private static final class Slot implements DensityFunction.SimpleFunction {
        private double value;

        @Override
        public double compute(FunctionContext context) {
            return this.value;
        }

        @Override
        public double minValue() {
            return Double.NEGATIVE_INFINITY;
        }

        @Override
        public double maxValue() {
            return Double.POSITIVE_INFINITY;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            throw new UnsupportedOperationException("lives in one chunk only");
        }
    }
}
