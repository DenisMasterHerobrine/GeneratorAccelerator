package dev.denismasterherobrine.generatoraccelerator2.compat.structuregel;

import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.structure.TemplatePlacement;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Leaves to vanilla's {@code processBlockInfos} the template placements Structure Gel's change acts on
 * ({@link StructureGelMixins#TEMPLATE}): natural placements with a state modifier, or with one of its gel blocks in the list.
 */
public final class StructureGelTemplates {
    private StructureGelTemplates() {}

    public static void register() {
        CompatAdapters.register(HookTargets.STRUCTURE_TEMPLATE_CLIP, StructureGelMixins.TEMPLATE, StructureGelTemplates::setUp);
    }

    private static boolean setUp() {
        Class<?> data = Reflect.type("com.legacy.structure_gel.core.capability.misc.StructureSettingsData");
        Class<?> modifier = Reflect.type("com.legacy.structure_gel.api.structure.base.IModifyState");
        if (data == null || modifier == null) {
            return false;
        }
        // the tag Structure Gel's own change looks for
        TagKey<Block> gel = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(StructureGelMixins.MOD_ID, "gel"));
        MethodHandle natural;
        MethodHandle stateModifier;
        Object noop;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            natural = lookup.findVirtual(data, "structure_gel$isNatural", MethodType.methodType(boolean.class))
                .asType(MethodType.methodType(boolean.class, Object.class));
            stateModifier = lookup.findVirtual(data, "structure_gel$getStateModifier", MethodType.methodType(modifier))
                .asType(MethodType.methodType(Object.class, Object.class));
            noop = modifier.getField("NOOP").get(null);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
        TemplatePlacement.keepVanilla((settings, blocks) -> {
            if (!data.isInstance(settings)) {
                return false;
            }
            try {
                if (!(boolean) natural.invokeExact((Object) settings)) {
                    return false;
                }
                if ((Object) stateModifier.invokeExact((Object) settings) != noop) {
                    return true;
                }
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
            for (StructureTemplate.StructureBlockInfo info : blocks) {
                if (info.state().is(gel)) {
                    return true;
                }
            }
            return false;
        });
        return true;
    }
}
