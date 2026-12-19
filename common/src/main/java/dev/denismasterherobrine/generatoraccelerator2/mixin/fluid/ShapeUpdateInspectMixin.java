package dev.denismasterherobrine.generatoraccelerator2.mixin.fluid;

import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the shape update that a chunk's post-processing
 * leaves out (hook {@code fluids.postProcessShapes}, {@code fluid.PostProcessShapes}).
 */
@Mixin(targets = { "net.minecraft.world.level.block.Block", "net.minecraft.world.level.block.state.BlockBehaviour",
    "net.minecraft.world.level.block.state.BlockBehaviour$BlockStateBase" }, priority = 5000)
public abstract class ShapeUpdateInspectMixin {
}
