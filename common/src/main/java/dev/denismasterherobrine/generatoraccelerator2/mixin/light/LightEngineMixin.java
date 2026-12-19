package dev.denismasterherobrine.generatoraccelerator2.mixin.light;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.denismasterherobrine.generatoraccelerator2.light.FastLight;
import dev.denismasterherobrine.generatoraccelerator2.light.Ga2LightEngine;
import dev.denismasterherobrine.generatoraccelerator2.light.Ga2LightStorage;
import dev.denismasterherobrine.generatoraccelerator2.light.Ga2Propagator;
import dev.denismasterherobrine.generatoraccelerator2.light.LightQueue;
import dev.denismasterherobrine.generatoraccelerator2.light.LightSectionSync;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import net.minecraft.core.SectionPos;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Chunk lookup, block state reads and shape occlusion of the light engine ({@link FastLight}).
 *
 * <p>The chunk cache has {@link FastLight#CHUNK_SLOTS} direct-mapped slots. Vanilla caches only the last two chunks. As
 * in vanilla, the cache also remembers chunks that were not there. It is emptied where vanilla empties its own cache,
 * after every batch of updates. Each slot also records how the chunk's class reads a block state, so a read goes
 * straight to the section.
 */
@Mixin(value = LightEngine.class, priority = 5000)
public abstract class LightEngineMixin implements Ga2LightEngine {
    @Shadow @Final protected LightChunkGetter chunkSource;
    @Shadow @Final protected LayerLightSectionStorage<?> storage;

    @Shadow @Final private LongArrayFIFOQueue increaseQueue;

    @Shadow
    protected abstract int getOpacity(BlockState state);

    @Shadow
    protected abstract boolean shapeOccludes(BlockState from, BlockState to, Direction direction);

    @Shadow
    protected abstract void enqueueIncrease(long pos, long entry);

    @Unique private final long[] ga2$chunkKeys = ga2$emptyKeys();
    @Unique private final LightChunk[] ga2$chunks = new LightChunk[FastLight.CHUNK_SLOTS];
    @Unique private final byte[] ga2$kinds = new byte[FastLight.CHUNK_SLOTS];
    @Unique private final LevelChunkSection[][] ga2$sections = new LevelChunkSection[FastLight.CHUNK_SLOTS][];
    @Unique private final int[] ga2$minY = new int[FastLight.CHUNK_SLOTS];
    /** Another mod's handled change acts in this engine's level for the current batch ({@link FastLight#vetoed}). */
    @Unique private volatile boolean ga2$vetoed;

    /** Asks the vetoes once per batch. */
    @Inject(method = "runLightUpdates", at = @At("HEAD"))
    private void ga2$askVetoes(CallbackInfoReturnable<Integer> cir) {
        this.ga2$vetoed = FastLight.vetoed(this.chunkSource);
    }

    @Override
    public boolean ga2$fast() {
        return FastLight.on && !this.ga2$vetoed;
    }

    @Unique
    private static long[] ga2$emptyKeys() {
        long[] keys = new long[FastLight.CHUNK_SLOTS];
        Arrays.fill(keys, ChunkPos.INVALID_CHUNK_POS);
        return keys;
    }

    /**
     * The increase and decrease queues keep their arrays from batch to batch ({@link LightQueue}). Not a redirect: that would push out
     * ByePregen's redirects of the same two constructors, and the game would not start with its light engine on.
     */
    @ModifyExpressionValue(method = "<init>", require = 0,
        at = @At(value = "NEW", target = "()Lit/unimi/dsi/fastutil/longs/LongArrayFIFOQueue;"))
    private LongArrayFIFOQueue ga2$lightQueue(LongArrayFIFOQueue vanilla) {
        return new LightQueue();
    }

    @Inject(method = "getChunk", at = @At("HEAD"), cancellable = true)
    private void ga2$getChunk(int chunkX, int chunkZ, CallbackInfoReturnable<LightChunk> cir) {
        if (FastLight.on) {
            cir.setReturnValue(this.ga2$chunks[this.ga2$slot(chunkX, chunkZ)]);
        }
    }

    /** Returns the chunk's slot. If the slot holds a different chunk, loads this chunk into it first. */
    @Unique
    private int ga2$slot(int chunkX, int chunkZ) {
        long key = ChunkPos.pack(chunkX, chunkZ);
        int slot = FastLight.chunkSlot(chunkX, chunkZ);
        if (this.ga2$chunkKeys[slot] != key) {
            LightChunk chunk = this.chunkSource.getChunkForLighting(chunkX, chunkZ);
            this.ga2$chunkKeys[slot] = key;
            this.ga2$chunks[slot] = chunk;
            byte kind = chunk == null ? FastLight.KIND_OTHER : FastLight.kindOf(chunk);
            this.ga2$kinds[slot] = kind;
            if (kind != FastLight.KIND_OTHER) {
                this.ga2$sections[slot] = FastLight.sectionsOf(chunk);
                this.ga2$minY[slot] = chunk instanceof ImposterProtoChunk imposter
                    ? imposter.getWrapped().getMinY() : chunk.getMinY();
            } else {
                this.ga2$sections[slot] = null;
            }
        }
        return slot;
    }

    @Override
    public BlockState ga2$state(BlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        int slot = this.ga2$slot(x >> 4, z >> 4);
        LightChunk chunk = this.ga2$chunks[slot];
        byte kind = this.ga2$kinds[slot];
        if (chunk == null) {
            return Blocks.BEDROCK.defaultBlockState();
        } else if (kind == FastLight.KIND_OTHER) {
            return chunk.getBlockState(pos);
        }
        return FastLight.blockState(kind, this.ga2$sections[slot], this.ga2$minY[slot], x, pos.getY(), z);
    }

    @Override
    public LevelChunkSection ga2$blockSection(int x, int y, int z) {
        int slot = this.ga2$slot(x >> 4, z >> 4);
        if (this.ga2$chunks[slot] == null || this.ga2$kinds[slot] == FastLight.KIND_OTHER) {
            return null;
        }
        LevelChunkSection[] sections = this.ga2$sections[slot];
        int minY = this.ga2$minY[slot];
        int index = (y >> 4) - (minY >> 4);
        return y >= minY && index >= 0 && index < sections.length ? sections[index] : null;
    }

    @Inject(method = "getState", at = @At("HEAD"), cancellable = true)
    private void ga2$getState(BlockPos pos, CallbackInfoReturnable<BlockState> cir) {
        if (FastLight.on && !this.ga2$vetoed) {
            cir.setReturnValue(this.ga2$state(pos));
        }
    }

    @Inject(method = "clearChunkCache", at = @At("RETURN"))
    private void ga2$clearChunkCache(CallbackInfo ci) {
        if (this.ga2$chunkKeys != null) {
            Arrays.fill(this.ga2$chunkKeys, ChunkPos.INVALID_CHUNK_POS);
            Arrays.fill(this.ga2$chunks, null);
            Arrays.fill(this.ga2$sections, null);
        }
    }

    /**
     * True when neither block has an occlusion shape. Vanilla then uses {@code Shapes.empty()} for both without asking
     * the blocks, and {@code faceShapeOccludes} of two empty shapes is false.
     */
    @Unique
    private static boolean ga2$noShapes(BlockState from, BlockState to) {
        return (!from.canOcclude() || !from.useShapeForLightOcclusion()) && (!to.canOcclude() || !to.useShapeForLightOcclusion());
    }

    @Inject(method = "shapeOccludes", at = @At("HEAD"), cancellable = true)
    private void ga2$shapeOccludes(BlockState from, BlockState to, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        if (FastLight.on && ga2$noShapes(from, to)) {
            cir.setReturnValue(false);
        }
    }

    /**
     * Fast {@code propagateIncreases}. Runs vanilla's loop, but reads and writes the stored level through the fast
     * storage paths and calls the engine's fast {@code propagateIncrease} directly.
     */
    @Inject(method = "propagateIncreases", at = @At("HEAD"), cancellable = true)
    private void ga2$propagateIncreases(CallbackInfoReturnable<Integer> cir) {
        if (!FastLight.on || this.ga2$vetoed || !(this instanceof Ga2Propagator propagator)) {
            return;
        }
        int count;
        for (count = 0; !this.increaseQueue.isEmpty(); count++) {
            long pos = this.increaseQueue.dequeueLong();
            long entry = this.increaseQueue.dequeueLong();
            DataLayer layer = this.ga2$layer(SectionPos.blockToSection(pos));
            if (layer == null) {
                // A light source queued in a section that stores no light (LightSectionSync). Vanilla's getStoredLevel would throw
                // here, and the update's tasks would run and throw again on every next update.
                LightSectionSync.skipped((Object) this instanceof SkyLightEngine, pos);
                continue;
            }
            int stored = layer.get(BlockPos.getX(pos) & 15, BlockPos.getY(pos) & 15, BlockPos.getZ(pos) & 15);
            int level = LightEngine.QueueEntry.getFromLevel(entry);
            if (LightEngine.QueueEntry.isIncreaseFromEmission(entry) && stored < level) {
                this.ga2$setStoredLevel(pos, level);
                stored = level;
            }
            if (stored == level) {
                propagator.ga2$propagateIncrease(pos, entry, stored);
            }
        }
        cir.setReturnValue(count);
    }

    @Override
    public DataLayer ga2$layer(long sectionKey) {
        return ((Ga2LightStorage) this.storage).ga2$layer(sectionKey);
    }

    @Override
    public int ga2$opacity(BlockState state) {
        return this.getOpacity(state);
    }

    @Override
    public boolean ga2$occludes(BlockState fromState, BlockState toState, Direction direction) {
        return !ga2$noShapes(fromState, toState) && this.shapeOccludes(fromState, toState, direction);
    }

    @Override
    public void ga2$setStoredLevel(long pos, int level) {
        ((Ga2LightStorage) this.storage).ga2$setStoredLevel(pos, level);
    }

    @Override
    public void ga2$setStoredLevel(long pos, long sectionKey, int level) {
        ((Ga2LightStorage) this.storage).ga2$setStoredLevel(pos, sectionKey, level);
    }

    @Override
    public void ga2$enqueueIncrease(long pos, long entry) {
        this.enqueueIncrease(pos, entry);
    }

    @Override
    public LightChunkGetter ga2$chunkSource() {
        return this.chunkSource;
    }

    @Override
    public Ga2LightStorage ga2$storage() {
        return (Ga2LightStorage) this.storage;
    }
}
