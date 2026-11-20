package dev.denismasterherobrine.generatoraccelerator2.fabric.gametest.mixin;

import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The game test server ticks as fast as it can: between ticks it only runs the tasks already queued. A dedicated server waits for
 * the next tick and meanwhile runs tasks as they come, chunk tasks only while the tick has time left. Without that wait the chunk
 * tasks (promotion to full chunks among them) waited behind back-to-back ticks, and the measured generation was not a server's.
 * {@code -Dga2.gametest.realTicks=false} keeps the game test server's own loop.
 */
@Mixin(GameTestServer.class)
abstract class RealTicksMixin {
    private static final boolean REAL_TICKS = !"false".equals(System.getProperty("ga2.gametest.realTicks"));

    @Inject(method = "waitUntilNextTick", at = @At("TAIL"), remap = false)
    private void ga2$waitAsAServer(CallbackInfo ci) {
        if (REAL_TICKS) {
            MinecraftServer server = (MinecraftServer) (Object) this;
            server.managedBlock(() -> !((ServerTimeInvoker) server).ga2$haveTime());
        }
    }
}
