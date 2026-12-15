package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the jigsaw blocks and bounding boxes of the
 * pool elements whose repeats are left out (hook {@code structures.jigsawRepeats}, {@code structure.JigsawRepeats}).
 */
@Mixin(value = { SinglePoolElement.class, LegacySinglePoolElement.class, FeaturePoolElement.class }, priority = 5000)
public abstract class JigsawElementsInspectMixin {
}
