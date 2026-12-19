package dev.denismasterherobrine.generatoraccelerator2.scheduling;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/**
 * Chunk-area locks for the chunk steps that run on the worker pool but touch more than their own chunk.
 *
 * <p>A step holds the chunks it reads and the chunks it writes, per dimension, as a readers-writer lock per chunk. No
 * two steps write the same chunk, and no step reads a chunk that another step writes. A FEATURES step writes its 3x3
 * and reads the square of {@link SchedulingConfig#featuresGuardRadius()} around its chunk. That square is the ring
 * around the step's writes that big features read. With the default radius 2, two decorations run side by side only
 * when neither writes into the 5x5 the other reads. They are then at least 4 chunks apart, so neither ever sees the
 * other half done. Until Oct 2026 the 5x5 squares themselves were exclusive. That kept decorations 5 chunks apart for
 * the same guarantee: at most one chunk in 25 decorating at a time instead of one in 16. INITIALIZE_LIGHT reads its
 * own chunk. It scans the chunk's blocks for sky light sources while a neighbour's decoration may write into the
 * chunk. Vanilla runs both steps on one thread.
 *
 * <p>Grants are all or nothing and never block. A request whose keys are not all free is parked. The release that
 * frees the keys grants the request on the releasing thread, which only dispatches the work. A holder never waits for
 * another lock, and every request is registered from the single worldgen thread, so there is no lock cycle.
 * Parked requests are retried on every release, the most urgent chunk first: by the chunk holder's queue level, then by
 * the lattice class most running decorations have ({@link #ALIGNED}), then by arrival. They are granted greedily. A later request may run before an earlier one it does not conflict with
 * right now. Each chunk decorates once, so nothing waits forever. Parked requests are indexed by the keys they need.
 * So a release retries only the requests that share a key with the released request. No other parked request can
 * have become grantable by that release. Running two conflicting steps one after the other, in either order, is
 * something vanilla's own scheduling can produce, so the result is a vanilla result.
 *
 * <p><b>Chunks read beyond the keys</b> ({@link #readFar}, Dec 2026). A decoration can read any chunk within 8 of its own
 * (vanilla hands a feature those chunks as they are). The guard radius covered the nearest ring of them up front, for every
 * decoration, read or not, and nothing covered the rest. A running decoration can now take a read key for such a chunk at the
 * moment it first reads it ({@link FarReads}). No decoration writes the chunk right then: the key is taken and held to the
 * decoration's end, so every decoration that writes the chunk runs wholly before the read or wholly after the reader. Or one
 * does: the reader waits until that decoration releases, and no further writer of the chunk starts meanwhile. The reader
 * then sees the writer's whole work, and the writer never saw the reader's chunks, which lie outside its own keys. With that,
 * the keys taken up front are the 3x3 alone and decorations run 3 chunks apart instead of 4: one chunk in 9 instead of one
 * in 16.
 *
 * <p>This is the one place a holder waits for another. A wait is refused when it would close a circle: the writer, or a
 * holder the writer waits for, waits for the reader in turn. Two decorations that each read into the other's writes have no
 * order in which both see the other whole. A reader that holds a placement lock of GA2's (a structure start's, a modded
 * feature's) does not wait either: the writer may need that lock. And a wait ends after {@link #FAR_WAIT_NANOS_MAX}, for
 * whatever else the writer may be stuck behind. In those cases the read goes ahead without its key and is counted
 * ({@link #FAR_UNGUARDED}). Before Dec 2026 every read beyond the guard radius went ahead that way, uncounted. A waiting
 * holder tells the worker pool, which runs another thread in its place, so holders that wait cannot use up the workers the
 * holders they wait for need.
 */
public final class AreaLocks {
    private static final Map<ServerLevel, AreaLocks> BY_LEVEL = Collections.synchronizedMap(new WeakHashMap<>());

    /** Read keys taken by running decorations for chunks beyond their own, and the decorations that took any. */
    public static final LongAdder FAR_KEYS = new LongAdder();
    public static final LongAdder FAR_DECORATIONS = new LongAdder();
    /** Far reads that waited for a decoration writing the chunk, and for how long. */
    public static final LongAdder FAR_WAITS = new LongAdder();
    public static final LongAdder FAR_WAIT_NANOS = new LongAdder();
    /** Far reads that went ahead without a key: a circle of waits, an interrupted wait, a holder already released. */
    public static final LongAdder FAR_UNGUARDED = new LongAdder();
    /** The longest a far read waits for a writer. A decoration takes a few milliseconds, the longest seen 370. */
    static final long FAR_WAIT_NANOS_MAX = 250_000_000L;

