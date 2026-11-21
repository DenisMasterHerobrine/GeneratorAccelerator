package dev.denismasterherobrine.generatoraccelerator2.structure;

import dev.denismasterherobrine.generatoraccelerator2.Ga2Log;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.features.modded.FeatureSafetyScan;
import dev.denismasterherobrine.generatoraccelerator2.mixin.structure.CappedProcessorAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.structure.ListPoolElementAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.structure.ProcessorRuleAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.structure.RuleProcessorAccessor;
import dev.denismasterherobrine.generatoraccelerator2.mixin.structure.SinglePoolElementAccessor;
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
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlackstoneReplaceProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockAgeProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockRotProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.CappedProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.GravityProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.JigsawReplacementProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.LavaSubmergedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.NopProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.ProcessorRule;
import net.minecraft.world.level.levelgen.structure.templatesystem.ProtectedBlockProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import org.slf4j.Logger;

/**
 * Which structure starts two chunks may place at the same time, each its own pieces. A start is shared by every chunk it
 * overlaps, and {@code StructureStartMixin} places it one chunk at a time under the start's monitor. Most pieces do not
 * need that. Jigsaw pieces ({@link PoolElementStructurePiece}) keep nothing between placements: their fields are set when
 * the layout is made, and placing one only reads them, its template and its processors. The pieces of other kinds change
 * themselves while placed (height fixes, chest and spawner flags), and a structure's {@code afterPlace} may look at every
 * piece (desert pyramids, mansions). So a start is placed piece by piece only when every piece is a jigsaw piece whose
 * element is vanilla's and whose processors keep no state ({@link #elementSafe}) or one of vanilla's piece kinds read to
 * change only flags of their own ({@link #VANILLA_PIECES}) or another mod's piece whose code changes nothing shared
 * ({@link #moddedPieceSafe}), its structure does not override
 * {@code afterPlace}, and no other mod changes {@code placeInChunk} ({@link HookTargets#STRUCTURE_PLACE_IN_CHUNK}). Then
 * two chunks placing one piece at once are kept apart by the piece's area locks ({@code ParallelSteps.features}) and by
 * the piece's monitor. Every other start keeps the start's monitor.
 *
 * <p>The answer belongs to the start, not to a chunk: one chunk placing a start without its monitor while another holds it
 * would place one piece twice at once. It is decided once per start, the first time it is asked, and kept on the start
 * ({@link Cache}). {@code -Dgeneratoraccelerator2.structures.perPiece=false} places every start under its monitor.
 */
public final class StructurePlacementSafety {
    private StructurePlacementSafety() {}

    private static final Logger LOGGER = Ga2Log.get("Structures");

    private static final boolean PER_PIECE = !"false".equals(System.getProperty("generatoraccelerator2.structures.perPiece"));
    private static final HookTargets.Hook HOOK = HookTargets.hook(HookTargets.STRUCTURE_PLACE_IN_CHUNK);

    /** Starts decided, once each: placed piece by piece, and placed under the start's monitor. */
    public static final LongAdder STARTS_PER_PIECE = new LongAdder();
    public static final LongAdder STARTS_SERIALIZED = new LongAdder();

    /** The answer kept on a start ({@code StructureStartMixin}): 0 not decided yet, 1 piece by piece, 2 under the start's monitor. */
    public interface Cache {
        byte ga2$perPiece();

        void ga2$setPerPiece(byte answer);
    }

    static final byte UNKNOWN = 0;
    static final byte PER_PIECE_SAFE = 1;
    static final byte SERIALIZED = 2;

    /**
     * Decides starts one at a time. {@link HookTargets} answers no until the hook was inspected and yes afterwards, so two
     * threads deciding one start at once could disagree. The first answer is the one kept.
     */
    private static final Object DECIDING = new Object();

    public static boolean perPieceEnabled() {
        return PER_PIECE;
    }

    /** Whether {@code start} is placed piece by piece. One read of a field once decided. */
    public static boolean isPerPieceSafe(StructureStart start) {
        Cache cache = (Cache) (Object) start;
        byte answer = cache.ga2$perPiece();
        if (answer == UNKNOWN) {
            answer = decide(start, cache);
        }
        return answer == PER_PIECE_SAFE;
    }

    private static byte decide(StructureStart start, Cache cache) {
        synchronized (DECIDING) {
            byte answer = cache.ga2$perPiece();
            if (answer != UNKNOWN) {
                return answer;
            }
            boolean safe;
            try {
                safe = PER_PIECE && HOOK.allowed() && startSafe(start);
            } catch (Throwable t) {
                // anything unexpected (another mod's types): the start's monitor is always correct
                safe = false;
            }
            answer = safe ? PER_PIECE_SAFE : SERIALIZED;
            cache.ga2$setPerPiece(answer);
            (safe ? STARTS_PER_PIECE : STARTS_SERIALIZED).increment();
            return answer;
        }
    }

