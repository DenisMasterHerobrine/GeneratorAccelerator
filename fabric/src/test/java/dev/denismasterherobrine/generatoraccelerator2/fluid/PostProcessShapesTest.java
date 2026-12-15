package dev.denismasterherobrine.generatoraccelerator2.fluid;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.testutil.VanillaTags;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;

/**
 * Every block the post-processing skip calls static ({@link PostProcessShapes#isStatic}) keeps its state through vanilla's shape
 * update, whatever its neighbours are. The blocks of the registry are tried on random neighbourhoods. Some blocks that are not
 * static do change there, so the neighbourhoods reach the shape updates.
 */
class PostProcessShapesTest {
    private static final BlockPos CENTRE = new BlockPos(8, 64, 8);

    @Test
    void staticBlocksKeepTheirState() throws ReflectiveOperationException {
        VanillaTags.bind();
        List<BlockState> all = new ArrayList<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            all.addAll(block.getStateDefinition().getPossibleStates());
        }
        Random random = new Random(11);
        StillWaterTest.StubLevel level = StillWaterTest.StubLevel.create();
        int staticBlocks = 0;
        int otherBlocks = 0;
        int changedByNeighbours = 0;
        for (Block block : BuiltInRegistries.BLOCK) {
            boolean isStatic = PostProcessShapes.isStatic(block);
            if (isStatic) {
                staticBlocks++;
            } else {
                otherBlocks++;
            }
            List<BlockState> states = block.getStateDefinition().getPossibleStates();
            for (int trial = 0; trial < 12; trial++) {
                BlockState state = states.get(random.nextInt(states.size()));
                level.blocks.clear();
                for (Direction d : Direction.values()) {
                    // often the same block next to it, which is what connects fences, walls and stairs
                    level.blocks.put(CENTRE.relative(d), random.nextInt(3) == 0 ? state : all.get(random.nextInt(all.size())));
                }
                level.blocks.put(CENTRE, state);
                if (isStatic) {
                    assertSame(state, Block.updateFromNeighbourShapes(state, level, CENTRE), block + " is static but its shape update changed " + state);
                    continue;
                }
                try {
                    if (Block.updateFromNeighbourShapes(state, level, CENTRE) != state) {
                        changedByNeighbours++;
                    }
                } catch (RuntimeException e) {
                    // an update that asks for what the stub level lacks (tick lists, entities)
                }
            }
        }
        assertTrue(PostProcessShapes.isStatic(Blocks.STONE));
        assertTrue(PostProcessShapes.isStatic(Blocks.DEEPSLATE_DIAMOND_ORE));
        assertFalse(PostProcessShapes.isStatic(Blocks.MAGMA_BLOCK), "magma schedules a tick when water lies on it");
        assertFalse(PostProcessShapes.isStatic(Blocks.BROWN_MUSHROOM), "a mushroom breaks without support");
        assertFalse(PostProcessShapes.isStatic(Blocks.OAK_FENCE));
        assertTrue(staticBlocks > 200, staticBlocks + " static blocks");
        assertTrue(otherBlocks > 200, otherBlocks + " other blocks");
        assertTrue(changedByNeighbours > 500, "shape updates that changed a state: " + changedByNeighbours);
    }

    @Test
    void hooksStayOnWithoutOtherMods() throws ClassNotFoundException {
        // the hooked classes. Loading them applies GA2's mixins, and the plugin inspects them
        for (String name : new String[] { "net.minecraft.world.level.chunk.LevelChunk", "net.minecraft.world.level.Level", "net.minecraft.world.level.block.Block",
            "net.minecraft.world.level.material.LavaFluid", "net.minecraft.world.level.material.WaterFluid" }) {
            Class.forName(name);
        }
        for (String key : new String[] { HookTargets.FLUID_POST_PROCESS, HookTargets.POST_PROCESS_SHAPES, HookTargets.POST_PROCESS_WRITES }) {
            assertTrue(HookTargets.allowed(key), key + " stood down: " + HookTargets.foreign(key));
        }
    }
}
