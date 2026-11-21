package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import net.minecraft.world.level.levelgen.structure.templatesystem.CappedProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The processor a capped processor runs on some of the blocks, which may be another mod's ({@code structure.StructurePlacementSafety}). */
@Mixin(CappedProcessor.class)
public interface CappedProcessorAccessor {
    @Accessor("delegate")
    StructureProcessor ga2$delegate();
}
