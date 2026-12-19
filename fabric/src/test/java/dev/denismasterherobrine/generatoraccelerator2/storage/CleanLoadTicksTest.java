package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.util.Optional;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.junit.jupiter.api.Test;

/**
 * The scheduled ticks a full chunk is read with are written back as read, at any game time, until the chunk unpacks them or
 * gets another tick. {@link CleanLoads} leaves such a chunk unwritten and saves the others.
 */
public class CleanLoadTicksTest {
    private static final Function<String, Optional<Block>> PARSE = id -> BuiltInRegistries.BLOCK.getOptional(ResourceLocation.tryParse(id));
    private static final Function<Block, String> NAME = block -> BuiltInRegistries.BLOCK.getKey(block).toString();

    @Test
    void ticksAsReadAreSavedAsRead() {
        TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 1L); // boots the game (registries, mixins)
        ChunkPos pos = new ChunkPos(3, -2);
        LevelChunkTicks<Block> made = new LevelChunkTicks<>();
        // the hook answers once the tick list class is loaded and inspected
        assertTrue(CleanLoads.packedTicks(), "the tick rule is on");
        for (int i = 0; i < 6; i++) {
            made.schedule(new ScheduledTick<>(i % 2 == 0 ? Blocks.OAK_LEAVES : Blocks.WATER, new BlockPos(pos.getMinBlockX() + i, 60 + i, pos.getMinBlockZ() + 2 * i),
                1_000L + i, i));
        }
        ListTag saved = made.save(990L, NAME);
        assertEquals(6, saved.size());

        LevelChunkTicks<Block> read = LevelChunkTicks.load(saved, PARSE, pos);
        CleanLoads.Ticks ticks = (CleanLoads.Ticks) (Object) read;
        assertTrue(ticks.ga2$packedAsLoaded(), "as read");
        assertEquals(saved, read.save(990L, NAME), "saved at once");
        assertEquals(saved, read.save(123_456L, NAME), "saved much later: the same tags");
        assertTrue(ticks.ga2$packedAsLoaded(), "saving changes nothing");

        read.schedule(new ScheduledTick<>(Blocks.STONE, new BlockPos(pos.getMinBlockX(), 10, pos.getMinBlockZ()), 5_000L, 99L));
        assertFalse(ticks.ga2$packedAsLoaded(), "a tick scheduled since is new data");
        assertEquals(7, read.save(990L, NAME).size());

        LevelChunkTicks<Block> ticking = LevelChunkTicks.load(saved, PARSE, pos);
        ticking.unpack(990L);
        assertFalse(((CleanLoads.Ticks) (Object) ticking).ga2$packedAsLoaded(), "unpacked: the chunk ticks");
        assertNotEquals(saved, ticking.save(995L, NAME), "an unpacked tick's saved delay counts down");

        CompoundTag full = new CompoundTag();
        full.putString("Status", "minecraft:full");
        full.putBoolean("isLightOn", true);
        full.put("block_ticks", saved.copy());
        assertTrue(CleanLoads.candidate(full), "a full chunk with scheduled ticks can be a clean load");
        full.putString("Status", "minecraft:features");
        assertFalse(CleanLoads.candidate(full), "a chunk still generating is not");
    }
}
