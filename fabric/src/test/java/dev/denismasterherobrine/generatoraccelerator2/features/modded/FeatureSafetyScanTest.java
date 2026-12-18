package dev.denismasterherobrine.generatoraccelerator2.features.modded;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.BitRandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import org.junit.jupiter.api.Test;

/**
 * {@link FeatureSafetyScan} on a feature's own fields: a feature is one object for every placement, so its fields written or
 * filled during a placement are shared (Blueprint's trees keep their log positions that way). Fields set in the constructor and
 * state that lives in each placement's own objects are not.
 */
class FeatureSafetyScanTest {
    /** Resets and fills its own position set per placement, as Blueprint's tree feature does. */
    static class PositionsFeature extends Feature<NoneFeatureConfiguration> {
        public Set<BlockPos> logs = new HashSet<>();

        PositionsFeature() {
            super(NoneFeatureConfiguration.CODEC);
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            this.logs = new HashSet<>();
            addLog(context.origin());
            return true;
        }

        void addLog(BlockPos pos) {
            logs.add(pos);
        }
    }

    /** Only fills the set it was made with: a change of the shared object's collection. */
    static final class FillsOwnSet extends Feature<NoneFeatureConfiguration> {
        private final Set<BlockPos> seen = new HashSet<>();

        FillsOwnSet() {
            super(NoneFeatureConfiguration.CODEC);
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return seen.add(context.origin());
        }
    }

    /** A subclass that writes nothing itself: its modded superclass's placement still shares the set. */
    static final class InheritsPositions extends PositionsFeature {}

    /** Config fixed in the constructor and a set made for each placement. */
    static final class PerPlacement extends Feature<NoneFeatureConfiguration> {
        private final int size;

        PerPlacement() {
            super(NoneFeatureConfiguration.CODEC);
            this.size = 3;
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            Set<BlockPos> logs = new HashSet<>();
            for (int i = 0; i < size; i++) {
                logs.add(context.origin().above(i));
            }
            return !logs.isEmpty();
        }
    }

    @Test
    void ownFieldsWrittenInPlacementsAreShared() {
        assertNotNull(FeatureSafetyScan.sharedState(PositionsFeature.class));
        assertNotNull(FeatureSafetyScan.sharedState(FillsOwnSet.class));
        assertNotNull(FeatureSafetyScan.sharedState(InheritsPositions.class));
    }

    @Test
    void constructorFieldsAndPerPlacementObjectsAreNot() {
        assertNull(FeatureSafetyScan.sharedState(PerPlacement.class));
    }

    /** Reads its set before it assigns a new one: the last placement's positions leak into the next. */
    static final class ReadsFirst extends Feature<NoneFeatureConfiguration> {
        public Set<BlockPos> logs = new HashSet<>();

