package dev.denismasterherobrine.generatoraccelerator2.fluid;

import dev.denismasterherobrine.generatoraccelerator2.chunkload.ChunkLoadStats;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.platform.PlatformHooks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

/**
 * Water and lava that cannot flow anywhere, where vanilla does work that has no effect.
 *
 * <p>Server: the aquifer marks a water block for a fluid update when two aquifer cells are about as close. All ocean cells hold
 * sea level, so the marks fall on about half of the ocean water below sea level. It marks lava and water at the walls of caves
 * and lakes the same way. When the chunk becomes ticking, {@code LevelChunk.postProcessGeneration} ticks each marked fluid on the
 * server thread. A water source block above another water source block, with water sources on all four sides, does not change in
 * that tick. The fluid below it is a water source, which water from above cannot replace. Water cannot pass into a side that holds
 * a water source. A wall (a block that blocks motion and holds no fluid) takes no fluid either, so the same holds for a source
 * between walls and sources of its own fluid, of water or of lava. The tick of such a block is skipped ({@link #tickDoesNothing}).
 * The test reads the world just before the tick. Earlier ticks of the same chunk are seen. Off when another mod changes the call
 * or the fluid's tick (hook {@code fluids.postProcess}), or with {@code -Dgeneratoraccelerator2.fluids.postProcessSkip=false}.
 * {@code -Dgeneratoraccelerator2.fluids.postProcessWalls=false} skips water in water only.
 *
 * <p>Client: {@code LiquidBlockRenderer.tesselate} computes the blended water colour before it checks which faces show. The colour
 * costs a biome lookup per block of the blend square (25 at the default blend). Each Y layer is cached separately. A water block with water blocks on all six
 * sides shows no face, and the method returns without drawing. Such a block is not passed to the renderer ({@link #hidden}). Off when
 * another mod changes the renderer's face checks (hook {@code fluids.hiddenWater}), while a mod draws water its own way
 * ({@link PlatformHooks#vanillaFluidRendering}), or with {@code -Dgeneratoraccelerator2.fluids.hiddenWaterSkip=false}.
 */
public final class StillWater {
    private StillWater() {}

    private static final boolean POST_PROCESS_SKIP = !"false".equals(System.getProperty("generatoraccelerator2.fluids.postProcessSkip"));
    /** Sources held in by walls, and lava. {@code -Dgeneratoraccelerator2.fluids.postProcessWalls=false} keeps the rule to water in water. */
    private static final boolean WALLS = !"false".equals(System.getProperty("generatoraccelerator2.fluids.postProcessWalls"));
    private static final boolean HIDDEN_SKIP = !"false".equals(System.getProperty("generatoraccelerator2.fluids.hiddenWaterSkip"));
    private static final HookTargets.Hook POST_PROCESS_HOOK = HookTargets.hook(HookTargets.FLUID_POST_PROCESS);
    private static final HookTargets.Hook HIDDEN_HOOK = HookTargets.hook(HookTargets.FLUID_HIDDEN_WATER);
    private static final Direction[] HORIZONTAL = { Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST };
    private static final Direction[] ALL = Direction.values();

    public static boolean postProcessSkipOn() {
        return POST_PROCESS_SKIP && POST_PROCESS_HOOK.allowed();
    }

    public static boolean hiddenSkipOn() {
        return HIDDEN_SKIP && HIDDEN_HOOK.allowed();
    }

    /**
     * True when the post-processing tick of {@code fluid} at {@code pos} in {@code chunk} changes nothing. Server thread only.
     * Counts every tick asked about and every tick left out.
     */
    public static boolean tickDoesNothing(LevelChunk chunk, Level level, BlockPos pos, FluidState fluid) {
        ChunkLoadStats.FLUID_TICKS.increment();
        if (!postProcessSkipOn()) {
            return false;
        }
        int still = still(chunk, chunk.getPos(), level, pos, fluid);
        if (still == NOT_STILL) {
            return false;
        }
        ChunkLoadStats.FLUID_TICKS_SKIPPED.increment();
        if (still == STILL_BY_WALLS) {
            ChunkLoadStats.FLUID_TICKS_SKIPPED_WALLS.increment();
        }
        return true;
    }

    /**
     * True when the tick of {@code fluid} at {@code pos} changes nothing and the block is a LiquidBlock. {@code inside} gives the
     * blocks of chunk {@code chunk}. {@code outside} gives the others.
     */
    public static boolean stillSource(BlockGetter inside, ChunkPos chunk, BlockGetter outside, BlockPos pos, FluidState fluid) {
        return still(inside, chunk, outside, pos, fluid) != NOT_STILL;
    }

