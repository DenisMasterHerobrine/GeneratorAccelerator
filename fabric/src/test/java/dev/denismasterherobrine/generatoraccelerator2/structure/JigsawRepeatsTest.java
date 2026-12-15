package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.LongFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.FrontAndTop;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Pools;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.LegacySinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.pools.alias.PoolAliasLookup;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.apache.commons.lang3.mutable.MutableObject;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/**
 * A left-out repeat leaves the assembly's random where the repeat's try leaves it ({@link JigsawRepeats}): the rotation shuffle,
 * then each rotation's jigsaw block shuffle. Checked over templates of 0 to 9 jigsaw blocks, the three element types and both
 * kinds of random. The tracker leaves out only the second try of an element for the same jigsaw block.
 */
public class JigsawRepeatsTest {
    private static StructureTemplateManager manager() throws ReflectiveOperationException {
        Field f = Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        // the elements take their template from the Either. The manager is only bound, never asked.
        return (StructureTemplateManager) ((Unsafe) f.get(null)).allocateInstance(StructureTemplateManager.class);
    }

    private static StructureTemplate template(int jigsaws, int palettes) throws ReflectiveOperationException {
        StructureTemplate template = new StructureTemplate();
        Field field = StructureTemplate.class.getDeclaredField("palettes");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<StructureTemplate.Palette> list = (List<StructureTemplate.Palette>) field.get(template);
        Constructor<StructureTemplate.Palette> make = StructureTemplate.Palette.class.getDeclaredConstructor(List.class);
        make.setAccessible(true);
        for (int p = 0; p < palettes; p++) {
            List<StructureTemplate.StructureBlockInfo> blocks = new ArrayList<>();
            blocks.add(new StructureTemplate.StructureBlockInfo(new BlockPos(0, 0, 0), Blocks.STONE.defaultBlockState(), null));
            for (int i = 0; i < jigsaws; i++) {
                CompoundTag nbt = new CompoundTag();
                nbt.putString("pool", "minecraft:empty");
                nbt.putString("name", "minecraft:j" + i);
                nbt.putString("target", "minecraft:empty");
                // a few priorities, so the stable sort after the shuffle has work
                nbt.putInt("selection_priority", i % 3);
                blocks.add(new StructureTemplate.StructureBlockInfo(new BlockPos(i + 1, i % 4, i / 2),
                    Blocks.JIGSAW.defaultBlockState().setValue(JigsawBlock.ORIENTATION, FrontAndTop.fromFrontAndTop(Direction.NORTH, Direction.UP)), nbt));
            }
            list.add(make.newInstance(blocks));
        }
        return template;
    }

    private static StructurePoolElement single(Class<? extends SinglePoolElement> type, StructureTemplate template) throws ReflectiveOperationException {
        Constructor<? extends SinglePoolElement> make = type.getDeclaredConstructor(Either.class, Holder.class, StructureTemplatePool.Projection.class, Optional.class);
        make.setAccessible(true);
        return make.newInstance(Either.<ResourceLocation, StructureTemplate>right(template), Holder.direct(new StructureProcessorList(List.of())),
            StructureTemplatePool.Projection.RIGID, Optional.empty());
    }

    private static StructurePoolElement feature() throws ReflectiveOperationException {
        Constructor<FeaturePoolElement> make = FeaturePoolElement.class.getDeclaredConstructor(Holder.class, StructureTemplatePool.Projection.class);
        make.setAccessible(true);
        return make.newInstance(Holder.<PlacedFeature>direct(null), StructureTemplatePool.Projection.RIGID);
    }

