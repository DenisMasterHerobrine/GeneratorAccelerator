package dev.denismasterherobrine.generatoraccelerator2.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.denismasterherobrine.generatoraccelerator2.compat.bettercaves.BetterCavesMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.biolith.BiolithMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.c2me.C2MEMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.confluence.ConfluenceMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.naturespirit.NaturesSpiritMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.yungscavebiomes.YungsCaveBiomesMixins;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** The inspection finds other mods' handlers (also behind MixinExtras bridges) and {@link KnownMixins} matches them exactly. */
class KnownMixinsTest {
    private static final String OWN = "dev.denismasterherobrine.generatoraccelerator2.";
    private static final String TARGET = "test/Target";
    private static final String OTHER = "com.example.other.mixin.OtherMixin";

    @Test
    void handlerNamesMatchExactly() {
        String hook = HookTargets.SURFACE_BUILD;
        assertNotNull(KnownMixins.find(hook, NaturesSpiritMixins.SURFACE, List.of("handler$zza000$natures_spirit$injectPillars")));
        // mods that moved or renamed the same mixin between builds
        assertNotNull(KnownMixins.find(hook, NaturesSpiritMixins.SURFACE_RENAMED, List.of("handler$zza000$natures_spirit$injectPillars")));
        assertNotNull(KnownMixins.find(hook, BiolithMixins.SURFACE_SYSTEM, List.of("wrapOperation$zzi000$biolith$injectSurfaceBuilders",
            "wrapOperation$zzi000$biolith$injectLateSurfaceBuilders")));
        assertNotNull(KnownMixins.find(FeatureTargets.compatKey(FeatureTargets.PLACEMENT), ConfluenceMixins.PLACED_FEATURE_CONSUMER,
            List.of("modifyArg$zza000$confluence$wrap")));
        // Forge's Mixin leaves the mod id out of the merged name
        assertNotNull(KnownMixins.find(FeatureTargets.compatKey(FeatureTargets.PLACEMENT), ConfluenceMixins.PLACED_FEATURE_CONSUMER,
            List.of("modifyArg$zza000$wrap")));
        // Mixin drops a handler's own mod id prefix (modid_ or modid$) when it merges it. The mod id's own spelling decides
        assertNotNull(KnownMixins.find(YungsCaveBiomesMixins.AQUIFER_ORDER_KEPT, YungsCaveBiomesMixins.AQUIFER,
            List.of("handler$dmi000$yungscavebiomes$noLavaAquifersInFrostedCaves")));
        assertNotNull(KnownMixins.find(BetterCavesMixins.AQUIFER_LIQUID_REGIONS, BetterCavesMixins.AQUIFER,
            List.of("handler$bel000$bettercaves$setLiquidRegions", "handler$bel000$bettercaves$fixAquiferLiquids")));
        assertNotNull(KnownMixins.find(YungsCaveBiomesMixins.AQUIFER_ORDER_KEPT, YungsCaveBiomesMixins.AQUIFER,
            List.of("handler$dmi000$yungscavebiomes_noLavaAquifersInFrostedCaves")));
        // MixinExtras' bridge for a handler with sugar carries the handler's name
        assertNotNull(KnownMixins.find(hook, BiolithMixins.SURFACE, List.of("wrapOperation$zzi000$biolith$injectSurfaceBuilders$mixinextras$bridge$15",
            "wrapOperation$zzi000$biolith$injectLateSurfaceBuilders")));
        // C2ME 0.2.0 on Fabric: a redirect, and an overwritten method with its intermediary name
        assertNotNull(KnownMixins.find(HookTargets.STORAGE_OLD_CHUNK_SCAN, C2MEMixins.IO_WORKER,
            List.of("redirect$zze000$c2me-threading-chunkio$redirectIoWorkerExecutor", "method_42333")));
        assertNull(KnownMixins.find(HookTargets.STORAGE_PRECOMPRESS, C2MEMixins.IO_WORKER, List.of("method_42333")));
        // another handler of the same mixin (a newer version of the mod) is not known: the hook must stand down
        assertNull(KnownMixins.find(hook, NaturesSpiritMixins.SURFACE, List.of("handler$zza000$natures_spirit$injectPillars", "handler$zzb000$natures_spirit$somethingNew")));
        // an overwrite is reported with the method's own name, which no entry names
        assertNull(KnownMixins.find(hook, NaturesSpiritMixins.SURFACE, List.of("buildSurface")));
        // the same mixin on another hook, or another mixin, is not known
        assertNull(KnownMixins.find(HookTargets.SURFACE_TOP_MATERIAL, NaturesSpiritMixins.SURFACE, List.of("handler$zza000$natures_spirit$injectPillars")));
        assertNull(KnownMixins.find(hook, OTHER, List.of("handler$zza000$other$injectPillars")));
    }

