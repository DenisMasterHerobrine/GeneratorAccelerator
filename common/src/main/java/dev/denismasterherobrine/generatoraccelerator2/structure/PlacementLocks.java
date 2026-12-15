package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;

/**
 * Which structure starts several chunks may place at the same time. A start is shared by every chunk it overlaps, and placing
 * it usually changes its pieces (height fixes, chest and spawner flags, template boxes), so GA2 places a start for one chunk at
 * a time ({@code mixin.structure.StructureStartMixin}). A compat module registers a structure here once its pieces' placement
 * was reviewed: it changes neither the piece nor the start and writes only its own chunk. Every piece of the start must be of
 * the reviewed class. The structure's {@code afterPlace} must be vanilla's empty one.
 *
 * <p>{@code -Dgeneratoraccelerator2.placementLocks=all} keeps the lock for every start.
 */
public final class PlacementLocks {
    private static final boolean ALL = "all".equals(System.getProperty("generatoraccelerator2.placementLocks"));
    private static final Map<String, Reviewed> REVIEWED = new ConcurrentHashMap<>();

    /** Placements made without the start's lock. */
    public static final LongAdder UNLOCKED = new LongAdder();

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
        if (r == null || !r.hook().allowed() || !only(start.getPieces(), r.piece())) {
            return true;
        }
        UNLOCKED.increment();
        return false;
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
