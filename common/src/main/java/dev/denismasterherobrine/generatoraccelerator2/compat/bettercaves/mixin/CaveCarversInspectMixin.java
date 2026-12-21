package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.BetterCavesMixins;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. Applied late so the mixin plugin can record other mods' changes to the carvers, their noise and their regions, whose work
 * GA2's carving does (hook {@code bettercaves.carving}, {@code compat.bettercaves.CaveCarving}).
 */
@Mixin(targets = { BetterCavesMixins.CAVE_CARVER, BetterCavesMixins.CAVERN_CARVER, BetterCavesMixins.NOISE_GEN, BetterCavesMixins.NOISE_RANGE },
    priority = 5000, remap = false)
public abstract class CaveCarversInspectMixin {
}
