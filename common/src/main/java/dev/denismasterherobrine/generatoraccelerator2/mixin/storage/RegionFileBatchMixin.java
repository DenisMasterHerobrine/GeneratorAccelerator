package dev.denismasterherobrine.generatoraccelerator2.mixin.storage;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.storage.WriteBatches;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import javax.annotation.Nullable;
import net.minecraft.world.level.chunk.storage.RegionBitmap;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A region file whose saves are written in a group ({@link WriteBatches}). While the file is part of a group, {@code write}
 * runs as vanilla's, and three of its calls wait for the group's end: the write of the chunk's bytes, the header write, and
 * the release of the chunk's old sectors. The commit waits too ({@code RegionFileExternalMixin}). Applied late so the mixin
 * plugin sees other mods' changes (hook {@code storage.writeBatches}).
 */
@Mixin(value = RegionFile.class, priority = 5000)
public abstract class RegionFileBatchMixin implements WriteBatches.File {
    @Shadow @Final private FileChannel file;
    @Shadow @Final private ByteBuffer header;
    @Shadow @Final protected RegionBitmap usedSectors;

    @Shadow
    private void writeHeader() throws IOException {
        throw new AssertionError();
    }

    @Unique
    private WriteBatches.Deferred ga2$deferred;

    @WrapOperation(method = "write(Lnet/minecraft/world/level/ChunkPos;Ljava/nio/ByteBuffer;)V", at = @At(value = "INVOKE",
        target = "Ljava/nio/channels/FileChannel;write(Ljava/nio/ByteBuffer;J)I"), require = 0)
    private int ga2$gather(FileChannel channel, ByteBuffer data, long position, Operation<Integer> original) throws IOException {
        WriteBatches.Deferred deferred = this.ga2$deferred;
        return deferred == null ? original.call(channel, data, position) : deferred.gather(data, position);
    }

    @WrapOperation(method = "write(Lnet/minecraft/world/level/ChunkPos;Ljava/nio/ByteBuffer;)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/storage/RegionFile;writeHeader()V"), require = 0)
    private void ga2$headerLater(RegionFile self, Operation<Void> original) {
        WriteBatches.Deferred deferred = this.ga2$deferred;
        if (deferred == null) {
            original.call(self);
        } else {
            deferred.headerLater();
        }
    }

    @WrapOperation(method = "write(Lnet/minecraft/world/level/ChunkPos;Ljava/nio/ByteBuffer;)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/level/chunk/storage/RegionBitmap;free(II)V"), require = 0)
    private void ga2$freeLater(RegionBitmap sectors, int from, int count, Operation<Void> original) {
        WriteBatches.Deferred deferred = this.ga2$deferred;
        if (deferred == null) {
            original.call(sectors, from, count);
        } else {
            deferred.freeLater(from, count);
        }
    }

    /** A group never leaves a file open, but a file closed with writes waiting gets them first. */
    @Inject(method = "close", at = @At("HEAD"))
    private void ga2$finishGroup(CallbackInfo ci) {
        WriteBatches.Deferred deferred = this.ga2$deferred;
        if (deferred != null) {
            deferred.finish();
        }
    }

    @Override
    @Nullable
    public WriteBatches.Deferred ga2$deferred() {
        return this.ga2$deferred;
    }

    @Override
    public void ga2$setDeferred(@Nullable WriteBatches.Deferred deferred) {
        this.ga2$deferred = deferred;
    }

    @Override
    public FileChannel ga2$batchChannel() {
        return this.file;
    }

    @Override
    public ByteBuffer ga2$headerBuffer() {
        return this.header;
    }

    @Override
    public void ga2$writeHeaderNow() throws IOException {
        this.writeHeader();
    }

    @Override
    public void ga2$freeSectors(int from, int count) {
        this.usedSectors.free(from, count);
    }
}
