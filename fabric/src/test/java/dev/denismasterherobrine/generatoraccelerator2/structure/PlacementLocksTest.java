package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import org.junit.jupiter.api.Test;

/** A start goes without the lock only when every piece is of the reviewed class itself. */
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
}
