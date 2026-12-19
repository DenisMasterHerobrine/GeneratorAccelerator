package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.FarReads;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A parallel decoration's region reports the chunks it hands out from 2 or more chunks away ({@link FarReads}), at the distance
 * vanilla's lookup computes first. The lookup itself is untouched. Applied late so the mixin plugin sees other mods' changes
 * (hook {@code scheduling.farReads}).
 */
@Mixin(value = WorldGenRegion.class, priority = 5000)
public abstract class WorldGenRegionFarReadsMixin {
    @Shadow @Final private ChunkAccess center;
    @Shadow @Final private ChunkStep generatingStep;

    /** The running decoration's guard when this is its region, else null. */
    @Unique
    private FarReads.Guard ga2$far;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void ga2$farGuard(CallbackInfo ci) {
        this.ga2$far = FarReads.guardFor(this.center.getPos(), this.generatingStep.targetStatus());
    }

    @ModifyExpressionValue(method = "getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;Z)Lnet/minecraft/world/level/chunk/ChunkAccess;",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/ChunkPos;getChessboardDistance(II)I"), require = 0)
    private int ga2$farRead(int distance, @Local(argsOnly = true, ordinal = 0) int x, @Local(argsOnly = true, ordinal = 1) int z,
                            @Local(argsOnly = true) ChunkStatus status) {
        FarReads.seen();
        FarReads.Guard guard = this.ga2$far;
        if (distance >= 2 && guard != null) {
            guard.read(x, z, status);
        }
        return distance;
    }
}
