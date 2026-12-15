package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import net.minecraft.server.level.GenerationChunkHolder;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the holder methods a generation task's layer
 * calls for each chunk. A layer leaves the call out for a chunk that has the status already ({@code scheduling.layerSkips}).
 */
@Mixin(value = GenerationChunkHolder.class, priority = 5000)
public abstract class GenerationChunkHolderLayerInspectMixin {
}
