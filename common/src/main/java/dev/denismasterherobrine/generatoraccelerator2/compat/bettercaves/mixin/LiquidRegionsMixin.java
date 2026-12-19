package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.Random;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Better Caves' liquid regions with several structure starts at once. Older builds make a chunk's regions in that step and draw their
 * borders from one shared {@code Random}, seeded per chunk. Here every thread has its own, so a border no longer depends on the other
 * threads. Newer builds have no such field.
 */
@Mixin(targets = "com.yungnickyoung.minecraft.bettercaves.worldgen.liquidregion.LiquidRegions", remap = false)
public abstract class LiquidRegionsMixin {
    @Unique
    private static final ThreadLocal<Random> ga2$RANDOM = ThreadLocal.withInitial(Random::new);

    @ModifyExpressionValue(method = "getOrCreateLiquidBlocksForChunk", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
        target = "Lcom/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegions;rand:Ljava/util/Random;"), require = 0)
    private Random ga2$ownRandom(Random shared) {
        return ga2$RANDOM.get();
    }
}
