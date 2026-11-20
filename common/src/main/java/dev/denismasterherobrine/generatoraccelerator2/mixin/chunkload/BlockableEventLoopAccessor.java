package dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload;

import java.util.Queue;
import net.minecraft.util.thread.BlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The task queue of an event loop. {@code getPendingTasksCount} walks the whole queue ({@code ConcurrentLinkedQueue.size}); with
 * thousands of chunk tasks queued, asking it per chunk holder stalled the server thread for seconds.
 */
@Mixin(BlockableEventLoop.class)
public interface BlockableEventLoopAccessor {
    @Accessor("pendingRunnables")
    Queue<Runnable> ga2$pendingRunnables();
}
