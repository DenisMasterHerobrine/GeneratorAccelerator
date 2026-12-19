package dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves;

import dev.denismasterherobrine.generatoraccelerator2.compat.CodeShape;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * YUNG's Better Caves mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads
 * it.
 */
public final class BetterCavesMixins {
    private BetterCavesMixins() {}

    public static final String MOD_ID = "bettercaves";
    /**
     * The aquifer's {@code computeSubstance}. At its return the mod replaces every block below its "liquid altitude" that the
     * aquifer did not leave solid with the column's liquid block of its liquid regions (water, lava, or none, which makes the
     * block solid), as the original Better Caves flooded its caves. The regions are the mod's own per-chunk data, which it
     * makes from the chunk position alone. GA2's aquifer fast path, its whole-cell air test, the carvers' aquifer of a GPU
     * chunk and the GPU's block kernels apply the same step to their answers ({@code aquifer.LiquidRegions}).
     */
    public static final String AQUIFER = "com.yungnickyoung.minecraft.bettercaves.mixin.aquiferfix.AquiferMixin";

    /**
     * The start of {@code ChunkStatusTasks.generateCarvers}. The mod leaves the level in a thread local, and its carver carves only when
     * it finds the level there. GA2 takes that note to the worker that carves ({@code LevelNote}).
     */
    public static final String CARVER_STEP = "com.yungnickyoung.minecraft.bettercaves.mixin.ChunkStatusTasksMixin";

    /** GA2's mixin on its own GPU aquifer. Applies only with {@link #asksTheAquifer}. */
    public static final String GPU_AQUIFER_MIXIN = "dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.mixin.GpuAquiferMixin";
    private static final String PROVIDER = "com/yungnickyoung/minecraft/bettercaves/duck/ILiquidRegionsProvider";
    private static final String REGIONS = "com/yungnickyoung/minecraft/bettercaves/worldgen/liquidregion/LiquidRegions";
    private static final String GETTER = "bettercaves$getLiquidRegions";

    /**
     * Whether the mod's carver takes the liquid regions from the aquifer it is given. Builds before 2.0.6, 3.1.5 and 4.1.1 take them from
     * the level. Some of the builds since then cast the aquifer without a check.
     */
    public static boolean asksTheAquifer() {
        ClassNode provider = CodeShape.classNode(PROVIDER.replace('/', '.'));
        return provider != null && CodeShape.method(provider, GETTER, "()L" + REGIONS + ";") != null;
    }

    /**
     * Adds the mod's {@code ILiquidRegionsProvider} to GA2's GPU aquifer. The carvers get that aquifer on a chunk with the GPU's terrain.
     * Its {@code liquidRegions()} answers.
     */
    public static void provideRegions(ClassNode aquifer) {
        if (aquifer.interfaces.contains(PROVIDER)) {
            return;
        }
        aquifer.interfaces.add(PROVIDER);
        MethodNode getter = new MethodNode(Opcodes.ACC_PUBLIC, GETTER, "()L" + REGIONS + ";", null, null);
        getter.visitVarInsn(Opcodes.ALOAD, 0);
        getter.visitMethodInsn(Opcodes.INVOKEVIRTUAL, aquifer.name, "liquidRegions", "()Ljava/lang/Object;", false);
        getter.visitTypeInsn(Opcodes.CHECKCAST, REGIONS);
        getter.visitInsn(Opcodes.ARETURN);
        getter.visitMaxs(1, 1);
        aquifer.methods.add(getter);
    }

    /** The key of the aquifer changes GA2 runs itself as the mod's liquid-region step. */
    public static final String AQUIFER_LIQUID_REGIONS = "aquifer.liquidRegions";

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, AQUIFER_LIQUID_REGIONS, AQUIFER, Set.of("fixAquiferLiquids", "setLiquidRegions"),
            "Better Caves' liquid regions still flood the caves below their altitude. GA2 applies the mod's own regions to its aquifer answers, on the CPU and on the GPU."),
        new KnownMixins.Entry(MOD_ID, HookTargets.CARVER_STEP, CARVER_STEP, Set.of("attachCavegenContext"),
            "Better Caves' caves still generate. GA2 carves several chunks at once and tells the mod which dimension each one is in."));
}
