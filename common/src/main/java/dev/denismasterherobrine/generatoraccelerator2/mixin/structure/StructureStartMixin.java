package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureCensus;
import dev.denismasterherobrine.generatoraccelerator2.structure.PieceLocks;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * One chunk at a time places a given structure start. The start is shared by every chunk it overlaps.
 * Placing the start mutates its pieces (height fixes, chest and spawner flags, template bounding boxes).
 * A start whose pieces change nothing shared ({@link PieceLocks}) is placed without the lock.
 */
@Mixin(StructureStart.class)
public abstract class StructureStartMixin {
    /** {@link PieceLocks#lockFree} for this start: 0 not decided yet, 1 without the lock, 2 under it. */
    @Unique
    private volatile byte ga2$lockFree;

    @WrapMethod(method = "placeInChunk")
    private void ga2$onePlacementAtATime(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                         ChunkPos chunk, Operation<Void> original) {
        long t0 = FeatureCensus.structureStart();
        try {
            byte free = this.ga2$lockFree;
            if (free == 0) {
                StructureStart self = (StructureStart) (Object) this;
                free = PieceLocks.lockFree(self.getStructure(), self.getPieces()) ? (byte) 1 : (byte) 2;
                this.ga2$lockFree = free;
            }
            if (free == 1) {
                PieceLocks.FREE.increment();
                original.call(level, structures, generator, random, box, chunk);
            } else {
                PieceLocks.LOCKED.increment();
                synchronized (this) {
                    original.call(level, structures, generator, random, box, chunk);
                }
            }
        } finally {
            FeatureCensus.structureEnd(t0);
        }
    }
}
