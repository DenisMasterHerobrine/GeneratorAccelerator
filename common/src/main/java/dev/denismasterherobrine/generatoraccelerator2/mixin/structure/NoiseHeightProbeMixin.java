package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import dev.denismasterherobrine.generatoraccelerator2.structure.HeightProbes;
import java.util.OptionalInt;
import java.util.function.Predicate;
import java.util.function.Supplier;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import org.apache.commons.lang3.mutable.MutableObject;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Column heights for structure starts: remembered ones ({@link HeightProbes}), and the others without the noise they do not read
 * ({@code structure.HeightWalk}). Applied late (priority 5000), so the mixin plugin
 * sees other mods' changes to {@code getBaseHeight} and {@code iterateNoiseColumn} first ({@code structures.heightProbe}).
 */
@Mixin(value = NoiseBasedChunkGenerator.class, priority = 5000)
public abstract class NoiseHeightProbeMixin {
    @Shadow @Final private Supplier<Aquifer.FluidPicker> globalFluidPicker;

    @Shadow
    private OptionalInt iterateNoiseColumn(LevelHeightAccessor level, RandomState random, int x, int z, MutableObject<NoiseColumn> column, Predicate<BlockState> opaque) {
        throw new AssertionError();
    }

    @Inject(method = "getBaseHeight", at = @At("HEAD"), cancellable = true)
    private void ga2$rememberedHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random, CallbackInfoReturnable<Integer> cir) {
        int height = HeightProbes.lookup((NoiseBasedChunkGenerator) (Object) this, x, z, type, level, random);
        if (height == Integer.MIN_VALUE) {
            height = HeightProbes.walk((NoiseBasedChunkGenerator) (Object) this, x, z, type, level, random, this.globalFluidPicker.get(),
                () -> this.iterateNoiseColumn(level, random, x, z, null, type.isOpaque()).orElse(level.getMinBuildHeight()));
        }
        if (height != Integer.MIN_VALUE) {
            cir.setReturnValue(height);
        }
    }

    @Inject(method = "getBaseHeight", at = @At("RETURN"))
    private void ga2$rememberHeight(int x, int z, Heightmap.Types type, LevelHeightAccessor level, RandomState random, CallbackInfoReturnable<Integer> cir) {
        HeightProbes.remember((NoiseBasedChunkGenerator) (Object) this, x, z, type, level, random, cir.getReturnValueI());
    }
}
