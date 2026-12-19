package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to how a jigsaw piece is placed and to what a
 * structure does after its pieces. While nobody changes those, several chunks place one jigsaw start at the same time (hook
 * {@code structures.jigsawPlacement}, {@code structure.PlacementLocks}).
 */
@Mixin(value = { PoolElementStructurePiece.class, ListPoolElement.class, EmptyPoolElement.class, JigsawStructure.class, Structure.class }, priority = 5000)
public abstract class JigsawPlacementInspectMixin {
}
