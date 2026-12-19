package dev.denismasterherobrine.generatoraccelerator2.compat.bclib.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.compat.bclib.BCLibTemplates;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.ConcurrentStatics;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Stores a synchronized map as BCLib's template memo ({@link BCLibTemplates}). Without a match the memo stays a {@code HashMap} and
 * BCLib's template features keep placing one at a time.
 */
@Mixin(targets = "org.betterx.bclib.api.v2.levelgen.structures.StructureNBT", remap = false)
public abstract class StructureNbtCacheMixin {
    @WrapOperation(method = "<clinit>", at = @At(value = "FIELD",
        target = "Lorg/betterx/bclib/api/v2/levelgen/structures/StructureNBT;READER_CACHE:Ljava/util/Map;", opcode = Opcodes.PUTSTATIC), require = 0)
    private static void ga2$synchronizedCache(Map<Object, Object> cache, Operation<Void> original) {
        original.call(Collections.synchronizedMap(new HashMap<>(cache)));
        ConcurrentStatics.made(BCLibTemplates.READER_CACHE);
    }
}
