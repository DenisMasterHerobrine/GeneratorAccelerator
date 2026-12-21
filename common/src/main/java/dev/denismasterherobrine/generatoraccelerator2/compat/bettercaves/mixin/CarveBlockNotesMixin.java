package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.BetterCavesMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.CaveCarving;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** For a comparison of GA2's carving with the mod's ({@link CaveCarving}): the mod's code notes a block instead of digging it. */
@Mixin(targets = BetterCavesMixins.ABSTRACT_CARVER, remap = false)
public abstract class CarveBlockNotesMixin {
    @Inject(method = "carveBlock", at = @At("HEAD"), cancellable = true, require = 0)
    private void ga2$note(CallbackInfo ci, @Local(argsOnly = true) BlockPos pos) {
        if (CaveCarving.note(pos)) {
            ci.cancel();
        }
    }
}
