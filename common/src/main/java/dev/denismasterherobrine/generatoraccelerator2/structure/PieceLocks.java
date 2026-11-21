package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureSafetyScan;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import org.slf4j.Logger;

/**
 * Which structure starts may be placed by several chunks at once, without the start's monitor
 * ({@code StructureStartMixin}). A start is shared by every chunk it overlaps, and placing it may change its pieces (height
 * fixes, chest flags, template boxes), so a start is placed by one chunk at a time. Some modded pieces change nothing: BWG's
 * arches only compute their blocks and write those in the chunk. Their starts are large, and the chunks under one arch then
 * waited for each other (over a minute of worker time per Chunky run).
 *
 * <p>A start goes without the monitor when its structure keeps {@code Structure.afterPlace} as it is (empty) and every piece
 * passes {@link FeatureSafetyScan#pieceState}: its classes up to {@code StructurePiece} are modded, and its code changes no
 * field of the piece, no box and no static state. Vanilla's own pieces keep the monitor.
 *
 * <p>{@code -Dgeneratoraccelerator2.structures.lockFreePieces=false} keeps every start under its monitor.
 */
public final class PieceLocks {
    private PieceLocks() {}

    private static final Logger LOGGER = Ga2Log.get("Structures");
    static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("generatoraccelerator2.structures.lockFreePieces", "true"));

    public static final LongAdder FREE = new LongAdder();
    public static final LongAdder LOCKED = new LongAdder();

    /** Piece classes already logged. Several threads may compute a class value at once. */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    private static final ClassValue<Boolean> PIECES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            String shared = pieceState(type);
            if (shared != null) {
                return false;
            }
            if (LOGGED.add(type.getName())) {
                LOGGER.info("structure piece {}: changes no shared state -> placed by several chunks at once", type.getName());
            }
            return true;
        }
    };

    /** {@code Structure.afterPlace}'s parameters. */
    private static final Class<?>[] AFTER_PLACE = { WorldGenLevel.class, StructureManager.class, ChunkGenerator.class, RandomSource.class,
        BoundingBox.class, ChunkPos.class, PiecesContainer.class };

    /** False for a structure class that overrides {@code afterPlace}: it may change the start after its pieces are placed. */
    private static final ClassValue<Boolean> STRUCTURES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return !overridesAfterPlace(type);
        }
    };

    /** True when the structure class, or a superclass below {@code Structure}, declares {@code afterPlace}. */
    static boolean overridesAfterPlace(Class<?> type) {
        // by parameter types: Fabric runs the game under other method names
        for (Class<?> c = type; c != null && c != Structure.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers()) && Arrays.equals(m.getParameterTypes(), AFTER_PLACE)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Why a piece of this class must not be placed by two chunks at once, or null. */
    static String pieceState(Class<?> type) {
        Class<?> c = type;
        while (c != null && !c.getName().startsWith("net.minecraft.")) {
            c = c.getSuperclass();
        }
        if (c != StructurePiece.class) {
            return "a vanilla piece class (" + (c == null ? "none" : c.getName()) + ")";
        }
        try {
            return FeatureSafetyScan.pieceState(type, ModdedStructures.REVIEWED);
        } catch (Throwable t) {
            return "its code could not be checked (" + t + ")";
        }
    }

    /** True when a start of {@code structure} with these pieces may be placed by several chunks at once. */
    public static boolean lockFree(Structure structure, List<StructurePiece> pieces) {
        if (!ENABLED || pieces.isEmpty() || !STRUCTURES.get(structure.getClass())) {
            return false;
        }
        for (StructurePiece piece : pieces) {
            if (!PIECES.get(piece.getClass())) {
                return false;
            }
        }
        return true;
    }
}
