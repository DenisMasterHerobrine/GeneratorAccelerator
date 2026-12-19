package dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.ArchShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.biomeswevegone.BiomesWeveGoneMixins;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Walks an arch's balls inside the piece's box only ({@link ArchShape}). Applied late, because the plugin first inspects other mods'
 * changes to the method (hook {@code biomeswevegone.arches}). Applied only with the code it was written against.
 */
@Mixin(targets = BiomesWeveGoneMixins.ARCH_STRUCTURE, priority = 5000)
public abstract class ArchStructureMixin {
    @Inject(method = "generate", at = @At("HEAD"), cancellable = true, require = 0)
    private static void ga2$insideTheBox(long seed, double thickness, double frequency, BlockPos center, BoundingBox area, Consumer<BlockPos> action,
                                         CallbackInfo ci) {
        if (ArchShape.generate(seed, thickness, frequency, center, area, action)) {
            ci.cancel();
        }
    }
}