    /** Chunks a holder writes, each with its one writer, and how many holders read each chunk (a writer reads what it writes too). */
    private final Long2ObjectOpenHashMap<Request> writeHeld = new Long2ObjectOpenHashMap<>();
    private final Long2IntOpenHashMap readHeld = new Long2IntOpenHashMap();
    /** Chunks running decorations wait to read ({@link #readFar}), each with the number of waiters. No new writer takes one. */
    private final Long2IntOpenHashMap farWanted = new Long2IntOpenHashMap();
    /**
     * Parked requests by each chunk they read and each chunk they write. Releasing a writer of a chunk they read may let them
     * run. Releasing a reader of a chunk they write may too.
     */
    private final Long2ObjectOpenHashMap<ArrayList<Request>> waitingRead = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<ArrayList<Request>> waitingWrite = new Long2ObjectOpenHashMap<>();
    private int parkedCount;
    private long arrivals;
    /** Marks the candidates of one release (each is retried once). */
    private int visitStamp;
    private int holders;
    /** Occupancy over time in count-seconds (monitor): decorations and light initializations holding locks, requests parked. */
    private long statAt = System.nanoTime();
    private int decorations, initializations;
    private double decorationTime, initializationTime, parkedTime;

    private void account() {
        long now = System.nanoTime();
        double dt = (now - statAt) / 1e9;
        statAt = now;
        decorationTime += decorations * dt;
        initializationTime += initializations * dt;
        parkedTime += parkedCount * dt;
    }

    /**
     * Count-seconds so far over every level: decorations running under their locks, light initializations running, requests
     * parked. A bench divides the change over a pass by the pass's length to get the average number of each.
     */
    public static double[] occupancy() {
        double[] sum = new double[3];
        synchronized (BY_LEVEL) {
            for (AreaLocks locks : BY_LEVEL.values()) {
                synchronized (locks) {
                    locks.account();
                    sum[0] += locks.decorationTime;
                    sum[1] += locks.initializationTime;
                    sum[2] += locks.parkedTime;
                }
            }
        }
        return sum;
    }

    public static AreaLocks of(ServerLevel level) {
        return BY_LEVEL.computeIfAbsent(level, l -> new AreaLocks());
    }

    /** The chunks a step reads and writes (every written chunk is among the read ones) and what to do once a parked request is granted. */
    public static final class Request {
        final long[] read;
        final long[] write;
        /** A decoration (else a light initialization), for the occupancy counts. */
        final boolean decoration;
        /** The chunk holder's queue level when the request was made (lower runs first). */
        final int level;
        /** The chunk's lattice class ({@link #ALIGNED}). */
        final int lattice;
        /** Whether the step takes the chunks beyond its keys as it reads them ({@link FarReads}). Set before the request is made. */
        boolean onDemand;
        /** Chunks beyond {@link #read} this holder took a read key for while it ran (monitor). */
        LongArrayList far;
        /** The holder this one waits for, to read a chunk that one writes (monitor). */
        Request waitingFor;
        /** Opened at this holder's release, for the holders that wait for it (monitor). */
        CountDownLatch gate;
        /** Set at the release (monitor). */
        boolean released;
        Runnable onLateGrant;
        /** Arrival order (monitor), whether parked now, and the last release that retried it. */
        long seq;
        boolean parked;
        int visit;

        Request(long[] read, long[] write, boolean decoration, int level, int lattice) {
            this.read = read;
            this.write = write;
            this.decoration = decoration;
            this.level = level;
            this.lattice = lattice;
        }
    }

    /** FEATURES of {@code pos}: reads the square within {@code guardRadius} (at least the 3x3), writes the 3x3. */
    public static Request features(ChunkPos pos, int guardRadius, int level) {
        int radius = Math.max(1, guardRadius);
        return new Request(square(pos, radius), square(pos, 1), true, level, lattice(pos, radius + 2));
    }

    /** INITIALIZE_LIGHT of {@code pos}: reads the chunk itself. */
    public static Request single(ChunkPos pos, int level) {
        return new Request(new long[] { ChunkPos.pack(pos.x(), pos.z()) }, new long[0], false, level, -1);
    }

