package dev.denismasterherobrine.generatoraccelerator2.compat.vanillabackport;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.Test;

/** The chunks read the checked way are the ones Vanilla Backport's leaf litter rename changes. */
class VanillaBackportLoadsTest {
    private static CompoundTag chunk(String block, String property) {
        CompoundTag properties = new CompoundTag();
        properties.putString(property, "2");
        CompoundTag entry = new CompoundTag();
        entry.putString("Name", block);
        entry.put("Properties", properties);
        ListTag palette = new ListTag();
        palette.add(entry);
        CompoundTag states = new CompoundTag();
        states.put("palette", palette);
        CompoundTag section = new CompoundTag();
        section.put("block_states", states);
        ListTag sections = new ListTag();
        sections.add(section);
        CompoundTag chunk = new CompoundTag();
        chunk.put("sections", sections);
        return chunk;
    }

    @Test
    void renamedChunks() {
        boolean before = VanillaBackportLoads.skipsMarked;
        try {
            CompoundTag old = chunk("minecraft:leaf_litter", "flower_amount");
            VanillaBackportLoads.skipsMarked = false;
            assertTrue(VanillaBackportLoads.renames(old));
            assertFalse(VanillaBackportLoads.renames(chunk("minecraft:leaf_litter", "segment_amount")));
            assertFalse(VanillaBackportLoads.renames(chunk("minecraft:pink_petals", "flower_amount")));
            assertFalse(VanillaBackportLoads.renames(new CompoundTag()));
            CompoundTag marked = old.copy();
            marked.putBoolean(VanillaBackportLoads.MARKER, true);
            // up to 1.1 the rename reads every chunk, since 1.2 only the ones without the marker
            assertTrue(VanillaBackportLoads.renames(marked));
            VanillaBackportLoads.skipsMarked = true;
            assertFalse(VanillaBackportLoads.renames(marked));
            assertTrue(VanillaBackportLoads.renames(old));
        } finally {
            VanillaBackportLoads.skipsMarked = before;
        }
    }
}
