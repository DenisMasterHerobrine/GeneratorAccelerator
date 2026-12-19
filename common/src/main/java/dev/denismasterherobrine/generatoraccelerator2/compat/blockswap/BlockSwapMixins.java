package dev.denismasterherobrine.generatoraccelerator2.compat.blockswap;

import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.KnownMixins;
import dev.denismasterherobrine.generatoraccelerator2.platform.Names;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Block Swap mixins that GA2 handles ({@link KnownMixins}). Contains no Minecraft types, because the mixin plugin reads it.
 */
public final class BlockSwapMixins {
    private BlockSwapMixins() {}

    public static final String MOD_ID = "blockswap";
    /** Writes the configured replacement instead of a swapped state, at the head of {@code LevelChunkSection.setBlockState} ({@code replaceState}). */
    public static final String SECTION = "corgitaco.blockswap.mixin.MixinChunkSection";
    /** Renames missing block ids in a section's palette before it is parsed, inside {@code ChunkSerializer.read} ({@code repairStates}). */
    public static final String SERIALIZER = "corgitaco.blockswap.mixin.MixinChunkSerializer";

    /** The signature GA2's section write calls Block Swap's head injection with (Mojang names, {@code state.SectionWriteHeads}). */
    private static final String HEAD_DESC = "(IIILnet/minecraft/world/level/block/state/BlockState;ZLorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;)V";

    /**
     * False when {@code target} has Block Swap's head injection with another signature than GA2's section write calls. GA2's body
     * replaces vanilla's, and with it the injection's call, so it then stays out.
     */
    public static boolean overwriteCallsFit(ClassNode target) {
        for (MethodNode m : target.methods) {
            if (m.name.endsWith("$replaceState") && !Names.mojangDesc(m.desc).equals(HEAD_DESC)) {
                return false;
            }
        }
        return true;
    }

    public static final List<KnownMixins.Entry> ENTRIES = List.of(
        new KnownMixins.Entry(MOD_ID, HookTargets.NOISE_SECTION_WRITES, SECTION, Set.of("replaceState"),
            "Block Swap still swaps its blocks. GA2 writes sections at once only where they hold no block Block Swap swaps."),
        new KnownMixins.Entry(MOD_ID, HookTargets.SECTION_WRITE, SECTION, Set.of("replaceState"),
            "Block Swap still swaps its blocks. GA2's own block write runs Block Swap's swap first, where vanilla's does."),
        new KnownMixins.Entry(MOD_ID, HookTargets.STORAGE_LOAD_PREP_UNCHANGED, SERIALIZER, Set.of("repairStates"),
            "Block Swap still repairs missing block ids in saved chunks. GA2 reads only the chunks it repairs the careful way."));
}
