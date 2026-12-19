package dev.denismasterherobrine.generatoraccelerator2.mixin.structure;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.denismasterherobrine.generatoraccelerator2.structure.JigsawRepeats;
import dev.denismasterherobrine.generatoraccelerator2.structure.JigsawSpace;
import java.util.List;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Leaves out the second try of a pool element that already failed at the same jigsaw block, and makes the try's random draws
 * ({@link JigsawRepeats}). Keeps the placed pieces as boxes ({@link JigsawSpace}). Times each expansion. Applied late so the mixin plugin sees other mods' changes (hook
 * {@code structures.jigsawRepeats}).
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer", priority = 5000)
public abstract class JigsawPlacerMixin {
    @Shadow @Final private StructureTemplateManager structureTemplateManager;
    @Shadow @Final private List<?> pieces;

    @Unique
    private JigsawRepeats.Tracker ga2$tracker;

    @Unique
    private JigsawRepeats.Tracker ga2$tracker() {
        JigsawRepeats.Tracker tracker = this.ga2$tracker;
        if (tracker == null) {
            tracker = new JigsawRepeats.Tracker();
            this.ga2$tracker = tracker;
        }
        return tracker;
    }

    @Inject(method = "tryPlacingChildren", at = @At("HEAD"))
    private void ga2$expansionStart(CallbackInfo ci) {
        ga2$tracker().expansionStart();
    }

    @Inject(method = "tryPlacingChildren", at = @At("RETURN"))
    private void ga2$expansionEnd(CallbackInfo ci) {
        ga2$tracker().expansionEnd(this.pieces);
    }

    /**
     * The rotation shuffle at the start of each candidate's try. A repeat that is left out returns no rotation, so the try's loop
     * does nothing, after the draws its jigsaw block shuffles would have made.
     */
    @WrapOperation(method = "tryPlacingChildren", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/block/Rotation;getShuffled(Lnet/minecraft/util/RandomSource;)Ljava/util/List;"), require = 0)
    private List<Rotation> ga2$repeat(RandomSource random, Operation<List<Rotation>> original,
                                      @Local(ordinal = 0) StructureTemplate.StructureBlockInfo jigsaw, @Local(ordinal = 1) StructurePoolElement element) {
        List<Rotation> rotations = original.call(random);
        int[][] draws = ga2$tracker().repeat(jigsaw, element, this.structureTemplateManager, this.pieces);
        if (draws == null) {
            return rotations;
        }
        JigsawRepeats.replay(random, rotations, draws);
        return List.of();
    }

    @Unique
    private JigsawSpace.Spaces ga2$spaces;

    /** The boxes the method makes shapes of: a piece's inside, a candidate, a placed piece ({@link JigsawSpace}). */
    @WrapOperation(method = "tryPlacingChildren", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/phys/shapes/Shapes;create(Lnet/minecraft/world/phys/AABB;)Lnet/minecraft/world/phys/shapes/VoxelShape;"), require = 0)
    private VoxelShape ga2$boxMade(AABB box, Operation<VoxelShape> original) {
        VoxelShape shape = original.call(box);
        JigsawSpace.Spaces spaces = this.ga2$spaces;
        if (spaces == null) {
            if (!JigsawSpace.on()) {
                return shape;
            }
            spaces = new JigsawSpace.Spaces();
            this.ga2$spaces = spaces;
        }
        spaces.made(box, shape);
        return shape;
    }

    @WrapOperation(method = "tryPlacingChildren", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/phys/shapes/Shapes;joinIsNotEmpty(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;"
            + "Lnet/minecraft/world/phys/shapes/BooleanOp;)Z"), require = 0)
    private boolean ga2$sticksOut(VoxelShape free, VoxelShape piece, BooleanOp op, Operation<Boolean> original) {
        JigsawSpace.Spaces spaces = this.ga2$spaces;
        return spaces == null ? original.call(free, piece, op) : spaces.test(free, piece, op, original);
    }

    @WrapOperation(method = "tryPlacingChildren", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/phys/shapes/Shapes;joinUnoptimized(Lnet/minecraft/world/phys/shapes/VoxelShape;Lnet/minecraft/world/phys/shapes/VoxelShape;"
            + "Lnet/minecraft/world/phys/shapes/BooleanOp;)Lnet/minecraft/world/phys/shapes/VoxelShape;"), require = 0)
    private VoxelShape ga2$cutOut(VoxelShape free, VoxelShape piece, BooleanOp op, Operation<VoxelShape> original) {
        JigsawSpace.Spaces spaces = this.ga2$spaces;
        return spaces == null ? original.call(free, piece, op) : spaces.cut(free, piece, op, original);
    }
}
