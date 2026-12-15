package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftPieces;
import net.minecraft.world.level.levelgen.structure.structures.MineshaftStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * A start goes without the lock only when every piece is of the reviewed class itself. Of vanilla's own, only the jigsaw
 * structure with vanilla's pieces and pool elements does, and a mineshaft of small pieces under the area locks
 * ({@link PlacementLocks#verdict}).
 */
class PlacementLocksTest {
    private static class Reviewed extends StructurePiece {
        Reviewed() {
            super(StructurePieceType.IGLOO, 0, new BoundingBox(BlockPos.ZERO));
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {}

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pos) {}
    }

    /** A subclass may place its piece differently. */
    private static final class Other extends Reviewed {}

    @Test
    void everyPieceCounts() {
        String name = Reviewed.class.getName();
        assertTrue(PlacementLocks.only(List.of(new Reviewed(), new Reviewed()), name));
        assertFalse(PlacementLocks.only(List.of(new Reviewed(), new Other()), name));
        assertFalse(PlacementLocks.only(List.of(new Other(), new Reviewed()), name));
        assertFalse(PlacementLocks.only(List.of(new Reviewed(), new Other(), new Reviewed()), name));
    }

    /** Another mod's pool element: vanilla's single element with code of its own. */
    private static final class OtherElement extends SinglePoolElement {
        private OtherElement() {
            super(null, null, null, null);
        }
    }

    @Test
    void onlyPlainJigsawStartsGoWithoutTheLock() throws Exception {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        Structure jigsaw = (Structure) unsafe().allocateInstance(JigsawStructure.class);
        Structure mineshaft = (Structure) unsafe().allocateInstance(MineshaftStructure.class);
        StructureTemplatePool.Projection rigid = StructureTemplatePool.Projection.RIGID;
        StructurePoolElement single = StructurePoolElement.single("minecraft:village/plains/houses/plains_small_house_1").apply(rigid);
        StructurePoolElement legacy = StructurePoolElement.legacy("minecraft:village/plains/town_centers/plains_fountain_01").apply(rigid);
        StructurePoolElement empty = StructurePoolElement.empty().apply(rigid);
        StructurePoolElement list = StructurePoolElement.list(List.of(StructurePoolElement.single("minecraft:pillager_outpost/watchtower"),
            StructurePoolElement.empty())).apply(rigid);
        StructurePoolElement other = (StructurePoolElement) unsafe().allocateInstance(OtherElement.class);

        StructureStart plain = start(jigsaw, single, legacy, empty, list);
        assertEquals(PlacementLocks.LOCK_FREE, PlacementLocks.verdict(plain), "vanilla's jigsaw structure, pieces and elements: " + PlacementLocks.stats());
        assertFalse(PlacementLocks.locked(plain));
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(start(mineshaft, single)), "another structure class");
        assertTrue(PlacementLocks.locked(start(mineshaft, single)));
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(start(jigsaw, single, other)), "a pool element of another class");
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(start(jigsaw)), "no piece");
        StructurePoolElement mixed = (StructurePoolElement) unsafe().allocateInstance(list.getClass());
        Field members = null;
        for (Field f : list.getClass().getDeclaredFields()) {
            if (f.getType() == List.class) {
                members = f;
            }
        }
        members.setAccessible(true);
        members.set(mixed, List.of(single, other));
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(start(jigsaw, mixed)), "a list element with a member of another class");
    }

    /** A mineshaft needs no lock under the area locks while every piece is one of vanilla's and too small for two chunks 3 apart. */
    @Test
    void mineshaftsOfSmallPieces() throws Exception {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L);
        Structure mineshaft = (Structure) unsafe().allocateInstance(MineshaftStructure.class);
        Structure jigsaw = (Structure) unsafe().allocateInstance(JigsawStructure.class);
        MineshaftStructure.Type type = MineshaftStructure.Type.NORMAL;
        StructurePiece corridor = new MineshaftPieces.MineShaftCorridor(0, RandomSource.create(1L), new BoundingBox(0, 10, 0, 2, 12, 19), Direction.SOUTH, type);
        StructurePiece crossing = new MineshaftPieces.MineShaftCrossing(0, new BoundingBox(40, 10, 0, 44, 12, 4), Direction.SOUTH, type);
        StructurePiece stairs = new MineshaftPieces.MineShaftStairs(0, new BoundingBox(60, 5, 0, 62, 12, 8), Direction.SOUTH, type);
        StructureStart small = new StructureStart(mineshaft, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(corridor, crossing, stairs)));
        assertEquals(PlacementLocks.SMALL_PIECES, PlacementLocks.verdict(small), "pieces of at most 33 blocks: " + PlacementLocks.stats());
        assertFalse(PlacementLocks.locked(small), "no lock for a decoration under the area locks");

        // 34 blocks along z: a chunk and the one 3 further can both hold blocks of it
        StructurePiece longCorridor = new MineshaftPieces.MineShaftCorridor(0, RandomSource.create(1L), new BoundingBox(0, 10, 0, 2, 12, 33), Direction.SOUTH, type);
        assertEquals(34, longCorridor.getBoundingBox().getZSpan());
        StructureStart withLong = new StructureStart(mineshaft, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(corridor, longCorridor)));
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(withLong), "a piece two decorations 3 chunks apart could both place");
        assertTrue(PlacementLocks.locked(withLong));
        StructurePiece widest = new MineshaftPieces.MineShaftCorridor(0, RandomSource.create(1L), new BoundingBox(0, 10, 0, 2, 12, 32), Direction.SOUTH, type);
        assertEquals(PlacementLocks.SMALL_PIECES, PlacementLocks.verdict(new StructureStart(mineshaft, new ChunkPos(0, 0), 0,
            new PiecesContainer(List.of(widest)))), "33 blocks");

        // a mineshaft piece in another structure's start, and another structure's piece in a mineshaft
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(new StructureStart(jigsaw, new ChunkPos(0, 0), 0, new PiecesContainer(List.of(corridor)))));
        assertEquals(PlacementLocks.LOCK, PlacementLocks.verdict(new StructureStart(mineshaft, new ChunkPos(0, 0), 0,
            new PiecesContainer(List.of(corridor, new Reviewed())))));
    }

    private static StructureStart start(Structure structure, StructurePoolElement... elements) {
        List<StructurePiece> pieces = new ArrayList<>();
        for (int i = 0; i < elements.length; i++) {
            pieces.add(new PoolElementStructurePiece(null, elements[i], new BlockPos(16 * i, 64, 0), 0, Rotation.NONE,
                new BoundingBox(16 * i, 64, 0, 16 * i + 15, 80, 15), LiquidSettings.APPLY_WATERLOGGING));
        }
        return new StructureStart(structure, new ChunkPos(0, 0), 0, new PiecesContainer(pieces));
    }

    private static Unsafe unsafe() throws ReflectiveOperationException {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (Unsafe) theUnsafe.get(null);
    }
}
