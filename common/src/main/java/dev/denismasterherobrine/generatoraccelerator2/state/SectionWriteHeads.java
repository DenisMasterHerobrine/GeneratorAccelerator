package dev.denismasterherobrine.generatoraccelerator2.state;

import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import java.lang.invoke.MethodHandle;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Other mods' injections at the head of {@code LevelChunkSection.setBlockState} that GA2's body of that method runs itself, as Mixin
 * would run them ({@code mixin.state.SectionWriteMixin}). Block Swap's {@code replaceState} writes the configured replacement instead
 * of a swapped state and cancels. Null when the mod is not loaded.
 */
public final class SectionWriteHeads {
    private SectionWriteHeads() {}

    /** {@code replaceState(x, y, z, state, useLocks, cir)} merged into the section. */
    public static final MethodHandle BLOCK_SWAP = Reflect.mergedMethod(LevelChunkSection.class, "$replaceState", false, void.class,
        int.class, int.class, int.class, BlockState.class, boolean.class, CallbackInfoReturnable.class);
}
