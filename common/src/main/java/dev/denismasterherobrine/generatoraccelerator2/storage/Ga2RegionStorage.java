package dev.denismasterherobrine.generatoraccelerator2.storage;

import java.io.IOException;
import javax.annotation.Nullable;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import org.slf4j.Logger;

/** What {@code RegionFileStorageMixin} adds to a region storage. */
public interface Ga2RegionStorage {
    /** The chunk compression results of the storage. */
    Precompress ga2$precompress();

    /**
     * {@code RegionFileStorage.read} up to the parse. Returns an {@code Optional<CompoundTag>} when the answer is known:
     * no chunk there, or a chunk in an external file, which is parsed here. Otherwise returns a
     * {@link ParallelRead.Unparsed} holding the chunk's bytes.
     */
    Object ga2$readRaw(ChunkPos pos) throws IOException;

    /** Starts a group of saves ({@link WriteBatches}). On the storage's IO thread, and ended by {@link #ga2$endBatch} in the same task. */
    WriteBatches.Batch ga2$beginBatch();

    /** Ends the group: its region files are written and each of its saves is answered. */
    void ga2$endBatch(Logger logger);

    /** {@code RegionFileStorage.write}. */
    void ga2$store(ChunkPos pos, @Nullable CompoundTag tag) throws IOException;
}
