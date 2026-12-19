package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import dev.denismasterherobrine.generatoraccelerator2.storage.CleanLoads;
import java.util.List;
import java.util.Queue;
import javax.annotation.Nullable;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.SavedTick;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * A tick list that tells whether it still holds exactly the ticks its chunk was read with ({@link CleanLoads}): the list from the
 * chunk's data waits unpacked, and nothing was scheduled since. Applied late so the mixin plugin sees other mods' changes (hook
 * {@code storage.cleanLoadTicks}).
 */
@Mixin(value = LevelChunkTicks.class, priority = 5000)
public abstract class LevelChunkTicksLoadMixin<T> implements CleanLoads.Ticks {
    @Shadow @Final private Queue<ScheduledTick<T>> tickQueue;
    @Shadow @Nullable private List<SavedTick<T>> pendingTicks;

    @Override
    public boolean ga2$packedAsLoaded() {
        return this.pendingTicks != null && this.tickQueue.isEmpty();
    }
}
