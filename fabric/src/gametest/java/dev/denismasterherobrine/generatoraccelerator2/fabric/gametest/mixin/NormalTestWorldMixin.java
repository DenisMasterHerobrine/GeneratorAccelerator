package dev.denismasterherobrine.generatoraccelerator2.fabric.gametest.mixin;

import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * The game test server always builds a superflat overworld, which never reaches the noise router GA2 accelerates. The
 * worldgen measurements need the default preset, so its lookup in the server's world loader is swapped.
 *
 * <p>{@code method_40377} is the loader lambda of {@link GameTestServer#create}; the run is development only, where the
 * merged game jar keeps that name, hence {@code remap = false}.</p>
 */
@Mixin(GameTestServer.class)
abstract class NormalTestWorldMixin {
    @ModifyArg(method = "method_40377", remap = false, at = @At(value = "INVOKE", remap = false,
        target = "Lnet/minecraft/core/Registry;getHolderOrThrow(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/core/Holder$Reference;"))
    private static ResourceKey<?> ga2$normalPreset(ResourceKey<?> preset) {
        return preset == WorldPresets.FLAT ? (ResourceKey<WorldPreset>) WorldPresets.NORMAL : preset;
    }
}
