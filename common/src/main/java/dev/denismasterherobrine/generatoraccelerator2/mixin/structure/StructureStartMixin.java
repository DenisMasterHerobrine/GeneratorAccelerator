package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureCensus;
import dev.denismasterherobrine.generatoraccelerator2.structure.StructurePlacementSafety;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * One chunk at a time places a given structure start. The start is shared by every chunk it overlaps.
 * Placing the start mutates its pieces (height fixes, chest and spawner flags, template bounding boxes).
 * A start whose pieces keep nothing between placements ({@link StructurePlacementSafety}) is instead placed piece by piece:
 * chunks place their own pieces of it at the same time, and each piece holds its own monitor while it is placed. Both
 * branches read one answer kept on the start, so a start is never held one way in one chunk and the other way in another.
 * Applied after other mods' mixins (priority), so the inspection of {@code placeInChunk} sees their changes.
 */
@Mixin(value = StructureStart.class, priority = 5000)
public abstract class StructureStartMixin implements StructurePlacementSafety.Cache {
    @Unique
    private volatile byte ga2$perPiece;

    @Override
    public byte ga2$perPiece() {
        return this.ga2$perPiece;
    }

    @Override
    public void ga2$setPerPiece(byte answer) {
        this.ga2$perPiece = answer;
    }

    @WrapMethod(method = "placeInChunk")
    private void ga2$onePlacementAtATime(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                         ChunkPos chunk, Operation<Void> original) {
        long t0 = FeatureCensus.structureStart();
        try {
            if (StructurePlacementSafety.isPerPieceSafe((StructureStart) (Object) this)) {
                original.call(level, structures, generator, random, box, chunk);
            } else {
                synchronized (this) {
                    original.call(level, structures, generator, random, box, chunk);
                }
            }
        } finally {
            FeatureCensus.structureEnd(t0);
        }
    }

    /** A piece of a start placed piece by piece: one chunk at a time places it. Uncontended under the area locks. */
    @WrapOperation(method = "placeInChunk", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/levelgen/structure/StructurePiece;postProcess("
        + "Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;"
        + "Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;"
        + "Lnet/minecraft/core/BlockPos;)V"), require = 1)
    private void ga2$onePieceAtATime(StructurePiece piece, WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random,
                                     BoundingBox box, ChunkPos chunk, BlockPos pos, Operation<Void> original) {
        if (StructurePlacementSafety.isPerPieceSafe((StructureStart) (Object) this)) {
            synchronized (piece) {
                original.call(piece, level, structures, generator, random, box, chunk, pos);
            }
        } else {
            // the start's monitor is held
            original.call(piece, level, structures, generator, random, box, chunk, pos);
        }
    }
}
