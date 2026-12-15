package dev.denismasterherobrine.generatoraccelerator2.mixin.fluid;

import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the shape update and the block write that a
 * chunk's post-processing leaves out (hooks {@code fluids.postProcessShapes} and {@code fluids.postProcessWrites},
 * {@code fluid.PostProcessShapes}).
 */
@Mixin(targets = { "net.minecraft.world.level.block.Block", "net.minecraft.world.level.block.state.BlockBehaviour",
    "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase", "net.minecraft.world.level.Level" }, priority = 5000)
public abstract class ShapeUpdateInspectMixin {
}
