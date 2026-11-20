package dev.denismasterherobrine.generatoraccelerator2.fabric.gametest.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** {@code MinecraftServer.haveTime}: whether the current tick still has time before the next one is due. */
@Mixin(MinecraftServer.class)
public interface ServerTimeInvoker {
    @Invoker(value = "haveTime", remap = false)
    boolean ga2$haveTime();
}
