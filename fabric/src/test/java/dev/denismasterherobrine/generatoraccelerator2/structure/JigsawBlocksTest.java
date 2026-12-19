package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import net.minecraft.core.BlockPos;
import net.minecraft.core.FrontAndTop;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@link JigsawBlocks} against vanilla's {@code filterBlocks}: the same list for every rotation and position, for templates with
 * one palette and with three (the settings pick one by the position), a new mutable list per call, and the same lists from
 * parallel callers.
 */
public class JigsawBlocksTest {
    /** As GA2 does when the mod loads: vanilla builds its rotation maps on first use, which parallel callers must not see half done. */
    @BeforeAll
    static void rotations() {
        StructureLocks.prewarm();
    }

    private static StructureTemplate template(int count) throws ReflectiveOperationException {
        StructureTemplate template = new StructureTemplate();
        Constructor<StructureTemplate.Palette> make = StructureTemplate.Palette.class.getDeclaredConstructor(List.class);
        make.setAccessible(true);
        Field palettes = StructureTemplate.class.getDeclaredField("palettes");
        palettes.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<StructureTemplate.Palette> list = (List<StructureTemplate.Palette>) palettes.get(template);
        FrontAndTop[] orientations = FrontAndTop.values();
        Random random = new Random(7);
        for (int p = 0; p < count; p++) {
            List<StructureTemplate.StructureBlockInfo> blocks = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                BlockPos pos = new BlockPos(random.nextInt(9), random.nextInt(9), random.nextInt(9));
                if (i % 3 == 0) {
                    blocks.add(new StructureTemplate.StructureBlockInfo(pos, Blocks.STONE.defaultBlockState(), null));
                    continue;
                }
                CompoundTag nbt = new CompoundTag();
                nbt.putString("name", "ga2:palette" + p + "_jigsaw" + i);
                blocks.add(new StructureTemplate.StructureBlockInfo(pos,
                    Blocks.JIGSAW.defaultBlockState().setValue(JigsawBlock.ORIENTATION, orientations[random.nextInt(orientations.length)]), nbt));
            }
            list.add(make.newInstance(blocks));
        }
        return template;
    }

    private static List<StructureTemplate.StructureBlockInfo> kept(StructureTemplate template, BlockPos pos, Rotation rotation) {
        return template.filterBlocks(pos, new StructurePlaceSettings().setRotation(rotation), Blocks.JIGSAW, true);
    }

    /** Vanilla's answer. Settings with a random of their own stay on vanilla's code, and this one picks the palette as vanilla's does. */
    private static List<StructureTemplate.StructureBlockInfo> vanilla(StructureTemplate template, BlockPos pos, Rotation rotation) {
        return template.filterBlocks(pos, new StructurePlaceSettings().setRotation(rotation).setRandom(RandomSource.create(Mth.getSeed(pos))), Blocks.JIGSAW, true);
    }

    @Test
    void sameListsAsVanilla() throws Exception {
        for (int palettes : new int[] { 1, 3 }) {
            StructureTemplate template = template(palettes);
            long made = JigsawBlocks.MADE.sum();
            long hits = JigsawBlocks.HITS.sum();
            Random random = new Random(palettes);
            for (int round = 0; round < 12; round++) {
                BlockPos pos = round == 0 ? BlockPos.ZERO : new BlockPos(random.nextInt(4000) - 2000, random.nextInt(200), random.nextInt(4000) - 2000);
                for (Rotation rotation : Rotation.values()) {
                    List<StructureTemplate.StructureBlockInfo> expected = vanilla(template, pos, rotation);
                    List<StructureTemplate.StructureBlockInfo> got = kept(template, pos, rotation);
                    assertEquals(expected, got, palettes + " palettes, " + rotation + " at " + pos);
                    // the caller's shuffle must not reach the kept list
                    Collections.shuffle(got, new Random(round));
                    List<StructureTemplate.StructureBlockInfo> again = kept(template, pos, rotation);
                    assertEquals(expected, again, "after a caller shuffled its copy");
                    assertNotSame(got, again, "a new list per call");
                }
            }
            assertEquals(made + (long) palettes * Rotation.values().length, JigsawBlocks.MADE.sum(), "one list made per palette and rotation");
            assertTrue(JigsawBlocks.HITS.sum() > hits, "no list handed out from the kept ones (hook not allowed?)");
        }
    }

    @Test
    void parallelCallersGetVanillasLists() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int round = 0; round < 20; round++) {
                StructureTemplate template = template(3);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<List<StructureTemplate.StructureBlockInfo>>> asked = new ArrayList<>();
                for (int t = 0; t < 64; t++) {
                    Rotation rotation = Rotation.values()[t & 3];
                    BlockPos pos = new BlockPos(t, 0, round);
                    asked.add(pool.submit(() -> {
                        start.await();
                        return kept(template, pos, rotation);
                    }));
                }
                start.countDown();
                for (int t = 0; t < asked.size(); t++) {
                    assertEquals(vanilla(template, new BlockPos(t, 0, round), Rotation.values()[t & 3]), asked.get(t).get());
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
