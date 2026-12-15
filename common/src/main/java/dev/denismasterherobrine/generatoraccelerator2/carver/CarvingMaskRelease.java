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
import net.minecraft.world.level.levelgen.GenerationStep;

/**
 * Drops a carving step's mask once the chunk is carved, when no placement reads that step.
 *
 * <p>A chunk's carvers mark the blocks they carve in the step's mask ({@code ProtoChunk.getOrCreateCarvingMask}). Vanilla keeps the
 * masks on the chunk until it is full, and saves them with every unfinished chunk. Only the carvers of the chunk itself write the
 * mask. Only the {@code carving_mask} placement modifier reads it later, through {@code PlacementContext.getCarvingMask}, and that
 * placement can read the mask of a neighbouring chunk too. So a step's mask has no reader left once the chunk is carved, as long
 * as no {@code carving_mask} placement of that step exists. In vanilla only {@code seagrass_simple} has one, for the liquid step.
 * The air step's mask, the one that holds carved blocks, has no reader at all.
 *
 * <p>Every {@code carving_mask} placement is noted when it is made ({@code CarvingMaskPlacementMixin}), from the registry or inline
 * in another feature or a jigsaw pool. A step noted once stays read for the rest of the run. Code that asks a chunk's mask directly
 * after it was dropped is noticed by the chunk ({@code ProtoChunkCarvingMasksMixin}): the drop is logged and turned off.
 * {@code -Dgeneratoraccelerator2.carvingMaskRelease=false} keeps every mask.
 */
public final class CarvingMaskRelease {
    private CarvingMaskRelease() {}

    public static final boolean ENABLED = !"false".equals(System.getProperty("generatoraccelerator2.carvingMaskRelease"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.CARVER_MASK_RELEASE);

    /** Implemented by {@code ProtoChunk} (mixin). */
    public interface Masks {
        /** Takes the step's mask off the chunk and marks the step dropped. Returns the mask, or null when there was none. */
        CarvingMask ga2$dropCarvingMask(GenerationStep.Carving step);
    }

    /** Bit per carving step that a {@code carving_mask} placement reads. */
    private static volatile int read;
    /** Set when code asked a mask after its drop. */
    private static volatile boolean broken;

    public static final LongAdder RELEASED = new LongAdder(), BYTES = new LongAdder(), LATE_READS = new LongAdder();

    /** A {@code carving_mask} placement of {@code step} was made. */
    public static synchronized void placementMade(GenerationStep.Carving step) {
        read |= 1 << step.ordinal();
    }

    public static boolean on() {
        return ENABLED && !broken && HOOK.allowed();
    }

    /** The carvers of {@code step} are done with {@code chunk}. Drops the step's mask when nothing reads it. */
    public static void carved(ChunkAccess chunk, GenerationStep.Carving step) {
        if ((read & 1 << step.ordinal()) != 0 || !(chunk instanceof ProtoChunk) || chunk instanceof ImposterProtoChunk || !on()) {
            return;
        }
        CarvingMask mask = ((Masks) chunk).ga2$dropCarvingMask(step);
        if (mask != null) {
            RELEASED.increment();
            // the bit set's words, 8 bytes each
            BYTES.add(((CarvingMaskAccessor) mask).ga2$mask().size() / 8);
        }
    }

    /** A chunk was asked for a mask it dropped. */
    public static void readAfterDrop(ChunkPos pos, GenerationStep.Carving step) {
        LATE_READS.increment();
        if (!broken) {
            broken = true;
            Ga2Log.get("Memory").warn("{} carving mask of chunk {} read after its release -> carving mask release off", step.getSerializedName(), pos);
        }
    }

    public static String stats() {
        int steps = read;
        String state = !ENABLED ? " (off by -Dgeneratoraccelerator2.carvingMaskRelease=false)"
            : broken ? " (off: a mask was read after its release)"
            : HookTargets.inspected(HookTargets.CARVER_MASK_RELEASE) && !HookTargets.allowed(HookTargets.CARVER_MASK_RELEASE)
                ? " (off: " + HookTargets.foreign(HookTargets.CARVER_MASK_RELEASE) + " change it)" : "";
        return String.format(Locale.ROOT, "carving masks dropped once carved: %,d (%.1f MB, %.1f KB each); steps read by placements: air %s, liquid %s",
            RELEASED.sum(), BYTES.sum() / 1048576.0, RELEASED.sum() == 0 ? 0.0 : BYTES.sum() / 1024.0 / RELEASED.sum(),
            (steps & 1) != 0 ? "yes" : "no", (steps & 2) != 0 ? "yes" : "no")
            + state + (LATE_READS.sum() > 0 ? "; read after release " + LATE_READS.sum() : "");
    }
}
