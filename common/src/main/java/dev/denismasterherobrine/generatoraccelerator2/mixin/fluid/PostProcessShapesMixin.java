package dev.denismasterherobrine.generatoraccelerator2.mixin.fluid;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.fluid.PostProcessShapes;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Leaves out the shape updates of blocks that keep vanilla's {@code updateShape}, and the writes of states the chunk already holds,
 * in a chunk's post-processing ({@link PostProcessShapes}). Applied late so the mixin plugin sees other mods' changes (hooks
 * {@code fluids.postProcessShapes} and {@code fluids.postProcessWrites}).
 */
@Mixin(value = LevelChunk.class, priority = 5000)
public abstract class PostProcessShapesMixin {
    @WrapOperation(method = "postProcessGeneration", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/block/Block;updateFromNeighbourShapes(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
        require = 0)
    private BlockState ga2$staticShape(BlockState state, LevelAccessor level, BlockPos pos, Operation<BlockState> original) {
        PostProcessShapes.SHAPES_ASKED.increment();
        if (PostProcessShapes.shapesOn() && PostProcessShapes.isStatic(state.getBlock())) {
            PostProcessShapes.SHAPES_LEFT_OUT.increment();
            return state;
        }
        return original.call(state, level, pos);
    }

    @WrapOperation(method = "postProcessGeneration", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/Level;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"),
        require = 0)
    private boolean ga2$sameState(Level level, BlockPos pos, BlockState state, int flags, Operation<Boolean> original) {
        PostProcessShapes.WRITES_ASKED.increment();
        // the position lies in this chunk, so the chunk's own state is the state the write would replace
        if (PostProcessShapes.writesOn() && ((LevelChunk) (Object) this).getBlockState(pos) == state) {
            PostProcessShapes.WRITES_LEFT_OUT.increment();
            return false;
        }
        return original.call(level, pos, state, flags);
    }
}
