package dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.BiomesWeveGoneMixins;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the placement of an arch's pieces. Chunks
 * place one arch at the same time only while that placement changes no piece (hook {@code biomeswevegone.archPlacement},
 * {@code structure.PlacementLocks}).
 */
@Mixin(targets = BiomesWeveGoneMixins.ARCH_PIECE, priority = 5000)
public abstract class ArchPieceInspectMixin {
}
