package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import net.minecraft.world.level.levelgen.placement.PlacementContext;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the placement's mask lookup, which nothing in
 * vanilla calls. A mod that changes it may use it (hook {@code carvers.maskRelease}, {@code carver.CarvingMaskRelease}).
 */
@Mixin(value = PlacementContext.class, priority = 5000)
public abstract class CarvingMaskReadersInspectMixin {
}
