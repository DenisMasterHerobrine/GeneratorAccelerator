package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidPiece;
import org.junit.jupiter.api.Test;

/** {@link PieceLocks}: only pieces that change nothing shared are placed without the start's lock. */
public class PieceLocksTest {
    /** A piece that computes its blocks and writes them, as BWG's arches do. */
    static class PurePiece extends StructurePiece {
        private final BlockPos origin;
        private final Helper helper;

        PurePiece(BoundingBox box, BlockPos origin) {
            super(null, 0, box);
            this.origin = origin;
            this.helper = new Helper();
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putLong("origin", origin.asLong());
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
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

    static class OwnFieldPiece extends PurePiece {
        private int placed;

        OwnFieldPiece(BoundingBox box) {
            super(box, BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
            placed++;
        }
    }

    static class MovingPiece extends PurePiece {
        MovingPiece(BoundingBox box) {
            super(box, BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
            move(0, level.getHeight() > 0 ? 1 : 0, 0);
        }
    }

    static class BoxPiece extends PurePiece {
        BoxPiece(BoundingBox box) {
            super(box, BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
            this.boundingBox.encapsulate(pivot);
        }
    }

    static class SetBoxPiece extends PurePiece {
        SetBoxPiece(BoundingBox box) {
            super(box, BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
            this.boundingBox = box;
        }
    }

    static class StaticPiece extends PurePiece {
        static int last;

        StaticPiece(BoundingBox box) {
            super(box, BlockPos.ZERO);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, BlockPos pivot) {
            last = chunk.x;
        }
    }

    /** A modded piece on a vanilla piece class: vanilla's code is not read, so it keeps the lock. */
    static class VanillaBasedPiece extends DesertPyramidPiece {
        VanillaBasedPiece(RandomSource random) {
            super(random, 0, 0);
        }
    }

    @Test
    void onlyPiecesThatChangeNothingSharedGoWithoutTheLock() {
        assertNull(PieceLocks.pieceState(PurePiece.class));
        assertNotNull(PieceLocks.pieceState(OwnFieldPiece.class), "writes its own field");
        assertNotNull(PieceLocks.pieceState(MovingPiece.class), "moves itself");
        assertNotNull(PieceLocks.pieceState(BoxPiece.class), "grows its box in place");
        assertNotNull(PieceLocks.pieceState(SetBoxPiece.class), "replaces StructurePiece's box");
        assertNotNull(PieceLocks.pieceState(StaticPiece.class), "writes a static field");
        assertNotNull(PieceLocks.pieceState(VanillaBasedPiece.class), "a vanilla piece class");
        assertNotNull(PieceLocks.pieceState(DesertPyramidPiece.class), "vanilla's own piece");
    }

    abstract static class PlainStructure extends Structure {
        PlainStructure() {
            super(null);
        }
    }

    abstract static class AfterPlaceStructure extends Structure {
        AfterPlaceStructure() {
            super(null);
        }

        @Override
        public void afterPlace(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                               ChunkPos chunk, PiecesContainer pieces) {
        }
    }

    abstract static class BelowAfterPlace extends AfterPlaceStructure {
    }

    @Test
    void structuresThatChangeTheStartAfterPlacingKeepTheLock() {
        assertFalse(PieceLocks.overridesAfterPlace(PlainStructure.class));
        assertTrue(PieceLocks.overridesAfterPlace(AfterPlaceStructure.class));
        assertTrue(PieceLocks.overridesAfterPlace(BelowAfterPlace.class));
    }
}
