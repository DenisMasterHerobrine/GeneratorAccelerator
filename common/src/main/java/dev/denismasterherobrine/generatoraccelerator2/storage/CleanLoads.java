package dev.denismasterherobrine.generatoraccelerator2.storage;

import com.google.common.collect.MapMaker;
import dev.denismasterherobrine.generatoraccelerator2.chunkload.ChunkLoadStats;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkType;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.ticks.TickContainerAccess;

/**
 * A full chunk read from disk is written again only when something changed it.
 *
 * <p>Vanilla marks every chunk it reads as unsaved, so every loaded chunk is copied, encoded, compressed and written again at its
 * unload. Three calls of {@code SerializableChunkData.read} mark it ({@code setLightCorrect}, {@code setAllStarts},
 * {@code setAllReferences}) and the LIGHT step of the loading marks it twice more ({@code ThreadedLevelLightEngine.lightChunk}). None
 * of them changes what is saved. For a clean load these marks are left out. Every real change still marks the chunk: block and block
 * entity changes, light changes ({@code ChunkHolder.sectionLightChanged}), structure references.
 *
 * <p>Vanilla also relies on the marks for state that sets no flag. Those cases keep vanilla's save:
 * <ul>
 * <li>a chunk that starts block ticking ({@code postProcessGeneration}) is marked. Inhabited time, post-processing and upgrade
 * data only change in ticking chunks;</li>
 * <li>a chunk whose scheduled ticks changed is saved. The ticks a chunk is read with stay as read until the chunk starts ticking
 * ({@code LevelChunkTicks.pendingTicks}), and {@code pack} gives them back as they were, so a chunk that still holds exactly
 * those is clean (since Dec 2026: half of a pregenerated world's full chunks hold ticks, 240 leaf ticks each on average, and
 * each was written again after every read). Once the ticks are unpacked their saved delays count down with the game time, and a
 * tick scheduled since is new data: both are saved. Another mod's change to the tick list keeps the earlier rule, under
 * which only a chunk without ticks is clean ({@link HookTargets#STORAGE_CLEAN_LOAD_TICKS});</li>
 * <li>a tag the data fixer changed, a tag with mod data attachments, auxiliary light, missing heightmaps or light not marked
 * correct is not a clean load.</li>
 * </ul>
 * The tag is parsed on a worker ({@code SerializableChunkData.parse}) and read on the server thread, so a parsed chunk that may give
 * a clean load is noted by its data object. Off with {@code storage.toml skipUnchangedSaves = false}, or when another mod changes the
 * calls involved.
 */