    @Test
    void replayLeavesTheRandomWhereTheTryLeavesIt() throws ReflectiveOperationException {
        StructureTemplateManager manager = manager();
        List<StructurePoolElement> elements = new ArrayList<>();
        for (int n : new int[] { 0, 1, 2, 3, 5, 9 }) {
            elements.add(single(SinglePoolElement.class, template(n, 1)));
        }
        elements.add(single(LegacySinglePoolElement.class, template(4, 1)));
        // three palettes: at position zero the palette is picked by a random of its own
        elements.add(single(SinglePoolElement.class, template(6, 3)));
        elements.add(feature());
        List<LongFunction<RandomSource>> randoms = List.of(seed -> new WorldgenRandom(new LegacyRandomSource(seed)), XoroshiroRandomSource::new);
        for (StructurePoolElement element : elements) {
            int[][] draws = JigsawRepeats.record(element, manager);
            assertEquals(4, draws.length, element + " is recorded");
            for (LongFunction<RandomSource> random : randoms) {
                for (long seed = 0; seed < 64; seed++) {
                    RandomSource tried = random.apply(seed);
                    for (Rotation rotation : Rotation.getShuffled(tried)) {
                        element.getShuffledJigsawBlocks(manager, BlockPos.ZERO, rotation, tried);
                    }
                    RandomSource replayed = random.apply(seed);
                    JigsawRepeats.replay(replayed, Rotation.getShuffled(replayed), draws);
                    assertEquals(tried.nextLong(), replayed.nextLong(), element + " seed " + seed);
                }
            }
        }
    }

    @Test
    void otherElementTypesAreNotRecorded() throws ReflectiveOperationException {
        StructurePoolElement modded = new SinglePoolElement(Either.right(template(3, 1)), Holder.direct(new StructureProcessorList(List.of())),
            StructureTemplatePool.Projection.RIGID, Optional.empty()) {};
        assertEquals(0, JigsawRepeats.record(modded, manager()).length, "a subclass is another mod's type");
    }

    @Test
    void recorderKnowsAShuffle() {
        JigsawRepeats.Recorder shuffle = new JigsawRepeats.Recorder();
        for (int i = 5; i > 1; i--) {
            shuffle.nextInt(i);
        }
        assertTrue(shuffle.isShuffleOf(5));
        assertFalse(shuffle.isShuffleOf(4));
        JigsawRepeats.Recorder more = new JigsawRepeats.Recorder();
        more.nextInt(2);
        more.nextLong();
        assertFalse(more.isShuffleOf(2), "another draw");
        assertTrue(new JigsawRepeats.Recorder().isShuffleOf(1));
        assertTrue(new JigsawRepeats.Recorder().isShuffleOf(0));
    }

    private static StructureTemplate template(Vec3i size, StructureTemplate.StructureBlockInfo... jigsaws) throws ReflectiveOperationException {
        StructureTemplate template = new StructureTemplate();
        Field palettes = StructureTemplate.class.getDeclaredField("palettes");
        palettes.setAccessible(true);
        Field sizeField = StructureTemplate.class.getDeclaredField("size");
        sizeField.setAccessible(true);
        sizeField.set(template, size);
        Constructor<StructureTemplate.Palette> make = StructureTemplate.Palette.class.getDeclaredConstructor(List.class);
        make.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<StructureTemplate.Palette> list = (List<StructureTemplate.Palette>) palettes.get(template);
        list.add(make.newInstance(List.of(jigsaws)));
        return template;
    }

    private static StructureTemplate.StructureBlockInfo jigsaw(BlockPos pos, Direction front, String name, String target, String pool) {
        CompoundTag nbt = new CompoundTag();
        nbt.putString("pool", pool);
        nbt.putString("name", name);
        nbt.putString("target", target);
        nbt.putString("joint", "aligned");
        return new StructureTemplate.StructureBlockInfo(pos, Blocks.JIGSAW.defaultBlockState().setValue(JigsawBlock.ORIENTATION, FrontAndTop.fromFrontAndTop(front, Direction.UP)), nbt);
    }

    /** The pieces a placer placed, by element, position, rotation and box, and the random's next value after it. */
    private record Run(List<String> pieces, long next) {}