    @Test
    void otherModsRegisterEntries() {
        String hook = "test.registered";
        String mixin = "com.example.registered.mixin.RegisteredMixin";
        List<String> merged = List.of("wrapOperation$zza000$registered$skipSearch");
        assertNull(KnownMixins.find(hook, mixin, merged));
        KnownMixins.register(new KnownMixins.Entry("registered", hook, mixin, Set.of("skipSearch"), "test"), () -> true);
        assertNotNull(KnownMixins.find(hook, mixin, merged));
        assertNull(KnownMixins.find(hook, mixin, List.of("wrapOperation$zza000$registered$somethingNew")));
        assertTrue(CompatAdapters.ready(hook, mixin));
    }

    @Test
    void inspectionSeesHandlersAndNestedWrappers() {
        ClassNode target = new ClassNode();
        target.name = TARGET;
        MethodNode ownHandler = merged("handler$zzc000$generatoraccelerator2$ga2$buildSurface", "()V", OWN + "mixin.surface.SurfaceSystemMixin");
        MethodNode pillars = merged("handler$zza000$natures_spirit$injectPillars", "()V", NaturesSpiritMixins.SURFACE);
        MethodNode inner = merged("wrapOperation$zzb000$other$inner", "()Z", OTHER);
        MethodNode bridge = new MethodNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, "mixinextras$bridge$is$3", "()Z", null, null);
        bridge.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, TARGET, inner.name, inner.desc, false));
        bridge.instructions.add(new InsnNode(Opcodes.IRETURN));
        MethodNode build = new MethodNode(Opcodes.ACC_PUBLIC, "buildSurface", "()V", null, null);
        build.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, TARGET, ownHandler.name, ownHandler.desc, false));
        build.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, TARGET, pillars.name, pillars.desc, false));
        Handle metafactory = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
            false);
        build.instructions.add(new InvokeDynamicInsnNode("call", "()Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;", metafactory,
            Type.getType("([Ljava/lang/Object;)Ljava/lang/Object;"), new Handle(Opcodes.H_INVOKESTATIC, TARGET, bridge.name, bridge.desc, false),
            Type.getType("([Ljava/lang/Object;)Ljava/lang/Object;")));
        build.instructions.add(new InsnNode(Opcodes.RETURN));
        target.methods = new ArrayList<>(List.of(build, ownHandler, pillars, inner, bridge));

        List<MergedMethods.Change> changes = MergedMethods.foreignCalls(target, List.of("buildSurface"), List.of(), MergedMethods.Mode.REPLACE, List.of(), OWN);
        assertEquals(2, changes.size(), changes.toString());
        assertEquals(NaturesSpiritMixins.SURFACE, changes.get(0).mixin());
        assertEquals(1, changes.get(0).at());
        // the wrapper inside the operation's bridge counts at the operation
        assertEquals(OTHER, changes.get(1).mixin());
        assertEquals(2, changes.get(1).at());
        assertTrue(changes.get(1).method().startsWith(inner.name));
    }

    private static MethodNode merged(String name, String desc, String mixin) {
        MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE, name, desc, null, null);
        AnnotationNode a = new AnnotationNode("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;");
        a.values = new ArrayList<>(List.of("mixin", mixin));
        m.visibleAnnotations = new ArrayList<>(List.of(a));
        m.instructions.add(new InsnNode(desc.endsWith("V") ? Opcodes.RETURN : Opcodes.ICONST_0));
        return m;
    }
}
