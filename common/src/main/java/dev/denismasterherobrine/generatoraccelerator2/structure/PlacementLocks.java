package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;

/**
 * Which structure starts several chunks may place at the same time. A start is shared by every chunk it overlaps, and placing
 * it usually changes its pieces (height fixes, chest and spawner flags, template boxes), so GA2 places a start for one chunk at
 * a time ({@code mixin.structure.StructureStartMixin}). A compat module registers a structure here once its pieces' placement
 * was reviewed: it changes neither the piece nor the start and writes only its own chunk. Every piece of the start must be of
 * the reviewed class. The structure's {@code afterPlace} must be vanilla's empty one.
 *
 * <p>Vanilla's jigsaw starts (villages, outposts, bastions, ancient cities, trail ruins, trial chambers) go without the lock
 * since Dec 2026 ({@link #jigsaw}). A jigsaw piece's placement only hands its position, rotation and the chunk's box to its
 * pool element. A single or legacy element makes new placement settings on every call and places its template, a feature
 * element places its feature, a list element calls its members, an empty one does nothing. None of them changes the piece,
 * the start or the element, and {@code JigsawStructure} has no {@code afterPlace} of its own. The start's own
 * {@code placeInChunk} only reads the pieces' boxes, which no placement moves. In a profiled vanilla pregeneration jigsaw
 * pieces were 61% of the time in structure placement, and workers waited 4 s out of 34 for a start another chunk was placing,
 * each holding its area locks meanwhile.
 *
 * <p>Mineshafts go without the lock while the decoration runs under GA2's area locks ({@link #SMALL_PIECES}). Those locks keep
 * decorations that run at the same time at least 3 chunks apart. A piece both of them place has blocks in two chunks 3 apart,
 * so it spans 34 blocks or more on that axis. A piece that spans at most 33 blocks both ways is therefore placed by one chunk
 * at a time, lock or no lock, and what the piece keeps for itself is safe: a spider corridor's "spawner placed" flag is the
 * only thing a mineshaft piece changes when it is placed. Nothing is shared between a mineshaft's pieces, the structure has no
 * {@code afterPlace}, and its pieces' boxes do not move after the layout. Every piece of the start must be one of vanilla's
 * four mineshaft piece classes and within that span. Mineshafts were a third of the time in structure placement, and
 * nearly every decoration that kept the wide guard square did so for a mineshaft (30% of all decorations in a vanilla
 * pregeneration). Outside the area locks (decoration on the worldgen thread, another chunk system) the start's lock is taken.
 *
 * <p>{@code -Dgeneratoraccelerator2.placementLocks=all} keeps the lock for every start,
 * {@code -Dgeneratoraccelerator2.placementLocks.jigsaw=false} for the jigsaw starts,
 * {@code -Dgeneratoraccelerator2.placementLocks.small=false} for the mineshafts.
 */
public final class PlacementLocks {
    private static final boolean ALL = "all".equals(System.getProperty("generatoraccelerator2.placementLocks"));
    private static final Map<String, Reviewed> REVIEWED = new ConcurrentHashMap<>();

    /** Placements made without the start's lock. */
    public static final LongAdder UNLOCKED = new LongAdder();
    /** Placements of jigsaw starts made without the start's lock, and placements under a start's lock. */
    public static final LongAdder JIGSAW_UNLOCKED = new LongAdder();
    public static final LongAdder LOCKED = new LongAdder();
    private static final boolean JIGSAW = !"false".equals(System.getProperty("generatoraccelerator2.placementLocks.jigsaw"));
    private static final HookTargets.Hook JIGSAW_HOOK = HookTargets.hook(HookTargets.STRUCTURE_JIGSAW_PLACEMENT);

    /** Placements of starts of small pieces made without the start's lock, under the area locks. */
    public static final LongAdder SMALL_UNLOCKED = new LongAdder();
    private static final boolean SMALL = !"false".equals(System.getProperty("generatoraccelerator2.placementLocks.small"));
    private static final HookTargets.Hook SMALL_HOOK = HookTargets.hook(HookTargets.STRUCTURE_SMALL_PIECES);
    /** The widest a piece may be, in blocks along x and z, to be placed by one chunk at a time under the area locks. */
    static final int SMALL_SPAN = 33;
    /** Vanilla's mineshaft pieces. Placing one changes nothing but the piece's own state. */
    private static final Set<Class<?>> MINESHAFT_PIECES = Set.of(MineshaftPieces.MineShaftCorridor.class, MineshaftPieces.MineShaftCrossing.class,
        MineshaftPieces.MineShaftRoom.class, MineshaftPieces.MineShaftStairs.class);

    /**
     * {@link #verdict}'s answers. {@link #LOCK_FREE}: no lock for any placement. {@link #SMALL_PIECES}: none for a placement by a
     * decoration under GA2's area locks.
     */
    public static final byte UNDECIDED = 0, LOCK_FREE = 1, LOCK = 2, SMALL_PIECES = 3;

    /** What {@code mixin.structure.StructureStartMixin} gives this class: {@link #verdict}'s answer for the start, kept once decided. */
    public interface Verdict {
        byte ga2$placementVerdict();
    }

