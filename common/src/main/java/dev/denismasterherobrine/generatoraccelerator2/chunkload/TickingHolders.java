package dev.denismasterherobrine.generatoraccelerator2.chunkload;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.mixin.chunkload.ChunkMapUpdatingInvoker;
import it.unimi.dsi.fastutil.objects.Reference2BooleanLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2BooleanMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;

/**
 * The holders whose ticket level makes their chunk block ticking, per chunk map. {@code ServerChunkCache.tickChunks} walks every
 * holder of the map each tick to find the ticking chunks. During a pregeneration the map holds tens of thousands of holders and
 * a handful tick: the walk was 1-9% of the server thread in testers' profiles. The tick walks this set instead and asks each
 * holder for its ticking chunk as vanilla does.
 *
 * <p>The order differs from the map's. Vanilla shuffles the list before it ticks the chunks, and the shuffle draws one random
 * number per entry whatever the order. The map's own order follows the moment each holder was made, which differs between
 * runs anyway. Kept in step by {@code ChunkHolder.updateFutures}, on the server thread. Off with
 * {@code -Dgeneratoraccelerator2.tickingHolders=false}, and when another mod changes {@code tickChunks} or {@code updateFutures}.
 *
 * <p>Holders of other mods' classes are walked as well while the map shows them, whatever their level. Sable puts a
 * {@code PlotChunkHolder} into the map for each chunk of a sub-level. It has no ticket and overrides {@code updateFutures} with
 * nothing, so the set never learns of it. Left out, its chunks did not tick and their changed blocks were never sent: a block
 * broken on a sub-level came back for the client and stayed until something else sent its position.
 */
public final class TickingHolders {
    private TickingHolders() {}

    private static final boolean SWITCH = !"false".equals(System.getProperty("generatoraccelerator2.tickingHolders"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.CHUNK_TICKING_HOLDERS);

    /** The chunk map that keeps the set. */
    public interface Owner {
        ReferenceLinkedOpenHashSet<ChunkHolder> ga2$tickingHolders();

        /** The holders of other mods' classes, each with whether the map has shown it yet. Locked on itself. */
        Reference2BooleanLinkedOpenHashMap<ChunkHolder> ga2$foreignHolders();
    }

    public static boolean enabled() {
        return SWITCH && HOOK.allowed();
    }

    /** After {@code updateFutures}: whether the holder's ticket level now makes its chunk block ticking. */
    public static void update(Owner map, ChunkHolder holder, boolean ticking) {
        ReferenceLinkedOpenHashSet<ChunkHolder> set = map.ga2$tickingHolders();
        if (ticking) {
            set.add(holder);
        } else {
            set.remove(holder);
        }
    }

    /** A holder was made. The game's own class reports its level through {@link #update}, other classes need not. */
    public static void created(Owner map, ChunkHolder holder) {
        if (holder.getClass() != ChunkHolder.class) {
            Reference2BooleanLinkedOpenHashMap<ChunkHolder> foreign = map.ga2$foreignHolders();
            synchronized (foreign) {
                foreign.put(holder, false);
            }
        }
    }

    /** The holders {@code tickChunks} asks for their ticking chunk. Server thread. */
    public static Iterable<ChunkHolder> walk(ChunkMap map) {
        Owner owner = (Owner) map;
        ReferenceLinkedOpenHashSet<ChunkHolder> set = owner.ga2$tickingHolders();
        Reference2BooleanLinkedOpenHashMap<ChunkHolder> foreign = owner.ga2$foreignHolders();
        synchronized (foreign) {
            if (foreign.isEmpty()) {
                return set;
            }
            ChunkMapUpdatingInvoker holders = (ChunkMapUpdatingInvoker) map;
            List<ChunkHolder> walked = new ArrayList<>(set.size() + foreign.size());
            walked.addAll(set);
            Iterator<Reference2BooleanMap.Entry<ChunkHolder>> it = foreign.reference2BooleanEntrySet().iterator();
            while (it.hasNext()) {
                Reference2BooleanMap.Entry<ChunkHolder> entry = it.next();
                ChunkHolder holder = entry.getKey();
                long pos = holder.getPos().toLong();
                if (holders.ga2$visibleChunk(pos) == holder) {
                    entry.setValue(true);
                    if (!set.contains(holder)) {
                        walked.add(holder);
                    }
                } else if (entry.getBooleanValue() && holders.ga2$updatingChunk(pos) != holder) {
                    it.remove();
                }
            }
            return walked;
        }
    }

    /** As many holders as {@link #walk} gives at most. */
    public static int count(ChunkMap map) {
        Owner owner = (Owner) map;
        return owner.ga2$tickingHolders().size() + owner.ga2$foreignHolders().size();
    }
}