    /** The lattice class of a chunk for decorations that exclude each other within {@code period - 1} chunks: x and z each modulo the period. */
    private static int lattice(ChunkPos pos, int period) {
        int p = Math.min(period, LATTICE_SIDE);
        return Math.floorMod(pos.x(), p) + Math.floorMod(pos.z(), p) * LATTICE_SIDE;
    }

    /**
     * Two decorations exclude each other when one writes a chunk the other holds: their chunks are at most the guard radius
     * plus 1 apart on both axes (3 with the radius 2, 2 with the 3x3 alone). The densest set that runs together is one lattice
     * class, x and z each the same modulo the radius plus 2: one chunk in 16, or one in 9. Granted greedily, the set that runs
     * is whatever the arrivals leave, as thin as one in 49 (one in 25). Chunky's order makes it thinner: consecutive chunks of
     * its curve fill a block, and those exclude each other. So at a release, among candidates of the same queue level, those
     * of the class most running decorations have go first. A candidate of another class still runs when nothing it conflicts
     * with is chosen first. Any order the locks allow is one vanilla's scheduling can produce.
     * {@code -Dgeneratoraccelerator2.locks.aligned=false} grants by level and arrival alone.
     */
    static final boolean ALIGNED = !"false".equals(System.getProperty("generatoraccelerator2.locks.aligned"));
    /** The largest lattice period: the guard radius is at most 3. */
    private static final int LATTICE_SIDE = 8;
    /** Running decorations per lattice class. */
    private final int[] runningByLattice = new int[LATTICE_SIDE * LATTICE_SIDE];

