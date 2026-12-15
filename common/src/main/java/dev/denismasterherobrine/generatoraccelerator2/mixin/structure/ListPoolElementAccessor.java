package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import dev.denismasterherobrine.generatoraccelerator2.structure.PlacementLocks;
import java.util.List;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** A list pool element's members, for {@link PlacementLocks#jigsaw}. */
@Mixin(ListPoolElement.class)
public abstract class ListPoolElementAccessor implements PlacementLocks.ListElements {
    @Shadow @Final private List<StructurePoolElement> elements;

    @Override
    public List<StructurePoolElement> ga2$elements() {
        return this.elements;
    }
}
