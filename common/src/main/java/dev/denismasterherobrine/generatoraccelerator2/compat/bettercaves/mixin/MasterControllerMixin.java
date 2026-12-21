package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Set;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Better Caves' cave carver with several chunks carved at once. One controller per level carves every chunk and remembers all carved
 * chunks in a {@code HashSet} of positions. GA2 remembers them itself, under a lock and as packed positions, which take a third of the memory
 * or less. The mod's own set stays empty. The rest of the controller is only read while carving.
 */
@Mixin(targets = "com.yungnickyoung.minecraft.bettercaves.worldgen.controller.MasterController", remap = false)
public abstract class MasterControllerMixin {
    @Unique
    private final LongOpenHashSet ga2$carved = new LongOpenHashSet();

    @WrapOperation(method = "carve", at = @At(value = "INVOKE", target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"), require = 0)
    private boolean ga2$carvedBefore(Set<Object> carved, Object pos, Operation<Boolean> original) {
        synchronized (this.ga2$carved) {
            return this.ga2$carved.contains(((ChunkPos) pos).toLong());
        }
    }

    @WrapOperation(method = "carve", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 0)
    private boolean ga2$carvedNow(Set<Object> carved, Object pos, Operation<Boolean> original) {
        synchronized (this.ga2$carved) {
            return this.ga2$carved.add(((ChunkPos) pos).toLong());
        }
    }
}
