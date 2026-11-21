package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.datafixers.util.Either;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidStructure;
import net.minecraft.world.level.levelgen.structure.structures.EndCityPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.structures.NetherFortressPieces;
import net.minecraft.world.level.levelgen.structure.structures.StrongholdPieces;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockAgeProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.CappedProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorType;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.Test;

/** {@link StructurePlacementSafety}: which starts chunks may place piece by piece, and that the answer is kept on the start. */
class StructurePlacementSafetyTest {
    /** A structure that keeps vanilla's empty afterPlace, as jigsaw structures do. */
    static class PlainStructure extends Structure {
        PlainStructure() {
            super(new Structure.StructureSettings(HolderSet.<Biome>direct(), Map.of(), GenerationStep.Decoration.SURFACE_STRUCTURES, TerrainAdjustment.NONE));
        }

        @Override
        protected Optional<Structure.GenerationStub> findGenerationPoint(Structure.GenerationContext context) {
            return Optional.empty();
        }

        @Override
        public StructureType<?> type() {
            return StructureType.JIGSAW;
        }
    }

    /** Another mod's structure that looks at its pieces after each chunk's placement. */
    static class AfterPlaceStructure extends PlainStructure {
        @Override
        public void afterPlace(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                               PiecesContainer pieces) {}
    }

    static class InheritsAfterPlace extends AfterPlaceStructure {}

    /** Another mod's processor that counts its blocks in a static field: shared by every placement. */
    static class CountingProcessor extends StructureProcessor {
        static int processed;

        @Override
        public StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos offset, BlockPos pos, StructureTemplate.StructureBlockInfo original,
                                                                 StructureTemplate.StructureBlockInfo current, StructurePlaceSettings settings) {
            processed++;
            return current;
        }

