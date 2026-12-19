package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.denismasterherobrine.generatoraccelerator2.features.FeatureCensus;
import dev.denismasterherobrine.generatoraccelerator2.scheduling.FarReads;
import dev.denismasterherobrine.generatoraccelerator2.structure.PlacementLocks;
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
 * Starts whose pieces were reviewed to change nothing go without the lock ({@link PlacementLocks}).
 */
@Mixin(StructureStart.class)
public abstract class StructureStartMixin implements PlacementLocks.Verdict {
    /** {@link PlacementLocks#verdict}'s answer for this start, once it is decided. */
    @Unique
    private byte ga2$placement;

    @Override
    public byte ga2$placementVerdict() {
        byte verdict = this.ga2$placement;
        if (verdict == PlacementLocks.UNDECIDED) {
            verdict = PlacementLocks.verdict((StructureStart) (Object) this);
            this.ga2$placement = verdict;
        }
        return verdict;
    }

    @WrapMethod(method = "placeInChunk")
    private void ga2$onePlacementAtATime(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                         ChunkPos chunk, Operation<Void> original) {
        long t0 = FeatureCensus.structureStart();
        try {
            byte verdict = this.ga2$placementVerdict();
            if (verdict == PlacementLocks.LOCK_FREE) {
                PlacementLocks.JIGSAW_UNLOCKED.increment();
                original.call(level, structures, generator, random, box, chunk);
            } else if (verdict == PlacementLocks.SMALL_PIECES && FarReads.underAreaLocks()) {
                // no other decoration running now is near enough to place one of the same pieces
                PlacementLocks.SMALL_UNLOCKED.increment();
                original.call(level, structures, generator, random, box, chunk);
            } else if (PlacementLocks.needed((StructureStart) (Object) this)) {
                PlacementLocks.LOCKED.increment();
                synchronized (this) {
                    FarReads.lockHeld(1);
                    try {
                        original.call(level, structures, generator, random, box, chunk);
                    } finally {
                        FarReads.lockHeld(-1);
                    }
                }
            } else {
                PlacementLocks.UNLOCKED.increment();
                original.call(level, structures, generator, random, box, chunk);
            }
        } finally {
            FeatureCensus.structureEnd(t0);
        }
    }
}
