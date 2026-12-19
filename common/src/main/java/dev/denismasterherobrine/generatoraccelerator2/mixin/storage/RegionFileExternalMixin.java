package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import dev.denismasterherobrine.generatoraccelerator2.storage.ExternalChunks;
import dev.denismasterherobrine.generatoraccelerator2.storage.WriteBatches;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * A chunk write deletes the chunk's external file only when the folder holds it ({@link ExternalChunks}). The commit of a write
 * that fits the region file is vanilla's {@code Files.deleteIfExists} of that file. The commit of an oversized write moves the new
 * external file in place, and runs as before. Applied late so the mixin plugin sees other mods' changes (hook
 * {@code storage.externalFiles}).
 */
@Mixin(value = RegionFile.class, priority = 5000)
public abstract class RegionFileExternalMixin {
    @Shadow
    private Path getExternalChunkPath(ChunkPos pos) {
        throw new AssertionError();
    }

    @WrapOperation(method = "write(Lnet/minecraft/world/level/ChunkPos;Ljava/nio/ByteBuffer;)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/storage/RegionFile;writeToExternalFile(Ljava/nio/file/Path;Ljava/nio/ByteBuffer;)Lnet/minecraft/world/level/chunk/storage/RegionFile$CommitOp;"),
        require = 0)
    private RegionFile.CommitOp ga2$externalWrite(RegionFile file, Path path, ByteBuffer data, Operation<RegionFile.CommitOp> original,
                                                  @Share("ga2$external") LocalBooleanRef external) {
        external.set(true);
        ExternalChunks.created(path);
        return original.call(file, path, data);
    }

    @WrapOperation(method = "write(Lnet/minecraft/world/level/ChunkPos;Ljava/nio/ByteBuffer;)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/storage/RegionFile$CommitOp;run()V"), require = 0)
    private void ga2$commit(RegionFile.CommitOp commit, Operation<Void> original, @Local(argsOnly = true) ChunkPos pos,
                            @Share("ga2$external") LocalBooleanRef external) {
        WriteBatches.Deferred deferred = ((WriteBatches.File) this).ga2$deferred();
        if (deferred != null) {
            // the commit waits for the group's header write, as it waits for the chunk's own in vanilla
            deferred.commitLater(commit, getExternalChunkPath(pos), external.get());
            return;
        }
        if (external.get()) {
            original.call(commit);
            return;
        }
        Path file = getExternalChunkPath(pos);
        if (ExternalChunks.mayExist(file)) {
            long start = System.nanoTime();
            original.call(commit);
            ExternalChunks.deleted(file, System.nanoTime() - start);
        } else if (ExternalChunks.leftOut()) {
            // the folder holds no such file, so this runs only to time what the left-out deletes cost
            long start = System.nanoTime();
            original.call(commit);
            ExternalChunks.sampled(System.nanoTime() - start);
        }
    }

    @WrapOperation(method = "clear", at = @At(value = "INVOKE", target = "Ljava/nio/file/Files;deleteIfExists(Ljava/nio/file/Path;)Z"), require = 0)
    private boolean ga2$clearDelete(Path file, Operation<Boolean> original) {
        if (ExternalChunks.mayExist(file)) {
            long start = System.nanoTime();
            boolean deleted = original.call(file);
            ExternalChunks.deleted(file, System.nanoTime() - start);
            return deleted;
        }
        if (ExternalChunks.leftOut()) {
            long start = System.nanoTime();
            boolean deleted = original.call(file);
            ExternalChunks.sampled(System.nanoTime() - start);
            return deleted;
        }
        return false;
    }
}