        ReadsFirst() {
            super(NoneFeatureConfiguration.CODEC);
        }

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            boolean had = !logs.isEmpty();
            this.logs = new HashSet<>();
            logs.add(context.origin());
            return had;
        }
    }

    /**
     * {@link FeatureSafetyScan#perPlacementState}: only fields assigned anew at the start of every placement make a feature safe to
     * place on per-thread copies ({@link FeatureCopies}).
     */
    @Test
    void perPlacementFieldsAllowCopies() {
        assertTrue(FeatureSafetyScan.perPlacementState(PositionsFeature.class), "fields assigned first");
        assertTrue(FeatureSafetyScan.perPlacementState(InheritsPositions.class), "a modded superclass's placement");
        assertFalse(FeatureSafetyScan.perPlacementState(FillsOwnSet.class), "a set kept across placements");
        assertFalse(FeatureSafetyScan.perPlacementState(ReadsFirst.class), "a set read before it is assigned");
    }

    abstract static class RandomFeature extends Feature<NoneFeatureConfiguration> {
        RandomFeature() {
            super(NoneFeatureConfiguration.CODEC);
        }
    }

    /** Draws from a random source made with the feature. */
    static final class KeepsRandom extends RandomFeature {
        private final RandomSource rand = RandomSource.create();

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return rand.nextInt(10) == 0;
        }
    }

    /** Hands its random source to other code, which draws from it. */
    static final class HandsRandomOn extends RandomFeature {
        private final RandomSource rand = RandomSource.create(5L);

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return BlockPos.randomInCube(rand, 1, context.origin(), 3).iterator().hasNext();
        }
    }

    /** Draws from a random source of the class. */
    static final class StaticRandom extends RandomFeature {
        private static final RandomSource RANDOM = RandomSource.create();

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return RANDOM.nextBoolean();
        }
    }

    /** Draws from sources several threads may use. */
    @SuppressWarnings("deprecation")
    static final class ThreadSafeRandoms extends RandomFeature {
        private static final RandomSource RANDOM = RandomSource.createThreadSafe();
        private final RandomSource rand = RandomSource.createThreadSafe();

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return RANDOM.nextBoolean() && rand.nextBoolean();
        }
    }

    /** A mod's own source that keeps nothing: every draw goes to the thread's own random. */
    static final class ThreadRandom implements BitRandomSource {
        @Override
        public RandomSource fork() {
            return RandomSource.create();
        }

        @Override
        public PositionalRandomFactory forkPositional() {
            return RandomSource.create().forkPositional();
        }

        @Override
        public void setSeed(long seed) {}

        @Override
        public int next(int bits) {
            return ThreadLocalRandom.current().nextInt() >>> 32 - bits;
        }

        @Override
        public double nextGaussian() {
            return ThreadLocalRandom.current().nextGaussian();
        }
    }

    /** Draws from a mod's source without state, as BCLib's {@code MHelper.RANDOM_SOURCE}. */
    static final class StatelessRandom extends RandomFeature {
        private static final RandomSource RANDOM = new ThreadRandom();

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return RANDOM.nextBoolean();
        }
    }

    /** A mod's own source without fields that hands every draw to one shared source. */
    static final class Forwarding implements BitRandomSource {
        private static final RandomSource SHARED = RandomSource.create();

        @Override
        public RandomSource fork() {
            return SHARED.fork();
        }

        @Override
        public PositionalRandomFactory forkPositional() {
            return SHARED.forkPositional();
        }

        @Override
        public void setSeed(long seed) {}

        @Override
        public int next(int bits) {
            return SHARED.nextInt() >>> 32 - bits;
        }

        @Override
        public double nextGaussian() {
            return SHARED.nextGaussian();
        }
    }

    /** Draws from a source without fields of its own that is still shared. */
    static final class ForwardedRandom extends RandomFeature {
        private static final RandomSource RANDOM = new Forwarding();

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            return RANDOM.nextBoolean();
        }
    }

    /** Keeps the placement's own random source in a field while it places. */
    static final class AssignsRandom extends RandomFeature {
        private RandomSource rand;

        @Override
        public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
            this.rand = context.random();
            return draw();
        }

        private boolean draw() {
            return rand.nextBoolean();
        }
    }

    /** Two placements drawing from one source at once stop the game, or change each other's draws. */
    @Test
    void keptRandomsAreShared() {
        for (Class<?> type : new Class<?>[] { KeepsRandom.class, HandsRandomOn.class, StaticRandom.class, ForwardedRandom.class }) {
            String why = FeatureSafetyScan.sharedState(type);
            assertNotNull(why, type.getSimpleName());
            assertTrue(why.startsWith("draws from the shared random "), why);
            assertFalse(FeatureSafetyScan.perPlacementState(type), "a copy would hold the same source: " + type.getSimpleName());
        }
        assertNull(FeatureSafetyScan.sharedState(ThreadSafeRandoms.class), "thread-safe sources");
        assertNull(FeatureSafetyScan.sharedState(StatelessRandom.class), "a source without state");
    }

    /** The field is written in every placement, so the feature shares state, but a copy per thread has its own. */
    @Test
    void randomsAssignedInEveryPlacementAllowCopies() {
        assertNotNull(FeatureSafetyScan.sharedState(AssignsRandom.class));
        assertTrue(FeatureSafetyScan.perPlacementState(AssignsRandom.class));
    }

    @Test
    void copiesAreSeparateObjectsWithTheSameFields() {
        PositionsFeature feature = new PositionsFeature();
        Object copy = FeatureCopies.forThread(feature);
        assertNotNull(copy);
        assertNotSame(feature, copy);
        assertSame(PositionsFeature.class, copy.getClass());
        assertSame(feature.logs, ((PositionsFeature) copy).logs, "a copy starts with the object's fields");
        assertSame(copy, FeatureCopies.forThread(copy), "a copy is its own copy");
        assertSame(copy, FeatureCopies.forThread(feature), "one copy per thread");
    }
}
