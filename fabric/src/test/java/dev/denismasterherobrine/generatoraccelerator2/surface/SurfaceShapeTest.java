package dev.denismasterherobrine.generatoraccelerator2.surface;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.blackgear.vanillabackport.common.level.worldgen.surface.SpatialNoiseThresholdConditionSource;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.SurfaceRules.RuleSource;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import org.junit.jupiter.api.Test;

/**
 * {@link SurfaceBuilder#program}: a rule asked as a new object each time (Citadel's and Vanilla Backport's merged rules) shares the
 * program of the first object that says the same, so it is not lowered and compiled again for every chunk.
 */
class SurfaceShapeTest {
    private static final RuleSource FLOOR = SurfaceRules.ifTrue(SurfaceRules.ON_FLOOR, SurfaceRules.state(Blocks.GRASS_BLOCK.defaultBlockState()));
    private static final RuleSource STONE = SurfaceRules.state(Blocks.STONE.defaultBlockState());

    @Test
    void aNewSequenceOfTheSameRulesSharesOneProgram() {
        RuleSource first = SurfaceRules.sequence(FLOOR, STONE);
        RuleSource again = SurfaceRules.sequence(FLOOR, STONE);
        assertNotSame(first, again);
        assertSame(SurfaceBuilder.program(first), SurfaceBuilder.program(again));
    }

    @Test
    void nestedSequencesShareTooAndAnotherOrderDoesNot() {
        // a merge of an already merged rule, made anew both times
        assertSame(SurfaceBuilder.program(SurfaceRules.sequence(SurfaceRules.sequence(FLOOR, STONE), STONE)),
            SurfaceBuilder.program(SurfaceRules.sequence(SurfaceRules.sequence(FLOOR, STONE), STONE)));
        assertNotSame(SurfaceBuilder.program(SurfaceRules.sequence(FLOOR, STONE)), SurfaceBuilder.program(SurfaceRules.sequence(STONE, FLOOR)));
    }

    @Test
    void equalRulesShareAndDifferentOnesDoNot() {
        assertSame(SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 4)), SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 4)));
        assertNotSame(SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 4)), SurfaceBuilder.program(modded(Biomes.FOREST, 0.25, 4)));
        assertNotSame(SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 4)), SurfaceBuilder.program(modded(Biomes.PLAINS, 0.5, 4)));
        assertNotSame(SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 4)), SurfaceBuilder.program(modded(Biomes.PLAINS, 0.25, 5)));
    }

    /** Every rule and condition a new object. The spatial noise condition has no {@code equals}. */
    private static RuleSource modded(ResourceKey<Biome> biome, double threshold, int y) {
        return SurfaceRules.sequence(SurfaceRules.ifTrue(SurfaceRules.isBiome(biome),
            SurfaceRules.ifTrue(new SpatialNoiseThresholdConditionSource(Noises.GRAVEL, threshold, 1.0), SurfaceRules.state(Blocks.SAND.defaultBlockState()))),
            SurfaceRules.ifTrue(SurfaceRules.not(SurfaceRules.yBlockCheck(VerticalAnchor.absolute(y), 0)), STONE));
    }

    /** Rules that can't be compared: no program per chunk is kept, and vanilla builds those chunks. */
    @Test
    void rulesThatCannotBeComparedDoNotPileUp() {
        SurfaceBuilder.forgetShapes();
        try {
            assertNotSame(SurfaceBuilder.program(SurfaceRules.ifTrue(new Changing(), STONE)), SurfaceBuilder.program(SurfaceRules.ifTrue(new Changing(), STONE)));
            SurfaceBuilder.forgetShapes();
            for (int i = 0; i < SurfaceBuilder.KNOWN_MAX; i++) {
                assertNotNull(SurfaceBuilder.chunkProgram(SurfaceRules.ifTrue(new Changing(), STONE)));
            }
            for (int i = 0; i < 100; i++) {
                assertNull(SurfaceBuilder.chunkProgram(SurfaceRules.ifTrue(new Changing(), STONE)));
            }
            // one that stays (another dimension's) gets its program when it is asked again
            RuleSource stays = SurfaceRules.ifTrue(new Changing(), STONE);
            assertNull(SurfaceBuilder.chunkProgram(stays));
            assertSame(SurfaceBuilder.chunkProgram(stays), SurfaceBuilder.chunkProgram(stays));
            assertNotNull(SurfaceBuilder.chunkProgram(stays));
        } finally {
            SurfaceBuilder.forgetShapes();
        }
    }

    /** Another mod's condition whose state can change. */
    private static final class Changing implements SurfaceRules.ConditionSource {
        private int asked;

        @Override
        public KeyDispatchDataCodec<? extends SurfaceRules.ConditionSource> codec() {
            throw new UnsupportedOperationException("test only");
        }

        @Override
        public SurfaceRules.Condition apply(SurfaceRules.Context context) {
            return () -> asked++ > 10;
        }
    }
}
