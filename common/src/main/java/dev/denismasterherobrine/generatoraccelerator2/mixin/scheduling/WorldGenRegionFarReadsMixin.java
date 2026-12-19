package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.FarReads;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A parallel decoration's region reports the chunks it hands out from 2 or more chunks away ({@link FarReads}), when vanilla's
 * lookup asks whether the region has the chunk. The lookup itself is untouched. Applied late so the mixin plugin sees other mods'
 * changes (hook {@code scheduling.farReads}).
 */
@Mixin(value = WorldGenRegion.class, priority = 5000)
public abstract class WorldGenRegionFarReadsMixin {
    @Shadow @Final private ChunkAccess center;
    @Shadow @Final private ChunkStatus generatingStatus;

    /** The running decoration's guard when this is its region, else null. */
    @Unique
    private FarReads.Guard ga2$far;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void ga2$farGuard(CallbackInfo ci) {
        this.ga2$far = FarReads.guardFor(this.center.getPos(), this.generatingStatus);
    }

    @ModifyExpressionValue(method = "getChunk(IILnet/minecraft/world/level/chunk/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/WorldGenRegion;hasChunk(II)Z"), require = 0)
    private boolean ga2$farRead(boolean present, @Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int z,
                                @Local(argsOnly = true) ChunkStatus status) {
        FarReads.seen();
        FarReads.Guard guard = this.ga2$far;
        if (guard != null && present && guard.isFar(x, z)) {
            guard.read(x, z, status);
        }
        return present;
    }
}
