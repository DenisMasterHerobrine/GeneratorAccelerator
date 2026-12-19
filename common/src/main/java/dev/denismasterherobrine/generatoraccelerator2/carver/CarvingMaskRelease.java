package dev.denismasterherobrine.generatoraccelerator2.carver;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.mixin.carver.CarvingMaskAccessor;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.ProtoChunk;

/**
 * Drops a chunk's carving mask once the chunk is carved.
 *
 * <p>A chunk's carvers mark the blocks they carve in its mask ({@code ProtoChunk.getOrCreateCarvingMask}). Vanilla keeps the mask on
 * the chunk until it is full, and saves it with every unfinished chunk. Only the carvers of the chunk itself write the mask, after
 * blending with old chunks ({@code Blender.addAroundOldChunksCarvingMaskFilter}) set its filter in the same step. Nothing in
 * vanilla reads it later: {@code PlacementContext.getCarvingMask} is left over from a placement modifier that is gone.
 *
 * <p>Code that asks a chunk's mask after it was dropped is noticed by the chunk ({@code ProtoChunkCarvingMasksMixin}): the drop is
 * logged and turned off. {@code -Dgeneratoraccelerator2.carvingMaskRelease=false} keeps every mask.
 */
public final class CarvingMaskRelease {
    private CarvingMaskRelease() {}

    public static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.carvingMaskRelease"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.CARVER_MASK_RELEASE);

    /** Implemented by {@code ProtoChunk} (mixin). */
    public interface Masks {
        /** Takes the mask off the chunk and marks it dropped. Returns the mask, or null when there was none. */
        CarvingMask ga2$dropCarvingMask();
    }

    /** Set when code asked a mask after its drop. */
    private static volatile boolean broken;

    public static final LongAdder RELEASED = new LongAdder(), BYTES = new LongAdder(), LATE_READS = new LongAdder();

    public static boolean on() {
        return ENABLED && !broken && HOOK.allowed();
    }

    /** The carvers are done with {@code chunk}. Drops its mask. */
    public static void carved(ChunkAccess chunk) {
        if (!(chunk instanceof ProtoChunk) || chunk instanceof ImposterProtoChunk || !on()) {
            return;
        }
        CarvingMask mask = ((Masks) chunk).ga2$dropCarvingMask();
        if (mask != null) {
            RELEASED.increment();
            // the bit set's words, 8 bytes each
            BYTES.add(((CarvingMaskAccessor) mask).ga2$mask().size() / 8);
        }
    }

    /** A chunk was asked for a mask it dropped. */
    public static void readAfterDrop(ChunkPos pos) {
        LATE_READS.increment();
        if (!broken) {
            broken = true;
            Ga2Log.get("Memory").warn("carving mask of chunk {} read after its release -> carving mask release off", pos);
        }
    }

    public static String stats() {
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.carvingMaskRelease=false)"
            : broken ? " (off: a mask was read after its release)"
            : HookTargets.inspected(HookTargets.CARVER_MASK_RELEASE) && !HookTargets.allowed(HookTargets.CARVER_MASK_RELEASE)
                ? " (off: " + HookTargets.foreign(HookTargets.CARVER_MASK_RELEASE) + " change it)" : "";
        return String.format(Locale.ROOT, "carving masks dropped once carved: %,d (%.1f MB, %.1f KB each)",
            RELEASED.sum(), BYTES.sum() / 1048576.0, RELEASED.sum() == 0 ? 0.0 : BYTES.sum() / 1024.0 / RELEASED.sum())
            + state + (LATE_READS.sum() > 0 ? "; read after release " + LATE_READS.sum() : "");
    }
}
