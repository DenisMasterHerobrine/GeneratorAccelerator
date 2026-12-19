package dev.denismasterherobrine.generatoraccelerator2.mixin.carver;

import java.util.BitSet;
import net.minecraft.world.level.chunk.CarvingMask;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A carving mask's bit set, for the memory a dropped mask held ({@code carver.CarvingMaskRelease}). */
@Mixin(CarvingMask.class)
public interface CarvingMaskAccessor {
    @Accessor("mask")
    BitSet ga2$mask();
}