    /**
     * Vanilla's own piece kinds of mineshafts, nether fortresses and strongholds, read with javap for 1.21.1 from each class's
     * postProcess through every method of the family, {@code StructurePiece} included, that it reaches. They write only flags of
     * their own (a mineshaft corridor's {@code hasPlacedSpider}, a fortress corridor's {@code isNeedingChest}, a throne's or
     * portal room's {@code hasPlacedSpawner}, a chest corridor's {@code hasPlacedChest}), which the piece's monitor and its area
     * keys guard. None moves itself or writes its bounding box, another piece, the start or a static field. Stronghold pieces
     * share static block selectors, used only inside {@code generateBox}, which holds the selector ({@code StructurePieceMixin}).
     * End city pieces are left out: {@code TemplateStructurePiece.postProcess} assigns its bounding box anew on every placement.
     * Matched by exact class, so another mod's subclass keeps the start's monitor.
     */
    static final Set<Class<?>> VANILLA_PIECES = Set.of(
        MineshaftPieces.MineShaftCorridor.class, MineshaftPieces.MineShaftCrossing.class, MineshaftPieces.MineShaftRoom.class,
        MineshaftPieces.MineShaftStairs.class,
        NetherFortressPieces.BridgeCrossing.class, NetherFortressPieces.BridgeEndFiller.class, NetherFortressPieces.BridgeStraight.class,
        NetherFortressPieces.CastleCorridorStairsPiece.class, NetherFortressPieces.CastleCorridorTBalconyPiece.class, NetherFortressPieces.CastleEntrance.class,
        NetherFortressPieces.CastleSmallCorridorCrossingPiece.class, NetherFortressPieces.CastleSmallCorridorLeftTurnPiece.class,
        NetherFortressPieces.CastleSmallCorridorPiece.class, NetherFortressPieces.CastleSmallCorridorRightTurnPiece.class, NetherFortressPieces.CastleStalkRoom.class,
        NetherFortressPieces.MonsterThrone.class, NetherFortressPieces.RoomCrossing.class, NetherFortressPieces.StairsRoom.class, NetherFortressPieces.StartPiece.class,
        StrongholdPieces.ChestCorridor.class, StrongholdPieces.FillerCorridor.class, StrongholdPieces.FiveCrossing.class, StrongholdPieces.LeftTurn.class,
        StrongholdPieces.Library.class, StrongholdPieces.PortalRoom.class, StrongholdPieces.PrisonHall.class, StrongholdPieces.RightTurn.class,
        StrongholdPieces.RoomCrossing.class, StrongholdPieces.StairsDown.class, StrongholdPieces.StartPiece.class, StrongholdPieces.Straight.class,
        StrongholdPieces.StraightStairsDown.class);

    /** Every condition but the switch and the hook (tests ask this directly). */
    static boolean startSafe(StructureStart start) {
        if (start.getClass() != StructureStart.class || !start.isValid()) {
            return false;
        }
        List<StructurePiece> pieces = start.getPieces();
        if (pieces.isEmpty() || afterPlaceOverridden(start.getStructure().getClass())) {
            return false;
        }
        for (StructurePiece piece : pieces) {
            Class<?> type = piece.getClass();
            boolean safe = type == PoolElementStructurePiece.class ? elementSafe(((PoolElementStructurePiece) piece).getElement())
                : VANILLA_PIECES.contains(type) || moddedPieceSafe(type);
            if (!safe) {
                return false;
            }
        }
        return true;
    }