    private static final int NOT_STILL = 0, STILL_IN_WATER = 1, STILL_BY_WALLS = 2;

    /**
     * A source block of water or lava does not change in its tick when nothing around it can take fluid. The tick of a source tries
     * the block below, then the four sides ({@code FlowingFluid.spread}). The block below takes nothing when it is a source of the
     * same fluid in a LiquidBlock: the new fluid there is the falling fluid of the source above, and a water source is replaced only
     * by a fluid outside the water tag, a lava source only by one inside it. A side takes nothing when it holds a source of the same
     * fluid. A wall takes nothing anywhere: a block that blocks motion and is not a fluid container cannot hold fluid
     * ({@code FlowingFluid.canHoldFluid}). Returns which rule held: water in water, or a rule that needed a wall or was lava.
     */
    private static int still(BlockGetter inside, ChunkPos chunk, BlockGetter outside, BlockPos pos, FluidState fluid) {
        Fluid type = fluid.getType();
        Block block;
        if (type == Fluids.WATER) {
            // water from above replaces water below only when the new fluid is outside the water tag
            if (!Fluids.WATER.is(FluidTags.WATER) || !Fluids.FLOWING_WATER.is(FluidTags.WATER)) {
                return NOT_STILL;
            }
            block = Blocks.WATER;
        } else if (type == Fluids.LAVA && WALLS) {
            // lava below is replaced only by a fluid inside the water tag
            if (Fluids.LAVA.is(FluidTags.WATER) || Fluids.FLOWING_LAVA.is(FluidTags.WATER)) {
                return NOT_STILL;
            }
            block = Blocks.LAVA;
        } else {
            return NOT_STILL;
        }
        // postProcessGeneration skips the shape update of a LiquidBlock only. Other blocks holding fluid keep their tick.
        if (!read(inside, chunk, outside, pos).is(block)) {
            return NOT_STILL;
        }
        boolean walls = type != Fluids.WATER;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        // a LiquidBlock below, so the new fluid computed for it is the same fluid as well
        BlockState below = read(inside, chunk, outside, at.setWithOffset(pos, Direction.DOWN));
        if (!below.is(block) || below.getFluidState().getType() != type) {
            if (!WALLS || !wall(below)) {
                return NOT_STILL;
            }
            walls = true;
        }
        for (Direction d : HORIZONTAL) {
            BlockState side = read(inside, chunk, outside, at.setWithOffset(pos, d));
            if (side.getFluidState().getType() != type) {
                if (!WALLS || !wall(side)) {
                    return NOT_STILL;
                }
                walls = true;
            }
        }
        return walls ? STILL_BY_WALLS : STILL_IN_WATER;
    }

    /** A block no fluid spreads into: it blocks motion and is not a fluid container, so {@code FlowingFluid.canHoldFluid} is false. */
    static boolean wall(BlockState state) {
        return !(state.getBlock() instanceof LiquidBlockContainer) && state.blocksMotion();
    }

    /** The block at {@code pos}, from the chunk's own sections when inside it. The level gives the same block there. */
    private static BlockState read(BlockGetter inside, ChunkPos chunk, BlockGetter outside, BlockPos pos) {
        if (pos.getX() >> 4 == chunk.x && pos.getZ() >> 4 == chunk.z) {
            return inside.getBlockState(pos);
        }
        return outside.getBlockState(pos);
    }

    /**
     * True when {@code LiquidBlockRenderer.tesselate} of {@code fluid} at {@code pos} draws no face. Called on mesh threads. Counts
     * every water block asked about and every block left out.
     */
    public static boolean hidden(BlockAndTintGetter level, BlockPos pos, FluidState fluid) {
        if (!fluid.getType().isSame(Fluids.WATER)) {
            return false;
        }
        ChunkLoadStats.WATER_MESHED.increment();
        if (!hiddenSkipOn() || !PlatformHooks.vanillaFluidRendering(fluid.getType()) || !surrounded(level, pos)) {
            return false;
        }
        ChunkLoadStats.WATER_HIDDEN.increment();
        return true;
    }

    /**
     * True when all six neighbours of {@code pos} are water blocks. A water block hides the adjacent water face on both platforms.
     * Vanilla compares the fluids. NeoForge asks {@code shouldHideAdjacentFluidFace}, whose default LiquidBlock keeps.
     */
    public static boolean surrounded(BlockGetter level, BlockPos pos) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (Direction d : ALL) {
            if (!level.getBlockState(at.setWithOffset(pos, d)).is(Blocks.WATER)) {
                return false;
            }
        }
        return true;
    }
}