    private static Run expand(Registry<StructureTemplatePool> pools, StructureTemplateManager manager, StructurePoolElement parentElement,
                              List<StructurePoolElement> names, long seed, boolean vanilla) throws ReflectiveOperationException {
        Field broken = JigsawRepeats.class.getDeclaredField("broken");
        broken.setAccessible(true);
        broken.setBoolean(null, vanilla);
        try {
            Class<?> placerClass = Class.forName("net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer");
            Constructor<?> makePlacer = placerClass.getDeclaredConstructor(Registry.class, int.class, ChunkGenerator.class, StructureTemplateManager.class,
                List.class, RandomSource.class);
            makePlacer.setAccessible(true);
            Method tryPlacingChildren = placerClass.getDeclaredMethod("tryPlacingChildren", PoolElementStructurePiece.class, MutableObject.class, int.class,
                boolean.class, LevelHeightAccessor.class, RandomState.class, PoolAliasLookup.class, LiquidSettings.class);
            tryPlacingChildren.setAccessible(true);
            RandomSource random = new WorldgenRandom(new LegacyRandomSource(seed));
            List<PoolElementStructurePiece> pieces = new ArrayList<>();
            // rigid pieces only, so the placer never asks the generator for heights
            Object placer = makePlacer.newInstance(pools, 3, null, manager, pieces, random);
            PoolElementStructurePiece parent = new PoolElementStructurePiece(manager, parentElement, new BlockPos(0, 64, 0), 0, Rotation.NONE,
                new BoundingBox(0, 64, 0, 11, 69, 4), LiquidSettings.IGNORE_WATERLOGGING);
            // the space north of the parent: small children fit, the big one never does, and placed children crowd out others
            MutableObject<VoxelShape> free = new MutableObject<>(Shapes.create(new AABB(-6, 60, -6, 16, 75, 1)));
            tryPlacingChildren.invoke(placer, parent, free, 0, false, null, null, PoolAliasLookup.EMPTY, LiquidSettings.IGNORE_WATERLOGGING);
            List<String> placed = new ArrayList<>();
            for (PoolElementStructurePiece piece : pieces) {
                placed.add(names.indexOf(piece.getElement()) + " " + piece.getPosition() + " " + piece.getRotation() + " " + piece.getBoundingBox());
            }
            return new Run(placed, random.nextLong());
        } finally {
            broken.setBoolean(null, false);
        }
    }

