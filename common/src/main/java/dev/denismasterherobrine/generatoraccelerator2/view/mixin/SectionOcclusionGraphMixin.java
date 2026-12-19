package dev.denismasterherobrine.generatoraccelerator2.view.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.denismasterherobrine.generatoraccelerator2.chunkload.ChunkLoadStats;
import dev.denismasterherobrine.generatoraccelerator2.view.RenderThreads;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.TracingExecutor;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Full rebuilds of the section occlusion graph run on their own thread ({@link RenderThreads#graph}). Vanilla's rebuild reads
 * the live camera's block position on the worker. Here it reads the position the rebuild was scheduled with, as it already does
 * for the camera's exact position.
 *
 * <p>The sections at the view's edge are kept when a rebuilt graph is shown. A rebuild only reaches the sections within the
 * view distance of the camera it started from. Meanwhile the graph shown grows as sections are meshed and chunks arrive,
 * and it measures the view distance from the current camera. So when the camera moved during the rebuild, the graph shown
 * holds a strip of new sections ahead that the rebuild could not reach. Vanilla drops that strip with the old graph. The
 * strip then stays hidden until a later rebuild reaches it, and new chunks blink at the edge while the camera moves. Here
 * the rebuilt graph takes over the old graph's sections in that strip, and the graph grows on from them as vanilla grows
 * it. Inside the rebuild's own view distance the rebuild decides alone, as in vanilla. A section kept that the camera
 * cannot see is drawn behind the terrain in front of it, so the image stays the same.
 */
@Mixin(SectionOcclusionGraph.class)
public abstract class SectionOcclusionGraphMixin {
    @Shadow @Final private AtomicReference<SectionOcclusionGraph.GraphState> currentGraph;
    @Shadow @Final private AtomicBoolean needsFrustumUpdate;
    @Shadow private @Nullable ViewArea viewArea;

    @Unique
    private Vec3 ga2$position;
    @Unique
    private BlockPos ga2$block;
    /** The graph shown and grown by the render thread. Render thread only. */
    @Unique
    private SectionOcclusionGraph.GraphState ga2$shown;
    /** The loaded sections without blocks, as the last update got them. Render thread only. */
    @Unique
    private LongOpenHashSet ga2$emptySections;
    /** The last rebuilt graph and the camera position it started from. Written by the graph thread, position first. */
    @Unique
    private volatile Vec3 ga2$landedAt;
    @Unique
    private volatile SectionOcclusionGraph.GraphState ga2$landed;

    @Inject(method = "scheduleFullUpdate", require = 0, at = @At("HEAD"))
    private void ga2$snapshotCamera(boolean smartCull, Camera camera, Vec3 cameraPos, LongOpenHashSet loadedEmptySections, CallbackInfo ci) {
        this.ga2$position = cameraPos;
        this.ga2$block = camera.blockPosition().immutable();
    }

    @WrapOperation(method = "scheduleFullUpdate", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/util/Util;backgroundExecutor()Lnet/minecraft/TracingExecutor;"))
    private TracingExecutor ga2$graphExecutor(Operation<TracingExecutor> original) {
        return RenderThreads.graph(original.call());
    }

    /** Times the rebuild and records the graph it made with its camera. */
    @WrapOperation(method = "scheduleFullUpdate", require = 0, at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/CompletableFuture;runAsync(Ljava/lang/Runnable;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Void> ga2$rebuild(Runnable task, Executor executor, Operation<CompletableFuture<Void>> original) {
        Vec3 position = this.ga2$position;
        Runnable rebuild = () -> {
            long start = System.nanoTime();
            task.run();
            ChunkLoadStats.GRAPH_REBUILD.record(System.nanoTime() - start);
            this.ga2$landedAt = position;
            this.ga2$landed = this.currentGraph.get();
        };
        return original.call(rebuild, executor);
    }

    @WrapOperation(method = "initializeQueueForFullUpdate", require = 0, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/Camera;blockPosition()Lnet/minecraft/core/BlockPos;"))
    private BlockPos ga2$scheduledBlock(Camera camera, Operation<BlockPos> original) {
        BlockPos block = this.ga2$block;
        return block != null ? block : original.call(camera);
    }

    /** A new view area starts from an empty graph. Nothing is kept from the old area. */
    @Inject(method = "waitAndReset", require = 0, at = @At("RETURN"))
    private void ga2$reset(@Nullable ViewArea area, CallbackInfo ci) {
        this.ga2$landed = null;
        this.ga2$shown = this.currentGraph.get();
    }

    @Inject(method = "update", require = 0, at = @At("HEAD"))
    private void ga2$beforeUpdate(boolean smartCull, Camera camera, Frustum frustum, List<SectionRenderDispatcher.RenderSection> visibleSections,
                                  LongOpenHashSet loadedEmptySections, CallbackInfo ci) {
        this.ga2$emptySections = loadedEmptySections;
        this.ga2$keepEdge(camera.position());
    }

    @Inject(method = "addSectionsInFrustum", require = 0, at = @At("HEAD"))
    private void ga2$beforeFrustum(Frustum frustum, List<SectionRenderDispatcher.RenderSection> visibleSections,
                                   List<SectionRenderDispatcher.RenderSection> nearbyVisibleSections, CallbackInfo ci) {
        this.ga2$keepEdge(Minecraft.getInstance().gameRenderer.getMainCamera().position());
    }

    /**
     * On the render thread, before the graph is grown or read. Once a rebuilt graph replaced the one shown, it takes over the
     * old graph's sections in chunks beyond the rebuild's view distance and within the current camera's.
     */
    @Unique
    private void ga2$keepEdge(Vec3 camera) {
        SectionOcclusionGraph.GraphState now = this.currentGraph.get();
        SectionOcclusionGraph.GraphState old = this.ga2$shown;
        if (now == old || now != this.ga2$landed) {
            // the same graph, or the graph thread is still recording the rebuild's camera
            return;
        }
        this.ga2$shown = now;
        Vec3 builtAt = this.ga2$landedAt;
        ViewArea area = this.viewArea;
        if (old == null || now == null || builtAt == null || area == null) {
            return;
        }
        int bx = SectionPos.blockToSectionCoord(Mth.floor(builtAt.x));
        int bz = SectionPos.blockToSectionCoord(Mth.floor(builtAt.z));
        int cx = SectionPos.blockToSectionCoord(Mth.floor(camera.x));
        int cz = SectionPos.blockToSectionCoord(Mth.floor(camera.z));
        long travel = Math.round(Math.sqrt(Mth.square(camera.x - builtAt.x) + Mth.square(camera.z - builtAt.z)));
        if (!RenderThreads.KEEP_EDGE || (bx == cx && bz == cz)) {
            ChunkLoadStats.graphShown(travel, 0);
            return;
        }
        int distance = area.getViewDistance();
        int kept = 0;
        for (int x = cx - distance; x <= cx + distance; x++) {
            for (int z = cz - distance; z <= cz + distance; z++) {
                if (ga2$edge(bx, bz, cx, cz, distance, x, z)) {
                    kept += this.ga2$keepChunk(area, old.storage(), now, x, z);
                }
            }
        }
        ChunkLoadStats.graphShown(travel, kept);
        if (kept > 0) {
            this.needsFrustumUpdate.set(true);
        }
    }

    /**
     * Takes over the old graph's sections of one chunk and returns their number. The section tree has a fixed box, and a
     * section outside it would replace another one ({@link RenderThreads#treeDistance} makes the room).
     */
    @Unique
    private int ga2$keepChunk(ViewArea area, SectionOcclusionGraph.GraphStorage from, SectionOcclusionGraph.GraphState now, int x, int z) {
        SectionOcclusionGraph.GraphStorage to = now.storage();
        BoundingBox box = to.sectionTree.root.boundingBox;
        int blockX = SectionPos.sectionToBlockCoord(x);
        int blockZ = SectionPos.sectionToBlockCoord(z);
        if (blockX < box.minX() || blockX > box.maxX() || blockZ < box.minZ() || blockZ > box.maxZ()) {
            return 0;
        }
        LevelHeightAccessor height = area.getLevelHeightAccessor();
        int lowest = Math.max(height.getMinSectionY(), SectionPos.blockToSectionCoord(box.minY()));
        int highest = Math.min(height.getMaxSectionY(), SectionPos.blockToSectionCoord(box.maxY()));
        List<SectionRenderDispatcher.RenderSection> sections = new ArrayList<>();
        for (int y = lowest; y <= highest; y++) {
            SectionRenderDispatcher.RenderSection section = area.getRenderSection(SectionPos.asLong(x, y, z));
            if (section == null) {
                continue;
            }
            SectionOcclusionGraph.Node node = from.sectionToNodeMap.get(section);
            if (node != null && to.sectionToNodeMap.get(section) == null) {
                to.sectionToNodeMap.put(section, node);
                sections.add(section);
            }
        }
        if (sections.isEmpty()) {
            return 0;
        }
        if (!sections.getFirst().hasAllNeighbors()) {
            // released when the neighbors arrive, as in a rebuild
            to.chunksWaitingForNeighbors.computeIfAbsent(ChunkPos.pack(x, z), chunk -> new ArrayList<>()).addAll(sections);
            return sections.size();
        }
        LongOpenHashSet empty = this.ga2$emptySections;
        for (SectionRenderDispatcher.RenderSection section : sections) {
            if (empty == null || !empty.contains(section.getSectionNode())) {
                to.sectionTree.add(section);
            }
        }
        // grown on from the current camera, as for a section just meshed
        now.events().sectionsToPropagateFrom().addAll(sections);
        return sections.size();
    }

    /** Whether the chunk is beyond the view distance of the rebuild's camera and within the current camera's. */
    @Unique
    private static boolean ga2$edge(int bx, int bz, int cx, int cz, int distance, int x, int z) {
        return !ChunkTrackingView.isInViewDistance(bx, bz, distance, x, z) && ChunkTrackingView.isInViewDistance(cx, cz, distance, x, z);
    }
}