    private static long[] square(ChunkPos pos, int radius) {
        int side = 2 * radius + 1;
        long[] keys = new long[side * side];
        int i = 0;
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                keys[i++] = ChunkPos.pack(pos.x() + dx, pos.z() + dz);
            }
        }
        return keys;
    }

    /** True when nothing holds or waits for a lock (every request is registered by the worldgen thread). */
    public synchronized boolean idle() {
        return holders == 0 && parkedCount == 0;
    }

    /**
     * Takes every key of {@code request} now and returns true, or parks the request and returns false. A
     * parked request's {@code onLateGrant} runs once a release has granted it.
     */
    public boolean acquireOrPark(Request request, Runnable onLateGrant) {
        request.onLateGrant = onLateGrant;
        synchronized (this) {
            request.seq = arrivals++;
            if (take(request)) {
                return true;
            }
            park(request);
            return false;
        }
    }

    /** Indexes a request under every key it needs (caller holds the monitor). */
    private void park(Request request) {
        account();
        request.parked = true;
        parkedCount++;
        for (long key : request.read) {
            waitingRead.computeIfAbsent(key, k -> new ArrayList<>(4)).add(request);
        }
        for (long key : request.write) {
            waitingWrite.computeIfAbsent(key, k -> new ArrayList<>(4)).add(request);
        }
    }

    /** Takes a granted request out of the index (caller holds the monitor). */
    private void unpark(Request request) {
        account();
        request.parked = false;
        parkedCount--;
        unindex(waitingRead, request.read, request);
        unindex(waitingWrite, request.write, request);
    }

    private static void unindex(Long2ObjectOpenHashMap<ArrayList<Request>> index, long[] keys, Request request) {
        for (long key : keys) {
            ArrayList<Request> list = index.get(key);
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    if (list.get(i) == request) {
                        list.remove(i);
                        break;
                    }
                }
                if (list.isEmpty()) {
                    index.remove(key);
                }
            }
        }
    }

    /** Releases {@code request}'s keys, lets the holders through that wait for it, and dispatches every parked request that can now run. */
    public void release(Request request) {
        List<Request> granted = null;
        CountDownLatch gate;
        synchronized (this) {
            request.released = true;
            for (long key : request.read) {
                if (readHeld.addTo(key, -1) == 1) {
                    readHeld.remove(key);
                }
            }
            LongArrayList far = request.far;
            if (far != null) {
                for (int i = 0; i < far.size(); i++) {
                    long key = far.getLong(i);
                    if (readHeld.addTo(key, -1) == 1) {
                        readHeld.remove(key);
                    }
                }
            }
            for (long key : request.write) {
                writeHeld.remove(key);
            }
            gate = request.gate;
            request.gate = null;
            account();
            holders--;
            if (request.decoration) {
                decorations--;
                runningByLattice[request.lattice]--;
            } else {
                initializations--;
            }
            if (parkedCount > 0) {
                // a method of its own, so the JIT keeps the common release small
                granted = retryParked(request);
            }
        }
        if (gate != null) {
            gate.countDown();
        }
        dispatch(granted);
    }

    private static void dispatch(List<Request> granted) {
        if (granted != null) {
            for (Request p : granted) {
                p.onLateGrant.run();
            }
        }
    }

    /**
     * A running decoration is about to read a chunk beyond the ones it holds. Takes a read key for the chunk, held until the
     * decoration's release, and returns true. While another decoration writes the chunk, this waits for that one's release
     * first, if {@code mayWait}. Returns false when the read has to go ahead without a key: the chunk is being written and the
     * holder may not wait, waiting would close a circle of waiting holders, the wait took too long or was interrupted, or
     * {@code holder} holds nothing any more. Called by the decoration's own thread.
     */
    public boolean readFar(Request holder, long key, boolean mayWait) {
        boolean wanted = false;
        long waitStart = 0L;
        try {
            while (true) {
                CountDownLatch gate;
                List<Request> granted = null;
                boolean guarded = false;
                boolean decided = false;
                synchronized (this) {
                    holder.waitingFor = null;
                    Request writer = writeHeld.get(key);
                    if (holder.released) {
                        decided = true;
                    } else if (writer == null || writer == holder) {
                        if (writer == null && !holds(holder, key)) {
                            readHeld.addTo(key, 1);
                            if (holder.far == null) {
                                holder.far = new LongArrayList(4);
                                FAR_DECORATIONS.increment();
                            }
                            holder.far.add(key);
                            FAR_KEYS.increment();
                        }
                        guarded = true;
                        decided = true;
                    } else if (!mayWait || waitStart != 0L && System.nanoTime() - waitStart > FAR_WAIT_NANOS_MAX) {
                        decided = true;
                    } else {
                        for (Request r = writer; r != null; r = r.waitingFor) {
                            if (r == holder) {
                                decided = true;
                                break;
                            }
                        }
                    }
                    if (decided) {
                        if (wanted) {
                            wanted = false;
                            unwant(key);
                            if (!guarded) {
                                // writers of the chunk that were held back for this reader, which now takes no key
                                granted = retryWriters(key);
                            }
                        }
                        gate = null;
                    } else {
                        if (!wanted) {
                            wanted = true;
                            farWanted.addTo(key, 1);
                            FAR_WAITS.increment();
                            waitStart = System.nanoTime();
                        }
                        holder.waitingFor = writer;
                        gate = writer.gate;
                        if (gate == null) {
                            gate = writer.gate = new CountDownLatch(1);
                        }
                    }
                }
                if (decided) {
                    dispatch(granted);
                    if (!guarded) {
                        FAR_UNGUARDED.increment();
                    }
                    return guarded;
                }
                if (!await(gate, waitStart + FAR_WAIT_NANOS_MAX - System.nanoTime())) {
                    synchronized (this) {
                        holder.waitingFor = null;
                        wanted = false;
                        unwant(key);
                        granted = retryWriters(key);
                    }
                    dispatch(granted);
                    FAR_UNGUARDED.increment();
                    return false;
                }
            }
        } finally {
            if (waitStart != 0L) {
                FAR_WAIT_NANOS.add(System.nanoTime() - waitStart);
            }
        }
    }

    /** Whether {@code holder} already has a read key for the chunk (monitor). */
    private static boolean holds(Request holder, long key) {
        for (long k : holder.read) {
            if (k == key) {
                return true;
            }
        }
        return holder.far != null && holder.far.contains(key);
    }

    private void unwant(long key) {
        if (farWanted.addTo(key, -1) == 1) {
            farWanted.remove(key);
        }
    }

    /**
     * Waits for a holder's release, {@code nanos} at most: the caller looks again either way. The worker pool runs another thread
     * meanwhile. False when interrupted.
     */
    private static boolean await(CountDownLatch gate, long nanos) {
        try {
            ForkJoinPool.managedBlock(new ForkJoinPool.ManagedBlocker() {
                @Override
                public boolean block() throws InterruptedException {
                    gate.await(Math.max(1L, nanos), TimeUnit.NANOSECONDS);
                    return true;
                }

                @Override
                public boolean isReleasable() {
                    return gate.getCount() == 0;
                }
            });
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The parked requests that write {@code key} and can run now, holding their chunks, or null (monitor). */
    private List<Request> retryWriters(long key) {
        ArrayList<Request> list = waitingWrite.get(key);
        if (list == null || parkedCount == 0) {
            return null;
        }
        return grant(new ArrayList<>(list));
    }

    /**
     * The parked requests {@code request}'s release lets through, now holding their chunks, or null. Only requests that read a chunk
     * this request wrote, or write a chunk it read, can have become grantable. They are retried in order of urgency, then arrival.
     * Under this object's lock.
     */
    private List<Request> retryParked(Request request) {
        int stamp = ++visitStamp;
        ArrayList<Request> candidates = null;
        for (int s = 0; s < 3; s++) {
            Long2ObjectOpenHashMap<ArrayList<Request>> index = s == 0 ? waitingRead : waitingWrite;
            int n = s == 0 ? request.write.length : s == 1 ? request.read.length : request.far == null ? 0 : request.far.size();
            for (int k = 0; k < n; k++) {
                long key = s == 0 ? request.write[k] : s == 1 ? request.read[k] : request.far.getLong(k);
                ArrayList<Request> list = index.get(key);
                if (list != null) {
                    for (Request p : list) {
                        if (p.visit != stamp) {
                            p.visit = stamp;
                            if (candidates == null) {
                                candidates = new ArrayList<>();
                            }
                            candidates.add(p);
                        }
                    }
                }
            }
        }
        if (candidates == null) {
            return null;
        }
        return grant(candidates);
    }

    /** Takes the chunks of every candidate that can run now, the most urgent first, and returns those (monitor). */
    private List<Request> grant(ArrayList<Request> candidates) {
        List<Request> granted = null;
        int preferred = ALIGNED && candidates.size() > 1 ? preferredLattice() : -1;
        if (preferred >= 0) {
            candidates.sort((a, b) -> {
                if (a.level != b.level) {
                    return Integer.compare(a.level, b.level);
                }
                boolean pa = a.lattice == preferred;
                boolean pb = b.lattice == preferred;
                return pa != pb ? (pa ? -1 : 1) : Long.compare(a.seq, b.seq);
            });
        } else {
            candidates.sort((a, b) -> a.level != b.level ? Integer.compare(a.level, b.level) : Long.compare(a.seq, b.seq));
        }
        for (Request p : candidates) {
            if (p.parked && take(p)) {
                unpark(p);
                if (granted == null) {
                    granted = new ArrayList<>();
                }
                granted.add(p);
            }
        }
        return granted;
    }

    /**
     * Takes the request's chunks if no holder writes a chunk it reads, none reads a chunk it writes, and no running decoration
     * waits to read a chunk it writes (caller holds the monitor).
     */
    private boolean take(Request request) {
        for (long key : request.read) {
            if (writeHeld.containsKey(key)) {
                return false;
            }
        }
        boolean wanted = !farWanted.isEmpty();
        for (long key : request.write) {
            if (readHeld.containsKey(key) || wanted && farWanted.containsKey(key)) {
                return false;
            }
        }
        for (long key : request.read) {
            readHeld.addTo(key, 1);
        }
        for (long key : request.write) {
            writeHeld.put(key, request);
        }
        account();
        holders++;
        if (request.decoration) {
            decorations++;
            runningByLattice[request.lattice]++;
        } else {
            initializations++;
        }
        return true;
    }

    /** The lattice class most running decorations have, or -1 when none runs (caller holds the monitor). */
    private int preferredLattice() {
        int best = -1;
        int most = 0;
        for (int c = 0; c < runningByLattice.length; c++) {
            if (runningByLattice[c] > most) {
                most = runningByLattice[c];
                best = c;
            }
        }
        return best;
    }

    /** Requests holding locks and parked, for {@code /ga2 steps stats}. */
    public synchronized int[] counts() {
        return new int[] { holders, parkedCount };
    }

    /** The far reads' line of {@code /ga2 steps stats}. */
    public static String farStats() {
        long waits = FAR_WAITS.sum();
        return String.format(Locale.ROOT, "chunks beyond a decoration's 3x3: read keys taken as read %,d by %,d decorations; waited for a decoration "
                + "writing the chunk %,d times, avg %.2f ms; read without a key %,d", FAR_KEYS.sum(), FAR_DECORATIONS.sum(), waits,
            waits == 0 ? 0.0 : FAR_WAIT_NANOS.sum() / 1e6 / waits, FAR_UNGUARDED.sum());
    }

    public static int[] totals() {
        int[] sum = new int[2];
        synchronized (BY_LEVEL) {
            for (AreaLocks locks : BY_LEVEL.values()) {
                int[] c = locks.counts();
                sum[0] += c[0];
                sum[1] += c[1];
            }
        }
        return sum;
    }
}