    /**
     * Another mod's piece kinds that change nothing while placed ({@link FeatureSafetyScan#pieceState}): BWG's arches and rocks only
     * compute their blocks and write them in the chunk. The piece's classes up to {@link StructurePiece} must all be modded, so a
     * subclass of a vanilla piece kind (whose code the scan does not read) keeps the start's monitor.
     */
    private static final ClassValue<Boolean> MODDED_PIECES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            String shared = moddedPieceState(type);
            if (!type.getName().startsWith("net.minecraft.") && LOGGED.add(type.getName())) {
                if (shared == null) {
                    LOGGER.info("structure piece {}: changes nothing shared -> placed piece by piece", type.getName());
                } else {
                    LOGGER.info("structure piece {}: {} -> its starts placed one chunk at a time", type.getName(), shared);
                }
            }
            return shared == null;
        }
    };

    static boolean moddedPieceSafe(Class<?> type) {
        return MODDED_PIECES.get(type);
    }

    /** Why a piece of this kind must not be placed by two chunks at once, or null. */
    static String moddedPieceState(Class<?> type) {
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

    /** {@code Structure.afterPlace}'s parameters. Overrides are found by them: the method's name differs between runtimes. */
    private static final Class<?>[] AFTER_PLACE = { WorldGenLevel.class, StructureManager.class, ChunkGenerator.class, RandomSource.class, BoundingBox.class,
        ChunkPos.class, PiecesContainer.class };

    private static final ClassValue<Boolean> AFTER_PLACE_OVERRIDDEN = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                for (Class<?> c = type; c != null && c != Structure.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() == void.class && Arrays.equals(m.getParameterTypes(), AFTER_PLACE)) {
                            return true;
                        }
                    }
                }
                return false;
            } catch (Throwable t) {
                // a class whose methods cannot be listed (a missing optional dependency): counted as overriding
                return true;
            }
        }
    };

    /** True when {@code structure} or a superclass below {@link Structure} declares its own {@code afterPlace}. */
    static boolean afterPlaceOverridden(Class<?> structure) {
        return AFTER_PLACE_OVERRIDDEN.get(structure);
    }

    /** Whether placing {@code element} keeps nothing between placements: one of vanilla's elements, with processors that keep no state. */
    static boolean elementSafe(StructurePoolElement element) {
        Class<?> type = element.getClass();
        if (type == EmptyPoolElement.class || type == FeaturePoolElement.class) {
            // a feature element places a feature, which decorations already run on several threads (FeatureSafetyScan)
            return true;
        }
        if (type == SinglePoolElement.class || type == LegacySinglePoolElement.class) {
            for (StructureProcessor processor : ((SinglePoolElementAccessor) (Object) element).ga2$processors().value().list()) {
                if (!processorSafe(processor)) {
                    return false;
                }
            }
            return true;
        }
        if (type == ListPoolElement.class) {
            for (StructurePoolElement inner : ((ListPoolElementAccessor) (Object) element).ga2$elements()) {
                if (!elementSafe(inner)) {
                    return false;
                }
            }
            return true;
        }
        // another mod's element: its place may keep state
        return false;
    }

    /**
     * Vanilla's processors, read with javap for 1.21.1: every field final and set only in the constructor, no static state
     * written outside class initialization. Their placement reads only their fields and the block passed in.
     */
    private static final Set<Class<?>> VANILLA_PROCESSORS = Set.of(BlackstoneReplaceProcessor.class, BlockAgeProcessor.class, BlockIgnoreProcessor.class,
        BlockRotProcessor.class, CappedProcessor.class, GravityProcessor.class, JigsawReplacementProcessor.class, LavaSubmergedBlockProcessor.class,
        NopProcessor.class, ProtectedBlockProcessor.class, RuleProcessor.class);

    /** Classes already logged. */
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();

    /**
     * A processor, or a part of a rule processor's rule, keeps no state between calls. Vanilla's processors are listed above.
     * Vanilla's rule tests and block entity modifiers are values made from their codecs. Another mod's class is looked through
     * by {@link FeatureSafetyScan}, and code too large to look through counts as keeping state.
     */
    private static final ClassValue<Boolean> STATELESS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            if (VANILLA_PROCESSORS.contains(type)) {
                return true;
            }
            if (type.getName().startsWith("net.minecraft.") && !StructureProcessor.class.isAssignableFrom(type)) {
                return true;
            }
            String shared;
            try {
                shared = FeatureSafetyScan.sharedState(type, false, 400, true);
            } catch (Throwable t) {
                shared = "its code could not be checked (" + t + ")";
            }
            if (shared != null && LOGGED.add(type.getName())) {
                LOGGER.info("structure processor {}: {} -> its starts placed one chunk at a time", type.getName(), shared);
            }
            return shared == null;
        }
    };

    static boolean processorSafe(StructureProcessor processor) {
        if (!STATELESS.get(processor.getClass())) {
            return false;
        }
        if (processor instanceof CappedProcessor) {
            // runs its delegate, which may be another mod's
            return processorSafe(((CappedProcessorAccessor) (Object) processor).ga2$delegate());
        }
        if (processor instanceof RuleProcessor rules) {
            // vanilla's rule processor asks its rules' tests and block entity modifiers, which may be another mod's
            for (ProcessorRule rule : ((RuleProcessorAccessor) (Object) rules).ga2$rules()) {
                ProcessorRuleAccessor parts = (ProcessorRuleAccessor) (Object) rule;
                if (!STATELESS.get(parts.ga2$inputPredicate().getClass()) || !STATELESS.get(parts.ga2$locPredicate().getClass())
                    || !STATELESS.get(parts.ga2$posPredicate().getClass()) || !STATELESS.get(parts.ga2$blockEntityModifier().getClass())) {
                    return false;
                }
            }
        }
        return true;
    }
}
