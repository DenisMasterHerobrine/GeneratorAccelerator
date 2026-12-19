package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;
import org.junit.jupiter.api.Test;

/**
 * {@link FastCount} hands {@code PalettedContainer.count}'s consumer the totals vanilla's map hands it, for containers of every
 * palette kind, and a section built on such a container gets vanilla's four block counts.
 */
public class FastCountTest {
    @Test
    void tableCountsWhatTheMapCounts() {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        assertTrue(FastCount.on(), FastCount.stats());
        List<BlockState> all = new ArrayList<>();
        for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
            all.add(state);
        }
        Random random = new Random(7);
        long counted = FastCount.COUNTED.sum();
        int tables = 0;
        // 1 value, the linear palette (4 bits), the hash palette (5 to 8 bits) and the registry's ids (past 256 values)
        for (int distinct : new int[] {1, 2, 3, 16, 17, 31, 64, 200, 256, 257, 900}) {
            for (int round = 0; round < 3; round++) {
                PalettedContainer<BlockState> states = new PalettedContainer<>(Blocks.AIR.defaultBlockState(),
                    Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY));
                List<BlockState> pick = new ArrayList<>();
                for (int i = 0; i < distinct; i++) {
                    pick.add(all.get(random.nextInt(all.size())));
                }
                // a section mostly of one value, as terrain is, or evenly mixed
                boolean runs = round == 0;
                for (int i = 0; i < 4096; i++) {
                    BlockState state = runs && random.nextInt(8) != 0 ? pick.get(0) : pick.get(random.nextInt(distinct));
                    states.set(i & 15, i >> 8, (i >> 4) & 15, state);
                }
                FastCount.ENABLED = false;
                Map<BlockState, Integer> map = new HashMap<>();
                LevelChunkSection vanilla;
                try {
                    states.count((state, n) -> map.merge(state, n, Integer::sum));
                    vanilla = new LevelChunkSection(states.copy(), null);
                } finally {
                    FastCount.ENABLED = true;
                }
                Map<BlockState, Integer> table = new HashMap<>();
                long before = FastCount.COUNTED.sum();
                states.count((state, n) -> table.merge(state, n, Integer::sum));
                if (FastCount.COUNTED.sum() > before) {
                    tables++;
                }
                assertEquals(map, table, distinct + " values");
                LevelChunkSection fast = new LevelChunkSection(states.copy(), null);
                assertEquals(vanilla.nonEmptyBlockCount, fast.nonEmptyBlockCount, "blocks that are not air, " + distinct + " values");
                assertEquals(vanilla.fluidCount, fast.fluidCount, "fluids, " + distinct + " values");
                assertEquals(vanilla.tickingBlockCount, fast.tickingBlockCount, "ticking blocks, " + distinct + " values");
                assertEquals(vanilla.tickingFluidCount, fast.tickingFluidCount, "ticking fluids, " + distinct + " values");
            }
        }
        assertTrue(tables >= 15, "containers with their own palette were counted through the table: " + tables);
        System.out.println("FastCountTest: " + tables + " containers through the table; " + FastCount.stats() + " (" + (FastCount.COUNTED.sum() - counted) + " here)");
    }
}
