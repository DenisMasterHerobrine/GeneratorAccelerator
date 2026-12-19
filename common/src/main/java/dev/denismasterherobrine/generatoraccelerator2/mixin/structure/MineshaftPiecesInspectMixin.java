package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to how a mineshaft piece is placed. While nobody
 * changes that, decorations under GA2's area locks place a mineshaft without its start's lock (hook
 * {@code structures.smallPiecePlacement}, {@code structure.PlacementLocks}).
 */
@Mixin(value = { MineshaftPieces.MineShaftCorridor.class, MineshaftPieces.MineShaftCrossing.class, MineshaftPieces.MineShaftRoom.class,
    MineshaftPieces.MineShaftStairs.class, MineshaftStructure.class },
    targets = "net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces$MineShaftPiece", priority = 5000)
public abstract class MineshaftPiecesInspectMixin {
}