    @Test
    void placerGivesVanillasPiecesAndRandom() throws ReflectiveOperationException {
        StructureTemplateManager manager = manager();
        StructurePoolElement small = single(SinglePoolElement.class, template(new Vec3i(3, 3, 3),
            jigsaw(new BlockPos(1, 1, 2), Direction.SOUTH, "test:c", "test:x", "minecraft:empty")));
        StructurePoolElement big = single(SinglePoolElement.class, template(new Vec3i(12, 3, 12),
            jigsaw(new BlockPos(6, 1, 11), Direction.SOUTH, "test:c", "test:x", "minecraft:empty")));
        StructurePoolElement medium = single(SinglePoolElement.class, template(new Vec3i(4, 3, 6),
            jigsaw(new BlockPos(2, 1, 5), Direction.SOUTH, "test:c", "test:x", "minecraft:empty")));
        StructurePoolElement wide = single(LegacySinglePoolElement.class, template(new Vec3i(9, 3, 2),
            jigsaw(new BlockPos(4, 1, 1), Direction.SOUTH, "test:c", "test:x", "minecraft:empty"),
            jigsaw(new BlockPos(0, 1, 0), Direction.NORTH, "test:w", "test:x", "minecraft:empty")));
        StructurePoolElement parentElement = single(SinglePoolElement.class, template(new Vec3i(12, 6, 5),
            jigsaw(new BlockPos(1, 1, 0), Direction.NORTH, "test:p", "test:c", "test:pool"),
            jigsaw(new BlockPos(5, 1, 0), Direction.NORTH, "test:p", "test:c", "test:pool"),
            jigsaw(new BlockPos(9, 1, 0), Direction.NORTH, "test:p", "test:c", "test:pool"),
            jigsaw(new BlockPos(1, 4, 0), Direction.NORTH, "test:p", "test:c", "test:pool"),
            jigsaw(new BlockPos(9, 4, 0), Direction.NORTH, "test:p", "test:c", "test:pool")));
        MappedRegistry<StructureTemplatePool> pools = new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
        Holder<StructureTemplatePool> empty = pools.register(Pools.EMPTY, new StructureTemplatePool(Holder.direct(null), List.of()), RegistrationInfo.BUILT_IN);
        pools.register(ResourceKey.create(Registries.TEMPLATE_POOL, ResourceLocation.parse("test:pool")), new StructureTemplatePool(empty,
            List.of(Pair.of(small, 3), Pair.of(big, 5), Pair.of(medium, 2), Pair.of(wide, 2))), RegistrationInfo.BUILT_IN);
        List<StructurePoolElement> names = List.of(small, big, medium, wide);
        long skipped = JigsawRepeats.SKIPPED.sum();
        int placed = 0;
        for (long seed = 0; seed < 48; seed++) {
            Run vanilla = expand(pools, manager, parentElement, names, seed, true);
            Run fast = expand(pools, manager, parentElement, names, seed, false);
            assertEquals(vanilla.pieces(), fast.pieces(), "pieces with seed " + seed);
            assertEquals(vanilla.next(), fast.next(), "random after the expansion with seed " + seed);
            placed += fast.pieces().size();
        }
        assertTrue(placed > 48, "children placed: " + placed);
        assertTrue(placed < 48 * 5, "some jigsaw blocks found no child: " + placed);
        assertTrue(JigsawRepeats.SKIPPED.sum() - skipped > 48, "repeats left out: " + (JigsawRepeats.SKIPPED.sum() - skipped));
    }

    @Test
    void onlyTheSecondTryForTheSameJigsawIsLeftOut() throws ReflectiveOperationException {
        // the placer class carries the hook. Loading it applies the mixin, and the plugin inspects it
        Class.forName("net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer");
        assertTrue(HookTargets.allowed(HookTargets.STRUCTURE_JIGSAW_REPEATS), "hook stood down: " + HookTargets.foreign(HookTargets.STRUCTURE_JIGSAW_REPEATS));
        assertTrue(JigsawRepeats.on());
        StructureTemplateManager manager = manager();
        StructurePoolElement a = single(SinglePoolElement.class, template(3, 1));
        StructurePoolElement b = feature();
        StructurePoolElement modded = new SinglePoolElement(Either.right(template(2, 1)), Holder.direct(new StructureProcessorList(List.of())),
            StructureTemplatePool.Projection.RIGID, Optional.empty()) {};
        Object first = new Object();
        Object second = new Object();
        List<Object> pieces = new ArrayList<>();
        JigsawRepeats.Tracker tracker = new JigsawRepeats.Tracker();
        long skipped = JigsawRepeats.SKIPPED.sum();
        long others = JigsawRepeats.OTHER_TYPES.sum();
        assertNull(tracker.repeat(first, a, manager, pieces), "first try of a");
        assertNull(tracker.repeat(first, b, manager, pieces), "first try of b");
        assertNull(tracker.repeat(first, modded, manager, pieces), "first try of the modded element");
        assertNotNull(tracker.repeat(first, a, manager, pieces), "a again");
        assertNotNull(tracker.repeat(first, b, manager, pieces), "b again");
        assertNull(tracker.repeat(first, modded, manager, pieces), "the modded element is tried again");
        assertNull(tracker.repeat(second, a, manager, pieces), "a for another jigsaw block");
        assertNotNull(tracker.repeat(second, a, manager, pieces), "a again for that block");
        assertEquals(3, JigsawRepeats.SKIPPED.sum() - skipped);
        assertEquals(1, JigsawRepeats.OTHER_TYPES.sum() - others);
    }
}
