package dev.denismasterherobrine.generatoraccelerator2.mixin.scheduling;

import net.minecraft.Util;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What vanilla's worker threads do with an uncaught exception, for GA2's own scheduling threads ({@code scheduling.MailboxThreads}). */
@Mixin(Util.class)
public interface UtilInvoker {
    @Invoker("onThreadException")
    static void ga2$onThreadException(Thread thread, Throwable throwable) {
        throw new AssertionError();
    }
}
