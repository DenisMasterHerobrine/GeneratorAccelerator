package dev.denismasterherobrine.generatoraccelerator2.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.serialization.Lifecycle;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.testutil.TerrainHarness;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The free space kept as boxes ({@link JigsawSpace}) answers like vanilla's shape: over random boxes, and by assembling every vanilla
 * jigsaw structure from its real templates both ways.
 */
public class JigsawSpaceTest {
    private static final Operation<Boolean> STICKS_OUT = args -> Shapes.joinIsNotEmpty((VoxelShape) args[0], (VoxelShape) args[1], (BooleanOp) args[2]);
    private static final Operation<VoxelShape> CUT = args -> Shapes.joinUnoptimized((VoxelShape) args[0], (VoxelShape) args[1], (BooleanOp) args[2]);

    private static AABB box(Random random, int range, int size) {
        int x = random.nextInt(range * 2) - range;
        int y = random.nextInt(range) - range / 2;
        int z = random.nextInt(range * 2) - range;
        return new AABB(x, y, z, x + 1 + random.nextInt(size), y + 1 + random.nextInt(size), z + 1 + random.nextInt(size));
    }

    private static VoxelShape made(JigsawSpace.Spaces spaces, AABB box) {
        VoxelShape shape = Shapes.create(box);
        spaces.made(box, shape);
        return shape;
    }

    @Test
    void sameAnswersAsTheRealShape() throws ReflectiveOperationException {
        // the hook is recorded when the class loads
        Class.forName("net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer");
        assertTrue(HookTargets.allowed(HookTargets.STRUCTURE_JIGSAW_SPACE), "hook: " + HookTargets.foreign(HookTargets.STRUCTURE_JIGSAW_SPACE));
        int fitted = 0;
        int refused = 0;
        for (long seed = 0; seed < 60; seed++) {
            Random random = new Random(seed);
            JigsawSpace.Spaces spaces = new JigsawSpace.Spaces();
            // two spaces in turn, as the one around the pieces and the inside of a piece
            VoxelShape[] first = new VoxelShape[2];
            VoxelShape[] real = new VoxelShape[2];
            for (int s = 0; s < 2; s++) {
                VoxelShape whole = Shapes.create(new AABB(-30, -20, -30, 31, 21, 31));
                first[s] = s == 0 ? Shapes.join(whole, Shapes.create(box(random, 10, 12)), BooleanOp.ONLY_FIRST) : whole;
                real[s] = first[s];
            }
            for (int i = 0; i < 160; i++) {
                int s = random.nextInt(4) == 0 ? 1 : 0;
                AABB box = box(random, 30, 4 + random.nextInt(14));
                AABB smaller = box.deflate(0.25);
                boolean vanilla = Shapes.joinIsNotEmpty(real[s], Shapes.create(smaller), BooleanOp.ONLY_SECOND);
                boolean ours = spaces.test(first[s], made(spaces, smaller), BooleanOp.ONLY_SECOND, STICKS_OUT);
                assertEquals(vanilla, ours, "seed " + seed + " box " + i + " " + box);
                if (vanilla) {
                    refused++;
                    continue;
                }
                fitted++;
                real[s] = Shapes.joinUnoptimized(real[s], Shapes.create(box), BooleanOp.ONLY_FIRST);
                assertSame(first[s], spaces.cut(first[s], made(spaces, box), BooleanOp.ONLY_FIRST, CUT), "the first shape stays");
            }
            // someone else's question gets the real shape
            for (int s = 0; s < 2; s++) {
                AABB box = box(random, 30, 10);
                VoxelShape other = Shapes.create(box);
                VoxelShape cut = spaces.cut(first[s], other, BooleanOp.ONLY_FIRST, CUT);
                VoxelShape vanilla = Shapes.joinUnoptimized(real[s], Shapes.create(box), BooleanOp.ONLY_FIRST);
                assertFalse(Shapes.joinIsNotEmpty(vanilla, cut, BooleanOp.NOT_SAME), "real shape for another piece, seed " + seed);
                assertEquals(Shapes.joinIsNotEmpty(real[s], other, BooleanOp.AND), spaces.test(first[s], other, BooleanOp.AND, STICKS_OUT), "another operation");
            }
        }
        assertTrue(fitted > 500 && refused > 500, fitted + " fitted, " + refused + " refused");
    }

    /** The pieces and the random's next value after the assembly. */
    private record Run(List<String> pieces, long next) {}

