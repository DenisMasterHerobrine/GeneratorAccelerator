package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin;

import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.BetterCavesMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.CaveCarving;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Better Caves' cave and cavern layers carved by GA2 ({@link CaveCarving}). Applied late, because the plugin first inspects other mods'
 * changes to the carving (hook {@code bettercaves.carving}). Applied only with the code GA2's carving was written against.
 */
@Mixin(targets = { BetterCavesMixins.CAVE_LAYER, BetterCavesMixins.CAVERN_LAYER }, priority = 5000, remap = false)
public abstract class CaveLayersMixin {
    @Unique
    private CaveCarving ga2$carving;

    @Inject(method = "carveChunk", at = @At("HEAD"), cancellable = true, require = 0)
    private void ga2$carve(ChunkAccess chunk, int[][] surface, BlockState[][] liquids, Function<BlockPos, Holder<Biome>> biomes, CarvingMask mask,
                           Aquifer aquifer, CallbackInfo ci) {
        CaveCarving carving = this.ga2$carving;
        if (carving == null) {
            this.ga2$carving = carving = CaveCarving.of(this);
        }
        if (carving.carve(this, chunk, surface, liquids, biomes, mask, aquifer)) {
            ci.cancel();
        }
    }
}