public final class CleanLoads {
    private CleanLoads() {}

    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_CLEAN_LOADS);
    private static final HookTargets.Hook TICKS_HOOK = HookTargets.hook(HookTargets.STORAGE_CLEAN_LOAD_TICKS);
    /** {@code -Dgeneratoraccelerator2.cleanLoads.ticks=false}: a chunk read with scheduled ticks is always saved again. */
    private static final boolean PACKED_TICKS = !"false".equals(System.getProperty("generatoraccelerator2.cleanLoads.ticks"));

    /** A tick list that can tell whether it still holds exactly the ticks it was read with ({@code mixin.storage.LevelChunkTicksLoadMixin}). */
    public interface Ticks {
        /** The ticks read from the chunk's tag are not unpacked, and nothing was scheduled since. */
        boolean ga2$packedAsLoaded();
    }

    /** Whether a clean chunk may hold the scheduled ticks it was read with. */
    static boolean packedTicks() {
        return PACKED_TICKS && TICKS_HOOK.allowed();
    }

    /** Tags the data fixer changed on their way to {@code parse}. Weak keys, compared by identity. */
    private static final Map<CompoundTag, Boolean> UPGRADED = new MapMaker().weakKeys().concurrencyLevel(4).makeMap();
    /** Parsed chunks whose tag can give a clean load, until they are read. Weak keys, compared by identity. */
    private static final Map<SerializableChunkData, Boolean> CANDIDATES = new MapMaker().weakKeys().concurrencyLevel(4).makeMap();

    /** Whether the read on this thread is a clean load so far. */
    private static final ThreadLocal<boolean[]> READING = ThreadLocal.withInitial(() -> new boolean[1]);

    /** The clean flag of a level chunk ({@code mixin.storage.ChunkAccessCleanLoadMixin}). */
    public interface Flag {
        boolean ga2$cleanLoad();

        void ga2$setCleanLoad(boolean clean);

        /** Sets the unsaved flag as it was. 26.1 sets it only by {@code markUnsaved} and clears it only by a save. */
        void ga2$setUnsavedFlag(boolean unsaved);
    }

    public static boolean enabled() {
        return StorageConfig.cleanLoads() && HOOK.allowed();
    }

    /** After {@code ChunkMap.upgradeChunkTag}: the data fixer returned another tag than it was given. */
    public static void upgraded(CompoundTag in, CompoundTag out) {
        if (out != in && out != null) {
            UPGRADED.put(out, Boolean.TRUE);
        }
    }

    /** After {@code parse}: notes the data of a tag that can give a clean load. Any thread. */
    public static void parsed(CompoundTag tag, @Nullable SerializableChunkData data) {
        boolean upgraded = UPGRADED.remove(tag) != null;
        if (data != null && !upgraded && enabled() && candidate(tag)) {
            CANDIDATES.put(data, Boolean.TRUE);
        }
    }

    static boolean candidate(CompoundTag tag) {
        ChunkStatus status = SerializableChunkData.getChunkStatusFromTag(tag);
        return status != null && status.getChunkType() == ChunkType.LEVELCHUNK
            && tag.getBooleanOr("isLightOn", false)
            && !tag.contains("neoforge:attachments")
            && !tag.contains("fabric:attachments")
            && !tag.contains("neoforge:aux_lights")
            && (packedTicks() || tag.getListOrEmpty("block_ticks").isEmpty() && tag.getListOrEmpty("fluid_ticks").isEmpty());
    }

    /** At the head of {@code read}: whether the data can give a clean load. */
    public static void begin(SerializableChunkData data) {
        READING.get()[0] = CANDIDATES.remove(data) != null && enabled();
    }

    /** Inside {@code read}: whether a mark of the chunk being read is to be left out. */
    public static boolean reading(ChunkAccess chunk) {
        return READING.get()[0] && chunk instanceof LevelChunk;
    }

    /** Inside {@code read}: the chunk is no clean load after all (a heightmap was primed). */
    public static void notClean(ChunkAccess chunk) {
        boolean[] state = READING.get();
        if (state[0]) {
            state[0] = false;
            chunk.markUnsaved();
        }
    }

    /** At the return of {@code read}. */
    public static void end(ChunkAccess result) {
        boolean[] state = READING.get();
        if (state[0] && result instanceof ImposterProtoChunk imposter) {
            ((Flag) imposter.getWrapped()).ga2$setCleanLoad(true);
        }
        state[0] = false;
    }

    /** Whether the chunk, or the level chunk an imposter wraps, is a clean load not changed since. */
    public static boolean isClean(ChunkAccess chunk) {
        ChunkAccess c = chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
        return c instanceof LevelChunk && ((Flag) c).ga2$cleanLoad();
    }

    /**
     * At the head of {@code ChunkMap.save}. A clean chunk whose scheduled ticks are not the ones it was read with is saved as
     * vanilla saves it. A chunk that was only a neighbour is saved through its imposter, which answers for the level chunk.
     */
    public static void beforeSave(ChunkAccess chunk) {
        ChunkAccess c = chunk instanceof ImposterProtoChunk imposter ? imposter.getWrapped() : chunk;
        if (!(c instanceof LevelChunk level) || !((Flag) level).ga2$cleanLoad()) {
            return;
        }
        if (level.isUnsaved()) {
            return;
        }
        if (ticksChanged(level.getBlockTicks()) || ticksChanged(level.getFluidTicks())) {
            level.markUnsaved();
            return;
        }
        ChunkLoadStats.CLEAN_UNLOADS.increment();
    }

    /** Whether saving {@code ticks} now could write other tags than the chunk was read with. */
    private static boolean ticksChanged(TickContainerAccess<?> ticks) {
        if (ticks.count() == 0) {
            return false;
        }
        return !(packedTicks() && ticks instanceof Ticks packed && packed.ga2$packedAsLoaded());
    }
}
