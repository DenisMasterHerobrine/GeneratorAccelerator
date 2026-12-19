package dev.denismasterherobrine.generatoraccelerator2.aquifer;

import javax.annotation.Nullable;

import net.minecraft.world.level.block.state.BlockState;

import net.minecraft.world.level.levelgen.Aquifer;

import net.minecraft.world.level.levelgen.DensityFunction;

/** Duck interface added to {@code Aquifer.NoiseBasedAquifer} by mixin. */
public interface Ga2Aquifer {
    /**
     * True when every block of the cell {@code [x0, x0 + w) x [y0, y0 + h) x [z0, z0 + w)} whose density is non-positive
     * is air. The answer must not require the aquifer to compute anything vanilla would not. No block may be lava of the
     * global picker.
     * Each neighbourhood the cell touches must be classified, with every fluid level at or below {@code y0}. For a mixed
     * neighbourhood the air line counts as its fluid level. False whenever that is not known.
     */
    boolean ga2$cellAir(int x0, int y0, int z0, int w, int h);

    /**
     * {@code computeSubstance(new SinglePointContext(x, y, z), density)}. The context is made only when the block's search
     * samples the barrier noise. GA2's carvers ask at every carved block.
     */
    BlockState ga2$substanceAt(int x, int y, int z, double density);

    /**
     * {@code computeSubstance(context, density)} for the noise fill. Calls the fast path directly instead of through its hook,
     * which made a callback object per block. The fast path only runs when no other mod changes the aquifer's methods. The
     * hook is then the only code before vanilla's body.
     */
    BlockState ga2$substance(DensityFunction.FunctionContext context, double density);

    /**
     * {@link #ga2$substance} for a block whose density is known to be at most 0 and is not computed yet. Most such blocks are
     * decided by the fluid levels around them alone. Returns the block's state, or {@code AquiferFastPath.NEEDS_DENSITY} when the
     * aquifer's pressure terms have to compare against the density. The caller then asks {@link #ga2$substance} with it. Nothing
     * the second call would not have computed is computed by the first.
     */
    Object ga2$substanceBelowZero(DensityFunction.FunctionContext context);

    /** {@code shouldScheduleFluidUpdate()} without the hook's callback object. Resolves the pending flag as the hook does. */
    boolean ga2$scheduleFlag();

    /** Whether GA2's fast path answers this aquifer, i.e. no other mod changes its methods. */
    boolean ga2$fast();

    /**
     * The global fluid picker, when {@link #ga2$cellAir} is false for every cell where the picker gives lava or no air, and that
     * picker's fluids depend on y alone (vanilla's). Null otherwise.
     */
    @Nullable
    Aquifer.FluidPicker ga2$skyPicker();

    /**
     * Only blocks of one column will be asked from this aquifer ({@code structure.HeightWalk}). Its fluid statuses are then computed when a
     * block of the column can read them. Called before the first block.
     */
    void ga2$oneColumn();
}
