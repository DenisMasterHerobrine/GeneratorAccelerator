package dev.denismasterherobrine.generatoraccelerator2.mixin.state;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.compat.lithium.LithiumSections;
import dev.denismasterherobrine.generatoraccelerator2.state.SectionWriteHeads;
import dev.denismasterherobrine.generatoraccelerator2.platform.PlatformHooks;
import dev.denismasterherobrine.generatoraccelerator2.state.StateFast;
import dev.denismasterherobrine.generatoraccelerator2.state.StateFlags;
import java.lang.invoke.MethodHandle;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code LevelChunkSection.setBlockState} that reads the counted properties of both states from their flags ({@link StateFlags}).
 * Vanilla asks each state, its block and its fluid state on every write. The counts change exactly as in vanilla, including
 * the air test. Every block write in worldgen and in game ends here. The body is put in place once the class is
 * complete, only when no other mod changed the method ({@code compat.LateOverwrites}). Otherwise vanilla's method runs with the
 * other mods' changes, and {@code state.sectionWrite} reads as changed.
 */
@Mixin(value = LevelChunkSection.class, priority = 5000)
public abstract class SectionWriteMixin {
    @Shadow
    public short nonEmptyBlockCount;
    @Shadow
    public short tickingBlockCount;
    @Shadow
    public short tickingFluidCount;
    @Shadow
    @Final
    private PalettedContainer<BlockState> states;

    @Unique
    private static final HookTargets.Hook GA2$HOOK = HookTargets.hook(HookTargets.SECTION_WRITE);

    /** The body of {@code setBlockState(x, y, z, state, useLocks)}. Reads counted properties from both states' flags. Same counts. */
    @Unique
    private BlockState ga2$setBlockState(int x, int y, int z, BlockState state, boolean useLocks) {
        MethodHandle head = SectionWriteHeads.BLOCK_SWAP;
        if (head != null) {
            // Block Swap's head injection, run as Mixin runs it: it writes its replacement and cancels
            CallbackInfoReturnable<BlockState> cir = new CallbackInfoReturnable<>("setBlockState", true);
            try {
                head.invoke((LevelChunkSection) (Object) this, x, y, z, state, useLocks, cir);
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
            if (cir.isCancelled()) {
                return cir.getReturnValue();
            }
        }
        BlockState old = useLocks ? this.states.getAndSet(x, y, z, state) : this.states.getAndSetUnchecked(x, y, z, state);
        // Lithium's counter update runs right after the swap in vanilla's method, so it runs here too
        LithiumSections.afterSwap((LevelChunkSection) (Object) this, x, y, z, state, useLocks, old);
        if ((StateFast.ENABLED && GA2$HOOK.allowed())) {
            int fo = StateFlags.of(old);
            int fn = StateFlags.of(state);
            if ((fo & StateFlags.NON_EMPTY) != 0) {
                this.nonEmptyBlockCount--;
                if ((fo & StateFlags.TICKING) != 0) {
                    this.tickingBlockCount--;
                }
            }
            if ((fo & StateFlags.FLUID) != 0) {
                this.tickingFluidCount--;
            }
            if ((fn & StateFlags.NON_EMPTY) != 0) {
                this.nonEmptyBlockCount++;
                if ((fn & StateFlags.TICKING) != 0) {
                    this.tickingBlockCount++;
                }
            }
            if ((fn & StateFlags.FLUID) != 0) {
                this.tickingFluidCount++;
            }
            return old;
        }
        FluidState fluidOld = old.getFluidState();
        FluidState fluidNew = state.getFluidState();
        if (!old.isAir()) {
            this.nonEmptyBlockCount--;
            if (old.isRandomlyTicking()) {
                this.tickingBlockCount--;
            }
        }
        if (!fluidOld.isEmpty()) {
            this.tickingFluidCount--;
        }
        if (!state.isAir()) {
            this.nonEmptyBlockCount++;
            if (state.isRandomlyTicking()) {
                this.tickingBlockCount++;
            }
        }
        if (!fluidNew.isEmpty()) {
            this.tickingFluidCount++;
        }
        return old;
    }
}
