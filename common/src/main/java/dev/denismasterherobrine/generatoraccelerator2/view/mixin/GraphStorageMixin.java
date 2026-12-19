package dev.denismasterherobrine.generatoraccelerator2.view.mixin;

import dev.denismasterherobrine.generatoraccelerator2.view.RenderThreads;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** A graph's section tree gets room around the view for the sections kept at its edge ({@link RenderThreads#treeDistance}). */
@Mixin(SectionOcclusionGraph.GraphStorage.class)
public abstract class GraphStorageMixin {
    @ModifyArg(method = "<init>", require = 0, index = 1, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/Octree;<init>(Lnet/minecraft/core/SectionPos;III)V"))
    private int ga2$treeDistance(int viewDistance) {
        return RenderThreads.treeDistance(viewDistance);
    }
}
