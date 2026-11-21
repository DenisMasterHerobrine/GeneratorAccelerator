package dev.denismasterherobrine.generatoraccelerator2.storage;

import dev.denismasterherobrine.generatoraccelerator2.chunkio.VerifyCounter;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.mixin.storage.ListTagInvoker;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import javax.annotation.Nullable;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.chunk.ChunkAccess;

/**
 * {@code ChunkSerializer.packOffsets}: one list tag per section, holding the section's post-processing positions as short tags. Vanilla
 * walks each list with a boxing iterator and adds one short at a time, and each add checks the element type. Here each section's tag
 * is made from its shorts in one go, with the type set once. The tags are equal to vanilla's and write the same bytes. A list another
 * thread may change is packed under its lock by the caller ({@code compat.c2me.PostProcessingLocks}), as before.
 *
 * <p>An unloading chunk's lists are packed ahead on {@link SavePrep}'s threads, from a copy of the lists. The save takes that
 * tag if the lists still hold exactly the copied shorts. Comparing the shorts costs far less than building the tags.
 *
 * <p>Off when another mod changes the method (hook {@code storage.postProcessing}), or with
 * {@code -Dgeneratoraccelerator2.postProcessingTags=false}.
 */
public final class PostProcessingTags {
    private PostProcessingTags() {}

    /** Not final so the exactness test can compare both ways. */
    public static boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.postProcessingTags"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STORAGE_POST_PROCESSING);

    public static boolean enabled() {
        return ENABLED && HOOK.allowed();
    }

    /**
     * The short tags of every packed position ({@code ProtoChunk.packOffsetCoordinates}: 0 to 4095). {@code ShortTag.valueOf} keeps
     * tags only up to 1023 and makes a new one for every other position. A short tag cannot change ({@code copy} returns it), so
     * lists may share them, as they share vanilla's own.
     */
    private static final ShortTag[] POSITIONS = new ShortTag[4096];

    static {
        for (int i = 0; i < POSITIONS.length; i++) {
            POSITIONS[i] = ShortTag.valueOf((short) i);
        }
    }

    /** {@code ShortTag.valueOf(value)}, from {@link #POSITIONS} for a packed position. */
    static ShortTag tag(short value) {
        return value >= 0 && value < POSITIONS.length ? POSITIONS[value] : ShortTag.valueOf(value);
    }

    /** A chunk's lists as copied on a worker (null for no list), and the tag packed from the copy. */
    record Prepared(short[][] copy, ListTag tag) {}

    /**
     * Tags packed ahead, by the chunk's array of lists ({@code ChunkAccess.getPostProcessing}, compared by identity). An entry
     * leaves when the save takes it or when the unload task ran ({@link #discard}).
     */
    private static final Map<ShortList[], Prepared> PREPARED = new ConcurrentHashMap<>();
    public static final LongAdder TAKEN = new LongAdder();
    public static final LongAdder CHANGED = new LongAdder();
    private static final VerifyCounter VERIFY = new VerifyCounter("savePrepPostProcessing");

    /** {@code packOffsets(lists)}: the tag packed ahead if the lists did not change since, else a new one. */
    public static ListTag pack(ShortList[] lists) {
        if (!PREPARED.isEmpty()) {
            Prepared prepared = PREPARED.remove(lists);
            if (prepared != null) {
                boolean same;
                try {
                    same = same(prepared.copy(), lists);
                } catch (RuntimeException e) {
                    same = false;
                }
                if (same) {
                    TAKEN.increment();
                    if (VERIFY.sample()) {
                        ListTag expected = build(lists);
                        VERIFY.result(prepared.tag().equals(expected), "post-processing", expected, prepared.tag());
                    }
                    return prepared.tag();
                }
                CHANGED.increment();
            }
        }
        return build(lists);
    }

    /** The tag of {@code lists}, built now. */
    static ListTag build(ShortList[] lists) {
        ListTag out = new ListTag();
        for (ShortList list : lists) {
            out.add(section(list == null ? null : list.toShortArray()));
        }
        return out;
    }

    /**
     * Copies the post-processing lists of an unloading {@code chunk} and packs their tag for its save. Worker thread, without the
     * lists' lock: a list torn by a writer gives a copy the save finds changed, or an exception here and nothing packed.
     */
    static void prepare(ChunkAccess chunk, @Nullable CompletableFuture<Void> job) {
        ShortList[] lists = chunk.getPostProcessing();
        Prepared prepared;
        try {
            prepared = prepare(lists);
        } catch (RuntimeException e) {
            return;
        }
        if (prepared == null) {
            return;
        }
        PREPARED.put(lists, prepared);
        if (job != null && job.isDone()) {
            // the save went on without waiting, and its discard may have run before the put
            PREPARED.remove(lists, prepared);
        }
    }

    /** A copy of {@code lists} and its tag, or null when no list holds a position (the save's tag is then cheap). */
    @Nullable
    static Prepared prepare(ShortList[] lists) {
        short[][] copy = new short[lists.length][];
        boolean any = false;
        for (int i = 0; i < lists.length; i++) {
            ShortList list = lists[i];
            if (list != null) {
                copy[i] = list.toShortArray();
                any |= copy[i].length > 0;
            }
        }
        if (!any) {
            return null;
        }
        ListTag out = new ListTag();
        for (short[] section : copy) {
            out.add(section(section));
        }
        return new Prepared(copy, out);
    }

    /** Puts a prepared tag in place, as {@link #prepare(ChunkAccess, CompletableFuture)} does (tests). */
    static void put(ShortList[] lists, Prepared prepared) {
        PREPARED.put(lists, prepared);
    }

    /** The lists hold exactly the copied shorts, null where the copy has none. */
    static boolean same(short[][] copy, ShortList[] lists) {
        if (copy.length != lists.length) {
            return false;
        }
        for (int i = 0; i < copy.length; i++) {
            short[] c = copy[i];
            ShortList list = lists[i];
            if (c == null || list == null) {
                if (c != null || list != null) {
                    return false;
                }
                continue;
            }
            int n = c.length;
            if (list.size() != n) {
                return false;
            }
            for (int k = 0; k < n; k++) {
                if (list.getShort(k) != c[k]) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Drops the tag packed ahead for {@code chunk}, once its unload task ran. Main thread. */
    static void discard(ChunkAccess chunk) {
        if (!PREPARED.isEmpty()) {
            PREPARED.remove(chunk.getPostProcessing());
        }
    }

    /** For a server that stopped with unload tasks still queued. */
    static void clear() {
        PREPARED.clear();
    }

    /** A section's list: empty (no type) for no list or an empty one, as vanilla's empty tag. */
    private static ListTag section(@Nullable short[] list) {
        if (list == null || list.length == 0) {
            return new ListTag();
        }
        int n = list.length;
        List<Tag> shorts = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            shorts.add(tag(list[i]));
        }
        return ListTagInvoker.ga2$of(shorts, Tag.TAG_SHORT);
    }
}
