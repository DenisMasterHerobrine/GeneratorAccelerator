package dev.denismasterherobrine.generatoraccelerator2.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import it.unimi.dsi.fastutil.shorts.ShortArrayList;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Random;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import org.junit.jupiter.api.Test;

/** {@link PostProcessingTags} gives vanilla's tags and bytes for lists of every shape. */
public class PostProcessingTagsTest {
    @Test
    void sameTagsAsVanilla() throws IOException {
        Random random = new Random(23);
        for (int round = 0; round < 200; round++) {
            ShortList[] lists = new ShortList[24];
            for (int i = 0; i < lists.length; i++) {
                int kind = random.nextInt(4);
                if (kind == 0) {
                    continue;
                }
                ShortArrayList list = new ShortArrayList();
                int n = kind == 1 ? 0 : random.nextInt(kind == 2 ? 8 : 700);
                for (int k = 0; k < n; k++) {
                    // packed positions, and now and then any short (the tags kept for positions must not change others)
                    list.add((short) (random.nextInt(16) == 0 ? random.nextInt(65536) - 32768 : random.nextInt(4096)));
                }
                lists[i] = list;
            }
            ListTag vanilla;
            try {
                PostProcessingTags.ENABLED = false;
                vanilla = ChunkSerializer.packOffsets(lists);
            } finally {
                PostProcessingTags.ENABLED = true;
            }
            ListTag fast = ChunkSerializer.packOffsets(lists);
            assertEquals(vanilla, fast, "round " + round);
            assertArrayEquals(bytes(vanilla), bytes(fast), "round " + round + " bytes");
        }
    }

    /** A tag packed ahead is taken only while the lists hold the copied shorts; any change gives vanilla's tag of the new lists. */
    @Test
    void preparedTagOnlyForUnchangedLists() {
        for (int change = 0; change < 5; change++) {
            ShortList[] lists = new ShortList[4];
            lists[0] = new ShortArrayList(new short[]{1, 2, 4095});
            lists[2] = new ShortArrayList(new short[]{7});
            lists[3] = new ShortArrayList();
            PostProcessingTags.Prepared prepared = PostProcessingTags.prepare(lists);
            PostProcessingTags.put(lists, prepared);
            switch (change) {
                case 1 -> lists[0].set(1, (short) 3);
                case 2 -> lists[2].add((short) 8);
                case 3 -> lists[1] = new ShortArrayList(new short[]{5});
                case 4 -> lists[2] = null;
                default -> { }
            }
            ListTag vanilla;
            try {
                PostProcessingTags.ENABLED = false;
                vanilla = ChunkSerializer.packOffsets(lists);
            } finally {
                PostProcessingTags.ENABLED = true;
            }
            ListTag got = ChunkSerializer.packOffsets(lists);
            assertEquals(vanilla, got, "change " + change);
            assertEquals(change == 0, got == prepared.tag(), "change " + change);
            // taken or not, the entry is gone: a second save builds its own tag
            assertNotSame(prepared.tag(), ChunkSerializer.packOffsets(lists));
        }
        ShortList[] empty = {null, new ShortArrayList()};
        assertNull(PostProcessingTags.prepare(empty), "nothing to pack ahead");
    }

    private static byte[] bytes(ListTag tag) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        tag.write(new DataOutputStream(out));
        return out.toByteArray();
    }
}
