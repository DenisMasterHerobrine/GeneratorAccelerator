package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.structure.ModdedStructures;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Generates the starts of modded structures that keep layout state in static fields under their mods' locks ({@link ModdedStructures}). */
@Mixin(ChunkGenerator.class)
public abstract class ModdedStructureStartsMixin {
    @WrapOperation(method = "tryGenerateStructure", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/levelgen/structure/Structure;generate(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/chunk/ChunkGenerator;"
            + "Lnet/minecraft/world/level/biome/BiomeSource;Lnet/minecraft/world/level/levelgen/RandomState;"
            + "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/ChunkPos;I"
            + "Lnet/minecraft/world/level/LevelHeightAccessor;Ljava/util/function/Predicate;)Lnet/minecraft/world/level/levelgen/structure/StructureStart;"),
        require = 0)
    private StructureStart ga2$oneAtATime(Structure structure, RegistryAccess access, ChunkGenerator generator, BiomeSource biomes, RandomState random,
                                          StructureTemplateManager templates, long seed, ChunkPos pos, int references, LevelHeightAccessor heights,
                                          Predicate<Holder<Biome>> biomeTest, Operation<StructureStart> original) {
        if (!ModdedStructures.needsLock(structure)) {
            // vanilla's and clean modded structures: no lambda per start
            return original.call(structure, access, generator, biomes, random, templates, seed, pos, references, heights, biomeTest);
        }
        return ModdedStructures.generate(structure,
            () -> original.call(structure, access, generator, biomes, random, templates, seed, pos, references, heights, biomeTest));
    }
}
