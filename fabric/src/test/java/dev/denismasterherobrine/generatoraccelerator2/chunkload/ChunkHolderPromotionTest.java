package dev.denismasterherobrine.generatoraccelerator2.chunkload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkResult;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.entity.ChunkStatusUpdateListener;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

/** The last change of a chunk's status is the one the level hears last ({@code mixin.chunkload.ChunkHolderPromotionMixin}). */
class ChunkHolderPromotionTest {
    private final List<FullChunkStatus> heard = new ArrayList<>();
    private final Queue<Runnable> tasks = new ArrayDeque<>();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void queuedPromotionGivesWayToALaterDemotion() throws Exception {
        ChunkHolder holder = new ChunkHolder(new ChunkPos(3, 4), 45, LevelHeightAccessor.create(0, 16), null, (pos, level, newLevel, set) -> {}, (pos, border) -> List.of());
        // Fabric API's events take the level from here
        set(holder, "levelHeightAccessor", empty(ServerLevel.class));
        ChunkMap map = empty(ChunkMap.class);
        ChunkStatusUpdateListener hear = (pos, status) -> this.heard.add(status);
        set(map, "chunkStatusListener", hear);
        this.promote(holder, map, FullChunkStatus.FULL);
        assertEquals(1, this.tasks.size(), "the promotion waits for the server thread");
        this.demote(holder, map, FullChunkStatus.INACCESSIBLE);
        this.runTasks();
        assertEquals(List.of(FullChunkStatus.INACCESSIBLE), this.heard, "the chunk stays gone");

        this.heard.clear();
        this.promote(holder, map, FullChunkStatus.BLOCK_TICKING);
        this.runTasks();
        this.demote(holder, map, FullChunkStatus.FULL);
        this.promote(holder, map, FullChunkStatus.ENTITY_TICKING);
        this.runTasks();
        assertEquals(List.of(FullChunkStatus.BLOCK_TICKING, FullChunkStatus.FULL, FullChunkStatus.ENTITY_TICKING), this.heard, "later promotions count");
    }

    private void runTasks() {
        for (Runnable task; (task = this.tasks.poll()) != null; ) {
            task.run();
        }
    }

    private void promote(ChunkHolder holder, ChunkMap map, FullChunkStatus status) throws Exception {
        Method m = ChunkHolder.class.getDeclaredMethod("scheduleFullChunkPromotion", ChunkMap.class, CompletableFuture.class, Executor.class, FullChunkStatus.class);
        m.setAccessible(true);
        m.invoke(holder, map, CompletableFuture.completedFuture(ChunkResult.of(null)), (Executor) this.tasks::add, status);
    }

    private void demote(ChunkHolder holder, ChunkMap map, FullChunkStatus status) throws Exception {
        Method m = ChunkHolder.class.getDeclaredMethod("demoteFullChunk", ChunkMap.class, FullChunkStatus.class);
        m.setAccessible(true);
        m.invoke(holder, map, status);
    }

    /** An object without its constructor's work. */
    private static <T> T empty(Class<T> type) throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return type.cast(((Unsafe) theUnsafe.get(null)).allocateInstance(type));
    }

    private static void set(Object owner, String field, Object value) throws Exception {
        Field f = owner.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(owner, value);
    }
}