        @Override
        protected StructureProcessorType<?> getType() {
            return StructureProcessorType.NOP;
        }
    }

    /** Another mod's processor that keeps nothing. */
    static class PlainModProcessor extends StructureProcessor {
        @Override
        public StructureTemplate.StructureBlockInfo processBlock(LevelReader level, BlockPos offset, BlockPos pos, StructureTemplate.StructureBlockInfo original,
                                                                 StructureTemplate.StructureBlockInfo current, StructurePlaceSettings settings) {
            return current;
        }

        @Override
        protected StructureProcessorType<?> getType() {
            return StructureProcessorType.NOP;
        }
    }

    /** Another mod's piece kind that changes itself while placed (a flag, as vanilla's chest corridors do). */
    static class ModPiece extends StructurePiece {
        private int placed;

        ModPiece() {
            super(StructurePieceType.JIGSAW, 0, new BoundingBox(0, 60, 0, 8, 70, 8));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pos) {
            placed++;
        }
    }

    /** Another mod's piece that computes its blocks and writes them in the chunk, as BWG's arches do. */
    static class PurePiece extends StructurePiece {
        private final BlockPos origin;
        private final Helper helper;

        PurePiece(BlockPos origin) {
            super(StructurePieceType.JIGSAW, 0, new BoundingBox(0, 60, 0, 8, 70, 8));
            this.origin = origin;
            this.helper = new Helper();
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("origin", origin.asLong());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pivot) {
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int i = 0; i < helper.count(origin); i++) {
                pos.set(origin.getX() + i, origin.getY(), origin.getZ());
                if (this.boundingBox.isInside(pos) && box.isInside(pos)) {
                    level.setBlock(pos, Blocks.STONE.defaultBlockState(), 2);
                }
            }
            BoundingBox local = new BoundingBox(0, 0, 0, 1, 1, 1);
            placeBlock(level, Blocks.DIRT.defaultBlockState(), local.minX(), local.minY(), local.minZ(), box);
        }
    }

    /** A modded helper the scan follows into. */
    static final class Helper {
        int count(BlockPos origin) {
            return Math.floorMod(origin.getX(), 7) + 1;
        }
    }

    static class MovingPiece extends PurePiece {
        MovingPiece() {
            super(BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pivot) {
            move(0, level.getHeight() > 0 ? 1 : 0, 0);
        }
    }

    static class GrowingBoxPiece extends PurePiece {
        GrowingBoxPiece() {
            super(BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pivot) {
            this.boundingBox.encapsulate(pivot);
        }
    }

    static class SetBoxPiece extends PurePiece {
        SetBoxPiece() {
            super(BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pivot) {
            this.boundingBox = box;
        }
    }

    static class StaticPiece extends PurePiece {
        static int last;

        StaticPiece() {
            super(BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
                                BlockPos pivot) {
            last = chunk.x;
        }
    }

    /** Another mod's jigsaw piece subclass. */
    static class ModJigsawPiece extends PoolElementStructurePiece {
        ModJigsawPiece(StructurePoolElement element) {
            super(null, element, new BlockPos(0, 64, 0), 0, Rotation.NONE, new BoundingBox(0, 60, 0, 8, 70, 8), LiquidSettings.IGNORE_WATERLOGGING);
        }
    }

    /** Another mod's pool element. */
    static class ModElement extends SinglePoolElement {
        ModElement() {
            super(Either.left(ResourceLocation.withDefaultNamespace("test")), processors(), StructureTemplatePool.Projection.RIGID, Optional.empty());
        }
    }

    private static Holder<StructureProcessorList> processors(StructureProcessor... processors) {
        return Holder.direct(new StructureProcessorList(List.of(processors)));
    }

    private static StructurePoolElement single(StructureProcessor... processors) {
        return StructurePoolElement.single("minecraft:test", processors(processors)).apply(StructureTemplatePool.Projection.RIGID);
    }

    private static StructurePoolElement legacy(StructureProcessor... processors) {
        return StructurePoolElement.legacy("minecraft:test", processors(processors)).apply(StructureTemplatePool.Projection.RIGID);
    }

    private static StructurePoolElement feature() {
        PlacedFeature placed = new PlacedFeature(Holder.direct(new ConfiguredFeature<>(Feature.NO_OP, NoneFeatureConfiguration.INSTANCE)), List.of());
        return StructurePoolElement.feature(Holder.direct(placed)).apply(StructureTemplatePool.Projection.RIGID);
    }

    private static StructurePoolElement list(StructurePoolElement... elements) {
        return StructurePoolElement.list(List.of(elements).stream().<java.util.function.Function<StructureTemplatePool.Projection, ? extends StructurePoolElement>>map(e -> p -> e).toList())
            .apply(StructureTemplatePool.Projection.RIGID);
    }

    private static PoolElementStructurePiece piece(StructurePoolElement element, int x) {
        return new PoolElementStructurePiece(null, element, new BlockPos(x, 64, 0), 0, Rotation.NONE, new BoundingBox(x, 60, 0, x + 8, 70, 8),
            LiquidSettings.IGNORE_WATERLOGGING);
    }

    private static StructureStart start(Structure structure, StructurePiece... pieces) {
        return new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(pieces)));
    }

    @Test
    void hookIsInspected() {
        assertTrue(HookTargets.inspected(HookTargets.STRUCTURE_PLACE_IN_CHUNK), "StructureStartMixin's placeInChunk was not inspected");
        assertTrue(HookTargets.allowed(HookTargets.STRUCTURE_PLACE_IN_CHUNK), "hook stood down: " + HookTargets.foreign(HookTargets.STRUCTURE_PLACE_IN_CHUNK));
        assertTrue(StructurePlacementSafety.perPieceEnabled());
    }

    @Test
    void afterPlaceOverridesAreFound() {
        assertFalse(StructurePlacementSafety.afterPlaceOverridden(JigsawStructure.class), "jigsaw structures keep vanilla's empty afterPlace");
        assertFalse(StructurePlacementSafety.afterPlaceOverridden(PlainStructure.class));
        assertTrue(StructurePlacementSafety.afterPlaceOverridden(DesertPyramidStructure.class), "desert pyramids place suspicious sand after the pieces");
        assertTrue(StructurePlacementSafety.afterPlaceOverridden(WoodlandMansionStructure.class));
        assertTrue(StructurePlacementSafety.afterPlaceOverridden(AfterPlaceStructure.class));
        assertTrue(StructurePlacementSafety.afterPlaceOverridden(InheritsAfterPlace.class), "an override in a superclass below Structure counts");
    }

    @Test
    void theAnswerIsKeptOnTheStart() {
        StructureStart jigsaw = start(new PlainStructure(), piece(single(BlockIgnoreProcessor.STRUCTURE_BLOCK), 0), piece(StructurePoolElement.empty()
            .apply(StructureTemplatePool.Projection.RIGID), 8));
        long perPiece = StructurePlacementSafety.STARTS_PER_PIECE.sum();
        assertEquals(StructurePlacementSafety.UNKNOWN, ((StructurePlacementSafety.Cache) (Object) jigsaw).ga2$perPiece());
        assertTrue(StructurePlacementSafety.isPerPieceSafe(jigsaw));
        assertTrue(StructurePlacementSafety.isPerPieceSafe(jigsaw));
        assertEquals(StructurePlacementSafety.PER_PIECE_SAFE, ((StructurePlacementSafety.Cache) (Object) jigsaw).ga2$perPiece());
        assertEquals(perPiece + 1, StructurePlacementSafety.STARTS_PER_PIECE.sum(), "decided and counted once");

        StructureStart modded = start(new PlainStructure(), piece(single(), 0), new ModPiece());
        long serialized = StructurePlacementSafety.STARTS_SERIALIZED.sum();
        assertFalse(StructurePlacementSafety.isPerPieceSafe(modded));
        assertFalse(StructurePlacementSafety.isPerPieceSafe(modded));
        assertEquals(StructurePlacementSafety.SERIALIZED, ((StructurePlacementSafety.Cache) (Object) modded).ga2$perPiece());
        assertEquals(serialized + 1, StructurePlacementSafety.STARTS_SERIALIZED.sum());
    }

    @Test
    void processorsMustKeepNothing() {
        assertTrue(StructurePlacementSafety.elementSafe(single(BlockIgnoreProcessor.STRUCTURE_BLOCK, new BlockAgeProcessor(0.5F))), "vanilla's processors");
        assertTrue(StructurePlacementSafety.elementSafe(single(new PlainModProcessor())), "another mod's processor without state");
        assertFalse(StructurePlacementSafety.elementSafe(single(new CountingProcessor())), "a static field written by every placement");
        assertFalse(StructurePlacementSafety.elementSafe(legacy(new CountingProcessor())));
        assertTrue(StructurePlacementSafety.elementSafe(single(new CappedProcessor(new BlockAgeProcessor(0.5F), ConstantInt.of(2)))));
        assertFalse(StructurePlacementSafety.elementSafe(single(new CappedProcessor(new CountingProcessor(), ConstantInt.of(2)))),
            "a vanilla capped processor runs the modded one inside");
    }

    @Test
    void listsAndFeaturesAreLookedInto() {
        assertTrue(StructurePlacementSafety.elementSafe(feature()));
        assertTrue(StructurePlacementSafety.elementSafe(list(single(), legacy(BlockIgnoreProcessor.STRUCTURE_BLOCK))));
        assertFalse(StructurePlacementSafety.elementSafe(list(single(), single(new CountingProcessor()))), "one unsafe element in the list");
        assertFalse(StructurePlacementSafety.elementSafe(list(list(single(new CountingProcessor())))), "nested");
        assertFalse(StructurePlacementSafety.elementSafe(new ModElement()), "another mod's element kind");
    }

    @Test
    void everythingElseKeepsTheStartsMonitor() {
        StructurePoolElement safe = single();
        assertTrue(StructurePlacementSafety.startSafe(start(new PlainStructure(), piece(safe, 0))));
        assertFalse(StructurePlacementSafety.startSafe(start(new AfterPlaceStructure(), piece(safe, 0))), "afterPlace overridden");
        assertFalse(StructurePlacementSafety.startSafe(start(new PlainStructure(), piece(safe, 0), new ModPiece())), "another piece kind");
        assertFalse(StructurePlacementSafety.startSafe(start(new PlainStructure(), new ModJigsawPiece(safe))), "a jigsaw piece subclass");
        assertFalse(StructurePlacementSafety.startSafe(start(new PlainStructure(), piece(single(new CountingProcessor()), 0))), "a stateful processor");
        assertFalse(StructurePlacementSafety.startSafe(start(new PlainStructure())), "no pieces: not valid");
    }

    /** Another mod's stronghold corridor: a subclass of a vanilla piece kind that passed, which may change anything. */
    static class ModStraight extends StrongholdPieces.Straight {
        ModStraight() {
            super(0, RandomSource.create(1), new BoundingBox(0, 10, 0, 4, 14, 6), Direction.NORTH);
        }
    }

    @Test
    void vanillasCheckedPieceKindsArePlacedPieceByPiece() {
        RandomSource random = RandomSource.create(42);
        BoundingBox box = new BoundingBox(0, 10, 0, 4, 14, 6);
        StructureStart stronghold = start(new PlainStructure(), new StrongholdPieces.Straight(0, random, box, Direction.NORTH),
            new StrongholdPieces.FillerCorridor(0, box, Direction.EAST));
        assertTrue(StructurePlacementSafety.startSafe(stronghold), "stronghold pieces");
        assertTrue(StructurePlacementSafety.startSafe(start(new PlainStructure(), new NetherFortressPieces.BridgeStraight(0, random, box, Direction.SOUTH))),
            "fortress pieces");
        assertTrue(StructurePlacementSafety.startSafe(start(new PlainStructure(), new MineshaftPieces.MineShaftRoom(0, random, 0, 0, MineshaftStructure.Type.NORMAL))),
            "mineshaft pieces");
        assertTrue(StructurePlacementSafety.startSafe(start(new PlainStructure(), new StrongholdPieces.Straight(0, random, box, Direction.NORTH), piece(single(), 16))),
            "mixed with safe jigsaw pieces");
        assertTrue(StructurePlacementSafety.isPerPieceSafe(stronghold), "and decided so on the start");
    }

    @Test
    void uncheckedOrSubclassedPieceKindsKeepTheStartsMonitor() {
        assertFalse(StructurePlacementSafety.startSafe(start(new PlainStructure(), new ModStraight())), "another mod's subclass of a passed kind");
        StructureStart withSubclass = start(new PlainStructure(), new StrongholdPieces.FillerCorridor(0, new BoundingBox(0, 10, 0, 4, 14, 6), Direction.EAST),
            new ModStraight());
        assertFalse(StructurePlacementSafety.isPerPieceSafe(withSubclass), "one subclass serializes the whole start");
        // end city pieces assign their bounding box on every placement (TemplateStructurePiece.postProcess)
        assertFalse(StructurePlacementSafety.VANILLA_PIECES.contains(EndCityPieces.EndCityPiece.class));
        assertFalse(StructurePlacementSafety.VANILLA_PIECES.contains(TemplateStructurePiece.class));
        assertFalse(StructurePlacementSafety.VANILLA_PIECES.contains(PoolElementStructurePiece.class), "jigsaw pieces are checked by their elements");
        assertEquals(32, StructurePlacementSafety.VANILLA_PIECES.size(), "4 mineshaft, 15 fortress and 13 stronghold kinds");
    }

    @Test
    void moddedPiecesThatChangeNothingSharedArePlacedPieceByPiece() {
        assertEquals(null, StructurePlacementSafety.moddedPieceState(PurePiece.class));
        assertTrue(StructurePlacementSafety.startSafe(start(new PlainStructure(), new PurePiece(BlockPos.ZERO), piece(single(), 8))));
        assertFalse(StructurePlacementSafety.startSafe(start(new AfterPlaceStructure(), new PurePiece(BlockPos.ZERO))), "afterPlace overridden");
        // the reasons name fields and methods in the runtime's names, so only their presence is checked
        assertFalse(StructurePlacementSafety.moddedPieceSafe(ModPiece.class), "writes its own field");
        assertFalse(StructurePlacementSafety.moddedPieceSafe(MovingPiece.class), "moves itself");
        assertFalse(StructurePlacementSafety.moddedPieceSafe(GrowingBoxPiece.class), "grows its box in place");
        assertFalse(StructurePlacementSafety.moddedPieceSafe(SetBoxPiece.class), "replaces StructurePiece's box");
        assertFalse(StructurePlacementSafety.moddedPieceSafe(StaticPiece.class), "writes a static field");
        assertTrue(StructurePlacementSafety.moddedPieceState(ModStraight.class).contains("vanilla piece class"), "vanilla's code is not read");
        assertFalse(StructurePlacementSafety.moddedPieceSafe(PoolElementStructurePiece.class));
    }
}
