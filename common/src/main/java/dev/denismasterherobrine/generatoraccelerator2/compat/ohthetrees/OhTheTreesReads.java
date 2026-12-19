package dev.denismasterherobrine.generatoraccelerator2.compat.ohthetrees;

import dev.denismasterherobrine.generatoraccelerator2.compat.ChunkLoadMixins;
import dev.denismasterherobrine.generatoraccelerator2.compat.CompatAdapters;
import dev.denismasterherobrine.generatoraccelerator2.compat.HookTargets;
import dev.denismasterherobrine.generatoraccelerator2.compat.Reflect;
import dev.denismasterherobrine.generatoraccelerator2.storage.ParallelRead;
import java.io.DataInput;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;

/**
 * Oh The Trees You'll Grow's chunk parse ({@link ChunkLoadMixins#OTTYG_REGION}, a redirect of {@code NbtIo.read} in
 * {@code RegionFileStorage.read}). GA2's parallel read calls the merged redirect where it would parse the tag itself.
 */
public final class OhTheTreesReads {
    private OhTheTreesReads() {}

    public static void register() {
        CompatAdapters.register(HookTargets.STORAGE_PARALLEL_READ, ChunkLoadMixins.OTTYG_REGION, OhTheTreesReads::setUp);
    }

    private static boolean setUp() {
        MethodHandle handler = Reflect.mergedMethod(RegionFileStorage.class, "$readSkippingLegacyTicks", false, CompoundTag.class, DataInput.class);
        if (handler == null) {
            return false;
        }
        return ParallelRead.parseWith((storage, in) -> {
            try {
                return (CompoundTag) handler.invoke(storage, in);
            } catch (IOException e) {
                throw e;
            } catch (Throwable t) {
                throw Reflect.unchecked(t);
            }
        });
    }
}
