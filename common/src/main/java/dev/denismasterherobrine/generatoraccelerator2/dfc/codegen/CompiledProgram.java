package dev.denismasterherobrine.generatoraccelerator2.dfc.codegen;

import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.BlendedSpec;
import dev.denismasterherobrine.generatoraccelerator2.dfc.ir.NoiseSpec;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Base class of every generated program. The generated hidden subclass only adds methods. All
 * data it needs lives in these final arrays, so one compiled class can be instantiated for any
 * {@code RandomState} (or chunk) with the same structure.
 */
public abstract class CompiledProgram {
    public static final String INTERNAL = "dev/denismasterherobrine/generatoraccelerator2/dfc/codegen/CompiledProgram";
    public static final String CTOR_DESC = Names.runtimeDesc("([Ldev/denismasterherobrine/generatoraccelerator2/dfc/ir/NoiseSpec;"
        + "[Ldev/denismasterherobrine/generatoraccelerator2/dfc/ir/BlendedSpec;"
        + "[Lnet/minecraft/world/level/levelgen/DensityFunction;"
        + "[Ldev/denismasterherobrine/generatoraccelerator2/dfc/codegen/SplineRt;I)V");

    protected final NoiseSpec[] specs;
    protected final BlendedSpec[] blended;
    protected final DensityFunction[] externs;
    protected final SplineRt[] splines;
    /** Per-instance column kernel states ({@code NoiseSpec.Column} / {@code BlendedSpec.Column}). Null entries for programs without them. */
    protected final Object[] states;
    /** Number of scratch slots the program needs. Callers pass a {@code double[]} at least this long. */
    public final int scratchSize;
    /** The chunk's flat-cache grid: its first quart column and its side. A program of no chunk has none (side 0). */
    private int gridX, gridZ, gridSide;

    public CompiledProgram(NoiseSpec[] specs, BlendedSpec[] blended, DensityFunction[] externs, SplineRt[] splines, Object[] states, int scratchSize) {
        this.specs = specs;
        this.blended = blended;
        this.externs = externs;
        this.splines = splines;
        this.states = states;
        this.scratchSize = scratchSize;
    }

    public DensityFunction[] externs() {
        return externs;
    }

    /** Sets the flat-cache grid of the chunk the program is bound to. Each template does this before it hands the program out. */
    final void grid(FlatGrid grid) {
        this.gridX = grid.quartX();
        this.gridZ = grid.quartZ();
        this.gridSide = grid.side();
    }

    /** {@code Node.InFlatGrid}: 1.0 when {@code NoiseChunk.FlatCache} answers the block column from its stored values, else 0.0. */
    public final double inFlatGrid(int x, int z) {
        int i = (x >> 2) - this.gridX;
        int j = (z >> 2) - this.gridZ;
        return i >= 0 && j >= 0 && i < this.gridSide && j < this.gridSide ? 1.0 : 0.0;
    }
}
