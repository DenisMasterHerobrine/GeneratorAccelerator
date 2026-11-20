package dev.denismasterherobrine.generatoraccelerator2.mixin.features;

import dev.denismasterherobrine.generatoraccelerator2.compat.RegionReadHeads;
import dev.denismasterherobrine.generatoraccelerator2.features.region.Ga2Region;
import dev.denismasterherobrine.generatoraccelerator2.features.region.RegionReads;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * The region's block and fluid reads through {@link RegionReads}. Applied late (priority 5000), so the mixin plugin sees
 * other mods' changes to the two methods before deciding whether the reads may be used ({@code regionReads}). The plugin
 * also sees changes to {@code getChunk(int, int)}, which the reads do not call.
 *
 * <p>The two methods here are not injectors. The plugin puts a call to each at the head of the vanilla method as plain bytecode
 * ({@link RegionReadHeads}): an {@code @Inject} built a {@code CallbackInfoReturnable} on every read.
 */
@Mixin(value = WorldGenRegion.class, priority = 5000)
public abstract class WorldGenRegionReadsMixin {
    /**
     * {@code getBlockState}'s answer from the reads, or null to go on with the method.
     */
    @Unique
    private BlockState ga2$readBlockHead(BlockPos pos) {
        RegionReads reads = ((Ga2Region) this).ga2$reads();
        return reads != null ? reads.read(pos) : null;
    }

    /**
     * {@code getFluidState}'s answer from the reads, or null to go on with the method.
     */
    @Unique
    private FluidState ga2$readFluidHead(BlockPos pos) {
        RegionReads reads = ((Ga2Region) this).ga2$reads();
        return reads != null ? reads.readFluid(pos) : null;
    }
}
