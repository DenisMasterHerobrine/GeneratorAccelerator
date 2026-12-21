package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.LiquidTables;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.world.level.ChunkPos;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Better Caves' liquid regions during world generation.
 *
 * <p>Several structure starts at once: older builds make a chunk's regions in that step and draw their borders from one shared
 * {@code Random}, seeded per chunk. Here every thread has its own, so a border no longer depends on the other threads. Newer builds have no
 * such field.
 *
 * <p>Memory: the mod keeps the table of every chunk it ever generated. Here only the last ones stay ({@link LiquidTables}).
 */
@Mixin(targets = "com.yungnickyoung.minecraft.bettercaves.worldgen.liquidregion.LiquidRegions", remap = false)
public abstract class LiquidRegionsMixin {
    @Unique
    private static final ThreadLocal<Random> ga2$RANDOM = ThreadLocal.withInitial(Random::new);

    @Unique
    private final LiquidTables ga2$tables = new LiquidTables();

    @ModifyExpressionValue(method = "getOrCreateLiquidBlocksForChunk", at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
        target = "Lcom/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegions;rand:Ljava/util/Random;"), require = 0)
    private Random ga2$ownRandom(Random shared) {
        return ga2$RANDOM.get();
    }

    @Inject(method = "getOrCreateLiquidBlocksForChunk", at = @At("HEAD"), cancellable = true, require = 0)
    private void ga2$kept(ChunkPos pos, CallbackInfoReturnable<Object> cir) {
        Object table = this.ga2$tables.get(pos.x(), pos.z());
        if (table != null) {
            cir.setReturnValue(table);
        }
    }

    /** The mod's own map stays empty. */
    @WrapOperation(method = "getOrCreateLiquidBlocksForChunk", at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/ConcurrentHashMap;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"), require = 0)
    private Object ga2$keep(ConcurrentHashMap<Object, Object> all, Object pos, Object table, Operation<Object> original) {
        ChunkPos chunk = (ChunkPos) pos;
        this.ga2$tables.put(chunk.x(), chunk.z(), table);
        return null;
    }
}
