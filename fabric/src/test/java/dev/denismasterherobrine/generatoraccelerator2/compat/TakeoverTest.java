package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.byepregen.ByePregenMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.yungscavebiomes.YungsCaveBiomesMixins;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which mixins the takeover cancels, with {@code takeOver} on and off. Mixin names from ByePregen 1.1.3.4 and 1.4.1.0. */
class TakeoverTest {
    private static final String BP = ByePregenMixins.PACKAGE;

    @Test
    void byePregensArenaGoesEvenWithTakeOverOff() {
        for (String mixin : List.of("arena.ChunkAccessArenaMixin", "arena.ChunkSerializerArenaReadMixin", "arena.NoiseBasedChunkGeneratorArenaMixin",
            "arena.compat.voxy.VoxyWorldConversionFactoryMixin", "dfc.DensityNoiseChunkMixin", "worldgen.biome.NoiseBasedChunkGeneratorBiomeColumnMixin")) {
            assertTrue(Takeover.cancels(BP + mixin, true), mixin);
            assertTrue(Takeover.cancels(BP + mixin, false), mixin);
        }
    }

    @Test
    void byePregensOtherOverlapsFollowTheSwitch() {
        for (String mixin : List.of("climate.ClimateParameterListSearchMixin", "surface.SurfaceSystemRuleCompilerMixin", "feature.disk.DiskFeatureMixin",
            "chunkio.ChunkMapGcFreeSaveMixin", "postprocess.LevelChunkPostProcessMixin", "palette.PalettedContainerNoLithiumMixin",
            "palette.PalettedContainerThreadingDetectorMixin", "worldgen.feature.LeavesBlockWorldgenTickMixin")) {
            assertTrue(Takeover.cancels(BP + mixin, true), mixin);
            assertFalse(Takeover.cancels(BP + mixin, false), mixin);
        }
    }

    @Test
    void byePregensOwnPartsStay() {
        for (String mixin : List.of("accessor.arena.LevelChunkSectionAccessor", "palette.PalettedContainerRawIdMixin", "palette.HashMapPaletteMixin",
            "yalight.LevelLightEngineYAMixin", "server.fasttick.ServerChunkCacheTickIterationMixin", "server.chunk.ServerChunkCacheReadyChunkMixin",
            "server.tick.compat.sable.SableNaturalSpawnerMixin", "worldgen.feature.ChunkStatusTasksDebugDisableFeaturesMixin")) {
            assertFalse(Takeover.cancels(BP + mixin, true), mixin);
        }
    }

    /** GA2 asks willCancel before it sets its own step up, and the mod's handler goes only after that (FrostedCaves). */
    @Test
    void frostedCavesWaitsForGa2sOwnStep() {
        assertTrue(Takeover.willCancel(YungsCaveBiomesMixins.AQUIFER));
        assertFalse(Takeover.cancels(YungsCaveBiomesMixins.AQUIFER, true));
    }

    @Test
    void otherModsStayWithTakeOverOff() {
        assertTrue(Takeover.cancels("io.github.steveplays28.noisium.mixin.NoiseChunkGeneratorMixin", true));
        assertFalse(Takeover.cancels("io.github.steveplays28.noisium.mixin.NoiseChunkGeneratorMixin", false));
    }
}