    /** Whether a chunk's placement of {@code start} takes the start's lock when its decoration runs under the area locks. */
    public static boolean locked(StructureStart start) {
        byte verdict = ((Verdict) (Object) start).ga2$placementVerdict();
        return verdict != LOCK_FREE && verdict != SMALL_PIECES && needed(start);
    }

    /** What {@code mixin.structure.ListPoolElementAccessor} gives this class. */
    public interface ListElements {
        List<StructurePoolElement> ga2$elements();
    }

    /**
     * Whether several chunks may place {@code start} at the same time because it is a plain jigsaw start: vanilla's
     * {@code JigsawStructure}, every piece a {@code PoolElementStructurePiece} itself, every pool element one of vanilla's five
     * kinds. {@link #UNDECIDED} while the classes involved were not inspected for other mods' changes yet. The answer for a
     * start does not change otherwise, and the start keeps it. A mineshaft of small pieces answers {@link #SMALL_PIECES}.
     */
    public static byte verdict(StructureStart start) {
        if (ALL) {
            return LOCK;
        }
        Class<?> structure = start.getStructure().getClass();
        List<StructurePiece> pieces = start.getPieces();
        if (pieces.isEmpty()) {
            return LOCK;
        }
        if (structure == MineshaftStructure.class) {
            if (!SMALL) {
                return LOCK;
            }
            for (int i = 0; i < pieces.size(); i++) {
                StructurePiece piece = pieces.get(i);
                BoundingBox box = piece.getBoundingBox();
                if (!MINESHAFT_PIECES.contains(piece.getClass()) || box.getXSpan() > SMALL_SPAN || box.getZSpan() > SMALL_SPAN) {
                    return LOCK;
                }
            }
            if (!SMALL_HOOK.allowed()) {
                return HookTargets.inspected(HookTargets.STRUCTURE_SMALL_PIECES) ? LOCK : UNDECIDED;
            }
            return SMALL_PIECES;
        }
        if (structure != JigsawStructure.class || !JIGSAW) {
            return LOCK;
        }
        for (int i = 0; i < pieces.size(); i++) {
            StructurePiece piece = pieces.get(i);
            if (piece.getClass() != PoolElementStructurePiece.class || !plain(((PoolElementStructurePiece) piece).getElement(), 0)) {
                return LOCK;
            }
        }
        if (!JIGSAW_HOOK.allowed()) {
            return HookTargets.inspected(HookTargets.STRUCTURE_JIGSAW_PLACEMENT) ? LOCK : UNDECIDED;
        }
        return LOCK_FREE;
    }

    /** One of vanilla's pool elements, whose {@code place} changes nothing of its own. */
    private static boolean plain(StructurePoolElement element, int depth) {
        Class<?> c = element.getClass();
        if (c == SinglePoolElement.class || c == LegacySinglePoolElement.class || c == FeaturePoolElement.class || c == EmptyPoolElement.class) {
            return true;
        }
        if (c == ListPoolElement.class && depth < 4 && element instanceof ListElements list) {
            for (StructurePoolElement member : list.ga2$elements()) {
                if (!plain(member, depth + 1)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    public static String stats() {
        return "structure starts placed by several chunks at once: jigsaw placements without the start's lock " + JIGSAW_UNLOCKED.sum()
            + ", placements of starts of small pieces (mineshafts) without it " + SMALL_UNLOCKED.sum()
            + (!SMALL ? " (off by -Dgeneratoraccelerator2.placementLocks.small=false)"
                : HookTargets.inspected(HookTargets.STRUCTURE_SMALL_PIECES) && !HookTargets.allowed(HookTargets.STRUCTURE_SMALL_PIECES)
                    ? " (off, " + HookTargets.foreign(HookTargets.STRUCTURE_SMALL_PIECES) + " change it)" : "")
            + ", placements under a start's lock " + LOCKED.sum()
            + (!JIGSAW ? " (jigsaw: off by -Dgeneratoraccelerator2.placementLocks.jigsaw=false)"
                : HookTargets.inspected(HookTargets.STRUCTURE_JIGSAW_PLACEMENT) && !HookTargets.allowed(HookTargets.STRUCTURE_JIGSAW_PLACEMENT)
                    ? " (jigsaw: off, " + HookTargets.foreign(HookTargets.STRUCTURE_JIGSAW_PLACEMENT) + " change it)" : "");
    }

    private record Reviewed(String piece, HookTargets.Hook hook) {}

    private PlacementLocks() {}

    /** The starts of {@code structure} made of {@code piece} alone need no lock while the hook {@code key} is allowed (class names). */
    public static void register(String structure, String piece, String key) {
        REVIEWED.put(structure, new Reviewed(piece, HookTargets.hook(key)));
    }

    /** True when only one chunk at a time may place {@code start}. */
    public static boolean needed(StructureStart start) {
        if (ALL || REVIEWED.isEmpty()) {
            return true;
        }
        Reviewed r = REVIEWED.get(start.getStructure().getClass().getName());
        return r == null || !r.hook().allowed() || !only(start.getPieces(), r.piece());
    }

    static boolean only(List<? extends StructurePiece> pieces, String name) {
        Class<?> known = null;
        for (int i = 0; i < pieces.size(); i++) {
            Class<?> c = pieces.get(i).getClass();
            if (c != known) {
                if (!c.getName().equals(name)) {
                    return false;
                }
                known = c;
            }
        }
        return true;
    }
}