    /** The test world's registries and vanilla's template pools. */
    private static RegistryAccess withPools(TerrainHarness.World world) {
        MappedRegistry<StructureTemplatePool> pools = new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
        world.registries.lookup.lookupOrThrow(Registries.TEMPLATE_POOL).listElements().forEach(ref -> pools.register(ref.key(), ref.value(), RegistrationInfo.BUILT_IN));
        pools.freeze();
        return new RegistryAccess.ImmutableRegistryAccess(List.of(world.registries.biomes, pools));
    }

    private static Run assemble(TerrainHarness.World world, RegistryAccess registries, StructureTemplateManager templates, JigsawStructure structure, int cx, int cz, boolean boxes) {
        JigsawSpace.ENABLED = boxes;
        try {
            Structure.GenerationContext context = new Structure.GenerationContext(registries, world.generator, world.biomeSource, world.randomState,
                templates, world.seed, new ChunkPos(cx, cz), world.heights, biome -> true);
            Optional<Structure.GenerationStub> stub = structure.findValidGenerationPoint(context);
            List<String> pieces = new ArrayList<>();
            if (stub.isPresent()) {
                for (StructurePiece piece : stub.get().getPiecesBuilder().build().pieces()) {
                    PoolElementStructurePiece p = (PoolElementStructurePiece) piece;
                    List<String> junctions = p.getJunctions().stream()
                        .map(j -> j.getSourceX() + "," + j.getSourceGroundY() + "," + j.getSourceZ() + "," + j.getDeltaY() + "," + j.getDestProjection()).toList();
                    pieces.add(p.getElement() + " " + p.getPosition() + " " + p.getRotation() + " " + p.getBoundingBox() + " " + p.getGroundLevelDelta() + " " + junctions);
                }
            }
            return new Run(pieces, context.random().nextLong());
        } finally {
            JigsawSpace.ENABLED = true;
        }
    }

    @Test
    void sameStructures(@TempDir Path folder) throws Exception {
        TreeMap<String, String> seen = new TreeMap<>();
        long taken = JigsawSpace.TAKEN.sum();
        int most = 0;
        try (MultiPackResourceManager packs = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(ServerPacksSource.createVanillaPackSource()));
             LevelStorageSource.LevelStorageAccess access = LevelStorageSource.createDefault(folder).createAccess("jigsaw")) {
            StructureTemplateManager templates = new StructureTemplateManager(packs, access, DataFixers.getDataFixer(), BuiltInRegistries.BLOCK.asLookup());
            TerrainHarness.World overworld = TerrainHarness.world(TerrainHarness.Preset.OVERWORLD, 777L);
            TerrainHarness.World nether = TerrainHarness.world(TerrainHarness.Preset.NETHER, 777L);
            RegistryAccess registries = withPools(overworld);
            for (Holder.Reference<Structure> holder : overworld.registries.lookup.lookupOrThrow(Registries.STRUCTURE).listElements().toList()) {
                if (!(holder.value() instanceof JigsawStructure structure)) {
                    continue;
                }
                String name = holder.key().location().getPath();
                TerrainHarness.World world = name.contains("bastion") ? nether : overworld;
                long fast = 0;
                long slow = 0;
                int pieces = 0;
                for (int i = 0; i < 5; i++) {
                    int cx = i * 37 - 60;
                    int cz = i * 53 - 90;
                    // once ahead, so neither way pays for reading the templates
                    assemble(world, registries, templates, structure, cx, cz, true);
                    long t0 = System.nanoTime();
                    Run boxes = assemble(world, registries, templates, structure, cx, cz, true);
                    long t1 = System.nanoTime();
                    Run shapes = assemble(world, registries, templates, structure, cx, cz, false);
                    slow += System.nanoTime() - t1;
                    fast += t1 - t0;
                    assertEquals(shapes.pieces(), boxes.pieces(), name + " at " + cx + "," + cz);
                    assertEquals(shapes.next(), boxes.next(), name + "'s random at " + cx + "," + cz);
                    pieces += boxes.pieces().size();
                    most = Math.max(most, boxes.pieces().size());
                }
                seen.put(name, String.format("%d pieces, %.1f ms by boxes, %.1f ms by shapes", pieces, fast / 1e6, slow / 1e6));
            }
        }
        System.out.println("JigsawSpaceTest: " + seen);
        assertTrue(seen.size() >= 9, "structures: " + seen.keySet());
        assertTrue(most > 40, "the largest has " + most + " pieces");
        assertTrue(JigsawSpace.TAKEN.sum() - taken > 500, "pieces cut out as boxes: " + (JigsawSpace.TAKEN.sum() - taken));
    }
}
