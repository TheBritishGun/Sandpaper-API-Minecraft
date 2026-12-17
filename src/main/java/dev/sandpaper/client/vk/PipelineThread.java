package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.ClientId;
import dev.sandpaper.api.vk.DescriptorLayout;
import dev.sandpaper.api.vk.PipelineId;
import dev.sandpaper.api.vk.PipelineResult;
import dev.sandpaper.api.vk.SpirvModule;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

// Workers build; the render thread admits requests.
final class PipelineThread {

    // Pending requests in total, unit: requests.
    private static final int MAX_PENDING_REQUESTS = 64;

    // Pending requests of one client, unit: requests.
    private static final int MAX_PENDING_PER_CLIENT = 8;

    // Pending or published entries of one client, unit: entries.
    private static final int MAX_ENTRIES_PER_CLIENT = 32;

    // Kept failed ids of one client, unit: ids.
    private static final int MAX_KEPT_FAILURES_PER_CLIENT = 32;

    // Cached failed build statuses, unit: entries.
    private static final int MAX_FAILED_STATUSES = 64;

    // Queued module bytes, unit: bytes, 16 MiB.
    private static final long MAX_QUEUED_SPIRV_BYTES = 16L * 1024L * 1024L;

    private static final int BUILDER_COUNT = 2;

    private static final long SLOW_JOIN_NANOS = TimeUnit.MILLISECONDS.toNanos(300L);

    private static final long JOIN_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(10L);

    private final PipelinePort port;

    private final LongSupplier generation;

    private final Predicate<ClientId> registered;

    private final long waitNanos;

    private final Consumer<String> log;

    final Thread[] workers = new Thread[BUILDER_COUNT];

    private final AtomicInteger running = new AtomicInteger(BUILDER_COUNT);

    private final List<CacheCleanup> cacheCleanup = new ArrayList<>();

    // Disk writes, run by the last builder after device calls.
    private final List<Runnable> cacheWrites = new ArrayList<>();

    private volatile boolean deviceCallsDone;

    // Protects publication, shared builds and their reference counts.
    private final Object lifetime = new Object();

    // Guards the admission counters; held only for arithmetic.
    private final Object counts = new Object();

    // Pending requests and active keys share the lifetime lock.
    private final ArrayDeque<Request> queue = new ArrayDeque<>(MAX_PENDING_REQUESTS);
    private final ArrayDeque<Work> deferred = new ArrayDeque<>();
    private final Set<BuildKey> active = new HashSet<>();

    private final ConcurrentHashMap<PipelineId, Entry> pipelines = new ConcurrentHashMap<>();

    // Published builds, guarded by lifetime.
    private final Map<BuildKey, Shared> shared = new HashMap<>();

    // Bounded build failures, guarded by lifetime.
    private final LinkedHashMap<BuildKey, BridgeStatus> failed = new LinkedHashMap<>(16, 0.75f, true);
    private void recordFailed(BuildKey key, BridgeStatus status) {
        failed.put(key, status);
        if (failed.size() > MAX_FAILED_STATUSES) {
            var it = failed.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private int pendingTotal;

    private long pendingSpirvBytes;

    private int liveBuilds;

    private final Map<ClientId, ClientCount> perClient = new IdentityHashMap<>();

    // Render thread only: retired pipelines with lifetime tags.
    private final ArrayDeque<Retired> retired = new ArrayDeque<>();

    // One stateless destroy gate for drain and close.
    private final CloseGate closeGate = new CloseGate();

    private volatile boolean closing;

    private volatile boolean lost;

    private volatile boolean closed;

    private boolean drained;

    // Pending id: NOT_READY placeholder; published id: shared build.
    record Entry(DescriptorLayout layout, PipelinePort.Build build, Shared shared) {
    }

    private static final class Request {
        final PipelineId id;
        final long generation;
        final byte[] words;
        final DescriptorLayout layout;
        Request(PipelineId id, long generation, byte[] words, DescriptorLayout layout) {
            this.id = id;
            this.generation = generation;
            this.words = words;
            this.layout = layout;
        }
        PipelineId id() { return id; }
        long generation() { return generation; }
        byte[] words() { return words; }
        DescriptorLayout layout() { return layout; }
    }

    private static final class Work {
        final Request request;
        final BuildKey key;
        Work(Request request, BuildKey key) {
            this.request = request;
            this.key = key;
        }
        Request request() { return request; }
        BuildKey key() { return key; }
    }

    private static final class CacheCleanup {
        final long generation;
        final Consumer<PipelinePort.BuildGate> action;
        CacheCleanup(long generation, Consumer<PipelinePort.BuildGate> action) {
            this.generation = generation;
            this.action = action;
        }
        long generation() { return generation; }
        Consumer<PipelinePort.BuildGate> action() { return action; }
    }

    private static final class Retired {
        final PipelinePort.Pipeline pipeline;
        final long tag;
        final long generation;
        final ClientId owner;
        Retired(PipelinePort.Pipeline pipeline, long tag, long generation, ClientId owner) {
            this.pipeline = pipeline;
            this.tag = tag;
            this.generation = generation;
            this.owner = owner;
        }
        PipelinePort.Pipeline pipeline() { return pipeline; }
        long tag() { return tag; }
        long generation() { return generation; }
        ClientId owner() { return owner; }
    }

    private static final class ClientCount {
        private int pending;
        private int entries;
        private final ArrayDeque<PipelineId> keptFailures = new ArrayDeque<>();
    }

    // One build per equal request set; refs under lifetime.
    static final class Shared {
        private final BuildKey key;
        private int refs;
        private PipelinePort.Build build;

        Shared(BuildKey key) {
            this.key = key;
        }
    }

    // Equal words and layout name one build.
    static final class BuildKey {
        private final long generation;
        private final DescriptorLayout layout;
        private final byte[] words;
        private final int hash;

        BuildKey(long generation, DescriptorLayout layout, byte[] words) {
            this.generation = generation;
            this.layout = layout;
            this.words = words;
            this.hash = 31 * (31 * Long.hashCode(generation) + layout.hashCode())
                    + Arrays.hashCode(words);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof BuildKey key && key.generation == generation
                    && key.layout.equals(layout) && Arrays.equals(key.words, words);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    PipelineThread(PipelinePort port, LongSupplier generation, Predicate<ClientId> registered,
            long waitMillis, Consumer<String> log) {
        this.port = Objects.requireNonNull(port, "port");
        this.generation = generation;
        this.registered = registered;
        this.waitNanos = TimeUnit.MILLISECONDS.toNanos(waitMillis);
        this.log = log;
        Arrays.setAll(workers, index -> {
            Thread worker = new Thread(this::run, "sandpaper-vk-pipeline");
            worker.setDaemon(true);
            return worker;
        });
    }

    void signal() {
        synchronized (lifetime) {
            lifetime.notifyAll();
        }
    }

    boolean workerAlive() {
        for (Thread worker : workers) {
            if (worker.isAlive()) {
                return true;
            }
        }
        return false;
    }

    int pipelineIds() {
        return pipelines.size();
    }

    int retiredPipelines() {
        return retired.size();
    }

    void start() {
        synchronized (lifetime) {
            if (!closing) {
                startWorkers();
            }
        }
    }

    // Builders that never started never exit.
    private void startWorkers() {
        int started = 0;
        try {
            for (Thread worker : workers) {
                worker.start();
                started++;
            }
        } finally {
            running.addAndGet(started - BUILDER_COUNT);
        }
    }

    boolean closing() {
        return closing;
    }

    boolean lost() {
        return lost;
    }

    PipelineResult enqueue(ClientId client, SpirvModule module, DescriptorLayout layout) {
        return enqueue(client, module, module.littleEndianWords(), layout);
    }

    // The caller passes its one clone of the module bytes.
    PipelineResult enqueue(ClientId client, SpirvModule module, byte[] words,
            DescriptorLayout layout) {
        synchronized (lifetime) {
            if (closing || gone()) {
                return new PipelineResult(BridgeStatus.DEVICE_LOST, null);
            }
            BridgeStatus admitted = admit(client, module.byteLength());
            if (admitted != BridgeStatus.OK) {
                return new PipelineResult(admitted, null);
            }
            PipelineId id = new PipelineId(client, false);
            pipelines.put(id, new Entry(layout, new PipelinePort.Build(BridgeStatus.NOT_READY, null),
                    null));
            queue.addLast(new Request(id, generation.getAsLong(), words, layout));
            lifetime.notifyAll();
            return new PipelineResult(BridgeStatus.OK, id);
        }
    }

    Entry entry(PipelineId pipeline) {
        return pipelines.get(pipeline);
    }

    boolean gone() {
        return lost || closed || port.deviceLost();
    }

    // Unit: requests queued and not yet taken.
    int pendingRequests() {
        synchronized (counts) {
            return pendingTotal;
        }
    }

    // Unit: bytes of those requests.
    long pendingBytes() {
        synchronized (counts) {
            return pendingSpirvBytes;
        }
    }

    // Unit: clients that hold admission counters.
    int countedClients() {
        synchronized (counts) {
            return perClient.size();
        }
    }

    // Unit: distinct published pipelines plus builds in progress.
    int livePipelines() {
        synchronized (counts) {
            return liveBuilds;
        }
    }

    // Counts invalid reference counts in the shared map.
    int emptyShares() {
        synchronized (lifetime) {
            int empty = 0;
            for (Shared one : shared.values()) {
                if (one.refs <= 0) {
                    empty++;
                }
            }
            return empty;
        }
    }

    // One admission point; a refusal changes nothing.
    private BridgeStatus admit(ClientId client, int bytes) {
        synchronized (counts) {
            ClientCount one = perClient.computeIfAbsent(client, key -> new ClientCount());
            if (pendingTotal >= MAX_PENDING_REQUESTS || one.pending >= MAX_PENDING_PER_CLIENT
                    || one.entries >= MAX_ENTRIES_PER_CLIENT
                    || liveBuilds >= PipelinePort.MAX_LIVE_PIPELINES) {
                return BridgeStatus.REJECTED_LIMIT;
            }
            if (pendingSpirvBytes + bytes > MAX_QUEUED_SPIRV_BYTES) {
                return BridgeStatus.REJECTED_BUDGET;
            }
            pendingTotal++;
            pendingSpirvBytes += bytes;
            liveBuilds++;
            one.pending++;
            one.entries++;
            return BridgeStatus.OK;
        }
    }

    private void taken(Request request) {
        synchronized (counts) {
            ClientCount one = perClient.get(request.id().owner());
            if (one != null) {
                one.pending--;
            }
            pendingTotal--;
            pendingSpirvBytes -= request.words().length;
        }
    }

    private void releaseLive() {
        synchronized (counts) {
            liveBuilds--;
        }
    }

    private void dropEntry(ClientId client) {
        synchronized (counts) {
            ClientCount one = perClient.get(client);
            if (one != null) {
                one.entries--;
            }
        }
    }

    private void forgetQueued(Request request) {
        pipelines.remove(request.id());
        synchronized (counts) {
            ClientCount one = perClient.get(request.id().owner());
            if (one != null) {
                one.pending--;
                one.entries--;
            }
            pendingTotal--;
            pendingSpirvBytes -= request.words().length;
            liveBuilds--;
        }
    }

    private void run() {
        try {
            Work work;
            while ((work = takeWork()) != null) {
                try {
                    buildOne(work.request(), work.key());
                } finally {
                    synchronized (lifetime) {
                        active.remove(work.key());
                        lifetime.notifyAll();
                    }
                }
            }
        } finally {
            if (running.decrementAndGet() == 0) {
                synchronized (lifetime) {
                    clearPending();
                }
                closeCaches();
            }
        }
    }

    private Work takeWork() {
        while (true) {
            Request request;
            synchronized (lifetime) {
                if (closing || gone()) {
                    return null;
                }
                Work ready = takeDeferred();
                if (ready != null) {
                    return ready;
                }
                request = queue.pollFirst();
                if (request == null) {
                    try {
                        lifetime.wait();
                    } catch (InterruptedException stray) {
                        // Only closing or device loss ends a builder.
                    }
                    continue;
                }
            }
            Work work = new Work(request, new BuildKey(request.generation(), request.layout(), request.words()));
            synchronized (lifetime) {
                if (closing || gone() || !pipelines.containsKey(request.id())) {
                    if (!drained) {
                        forgetQueued(request);
                    }
                } else if (active.add(work.key())) {
                    taken(request);
                    return work;
                } else {
                    deferred.addLast(work);
                }
            }
        }
    }

    private Work takeDeferred() {
        Iterator<Work> requests = deferred.iterator();
        while (requests.hasNext()) {
            Work work = requests.next();
            if (active.add(work.key())) {
                requests.remove();
                taken(work.request());
                return work;
            }
        }
        return null;
    }

    private void closeCaches() {
        for (CacheCleanup cleanup : cacheCleanup) {
            try {
                cleanup.action().accept(new CloseGate(cleanup.generation()));
            } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                logCacheFailure(failure);
            }
        }
        cacheCleanup.clear();
        deviceCallsDone = true;
        for (Runnable write : cacheWrites) {
            try {
                write.run();
            } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
                logCacheFailure(failure);
            }
        }
        cacheWrites.clear();
    }

    private void logCacheFailure(Throwable failure) {
        log.accept("PIPELINE_CACHE_CLOSE_FAILED=" + failure.getClass().getSimpleName());
    }

    private void buildOne(Request request, BuildKey key) {
        BridgeStatus ended = null;
        boolean make = false;
        PipelinePort.Pipeline orphan = null;
        synchronized (lifetime) {
            ended = failed.get(key);
            if (ended == null) {
                Shared share = shared.get(key);
                if (share != null && share.refs <= 0) {
                    BridgeStatus status = share.build == null
                            ? BridgeStatus.NOT_READY : share.build.status();
                    orphan = share.build == null ? null : share.build.pipeline();
                    shared.remove(key);
                    releaseLive();
                    share = null;
                    if (!publishable(request)) {
                        ended = status;
                    }
                }
                if (share != null) {
                    if (publishable(request)) {
                        share.refs++;
                        // Drop the joiner's admission before publication.
                        releaseLive();
                        pipelines.put(request.id(), new Entry(request.layout(), share.build, share));
                    } else {
                        ended = share.build.status();
                    }
                } else if (ended == null) {
                    make = true;
                }
            }
        }
        if (orphan != null) {
            releaseBuilt(orphan);
        }
        if (ended != null) {
            endRequest(request, ended);
        } else if (make) {
            buildNew(request, key);
        }
    }

    private void releaseBuilt(PipelinePort.Pipeline pipeline) {
        if (closeGate.mayDestroy()) {
            port.destroyPipeline(pipeline, closeGate);
        } else {
            port.releaseHostResources(pipeline);
        }
    }

    private void buildNew(Request request, BuildKey key) {
        PipelinePort.BuildGate gate = new WorkerGate(request);
        if (!gate.mayCreate()) {
            endRequest(request, null);
            return;
        }
        PipelinePort.Build build = buildSafe(request, gate);
        if (build.status() == BridgeStatus.DEVICE_LOST) {
            lost = true;
        }
        boolean published = false;
        synchronized (lifetime) {
            if (build.status() == BridgeStatus.OK && build.pipeline() != null
                    && publishable(request)) {
                Shared made = new Shared(key);
                made.build = build;
                made.refs = 1;
                shared.put(key, made);
                pipelines.put(request.id(), new Entry(request.layout(), build, made));
                published = true;
            }
        }
        if (published) {
            return;
        }
        if (build.pipeline() != null) {
            if (gate.mayDestroy()) {
                port.destroyPipeline(build.pipeline(), gate);
            } else {
                port.releaseHostResources(build.pipeline());
            }
        }
        if (build.status() == BridgeStatus.NOT_AVAILABLE && !build.transientFault() && gate.mayCreate()) {
            synchronized (lifetime) {
                recordFailed(key, build.status());
            }
        }
        endRequest(request, build.status());
    }

    private boolean publishable(Request request) {
        return !closing && !gone() && request.generation() == generation.getAsLong()
                && registered.test(request.id().owner()) && pipelines.containsKey(request.id());
    }

    // Records an unpublished request outcome.
    private void endRequest(Request request, BridgeStatus buildStatus) {
        synchronized (lifetime) {
            if (drained) {
                return;
            }
            PipelineId id = request.id();
            if (closing || gone() || buildStatus == BridgeStatus.DEVICE_LOST) {
                pipelines.computeIfPresent(id, (ignored, entry) -> new Entry(request.layout(),
                        new PipelinePort.Build(BridgeStatus.DEVICE_LOST, null), null));
            } else if (buildStatus != null && buildStatus != BridgeStatus.OK
                    && buildStatus != BridgeStatus.NOT_READY && request.generation() == generation.getAsLong()
                    && keepFailure(request, buildStatus)) {
                releaseLive();
                return;
            } else if (pipelines.remove(id) != null) {
                dropEntry(id.owner());
            }
            releaseLive();
        }
    }

    // Keeps the failure for a registered client.
    private boolean keepFailure(Request request, BridgeStatus status) {
        if (!registered.test(request.id().owner()) || pipelines.get(request.id()) == null) {
            return false;
        }
        pipelines.put(request.id(), new Entry(request.layout(),
                new PipelinePort.Build(status, null), null));
        moveToKept(request.id());
        return true;
    }

    // A kept failure frees its slot; oldest goes first.
    private void moveToKept(PipelineId id) {
        PipelineId oldest = null;
        synchronized (counts) {
            ClientCount one = perClient.get(id.owner());
            if (one != null) {
                one.entries--;
                one.keptFailures.addLast(id);
                if (one.keptFailures.size() > MAX_KEPT_FAILURES_PER_CLIENT) {
                    oldest = one.keptFailures.pollFirst();
                }
            }
        }
        if (oldest != null) {
            pipelines.remove(oldest);
        }
    }

    private void clearPending() {
        Request request;
        while ((request = queue.pollFirst()) != null) {
            forgetQueued(request);
        }
        Work work;
        while ((work = deferred.pollFirst()) != null) {
            forgetQueued(work.request());
        }
    }

    private PipelinePort.Build buildSafe(Request request, PipelinePort.BuildGate gate) {
        try {
            ByteBuffer words = ByteBuffer.wrap(request.words()).asReadOnlyBuffer();
            PipelinePort.Build build = port.build(words, request.layout(), gate);
            return build == null ? new PipelinePort.Build(BridgeStatus.NOT_AVAILABLE, null, true) : build;
        } catch (RuntimeException | LinkageError | OutOfMemoryError failure) {
            return new PipelinePort.Build(BridgeStatus.NOT_AVAILABLE, null, true);
        }
    }

    private final class WorkerGate implements PipelineCacheStore.Owner {
        private final Request request;

        WorkerGate(Request request) {
            this.request = request;
        }

        @Override
        public boolean mayCreate() {
            return publishable(request);
        }

        @Override
        public boolean mayDestroy() {
            return !gone() && request.generation() == generation.getAsLong();
        }

        @Override
        public void onCacheClose(Consumer<PipelinePort.BuildGate> cleanup) {
            synchronized (lifetime) {
                cacheCleanup.add(new CacheCleanup(request.generation(), cleanup));
            }
        }
    }

    long close() {
        synchronized (lifetime) {
            if (closing && !workerAlive()) {
                return 0L;
            }
            closing = true;
            lifetime.notifyAll();
        }
        long start = System.nanoTime();
        awaitWorkers(start);
        long elapsed = System.nanoTime() - start;
        if (elapsed > SLOW_JOIN_NANOS) {
            log.accept("PIPELINE_JOIN_MS=" + TimeUnit.NANOSECONDS.toMillis(elapsed));
        }
        return elapsed;
    }

    // Device calls and disk writes each get one full deadline.
    private void awaitWorkers(long start) {
        boolean interrupted = false;
        boolean writing = false;
        try {
            for (Thread worker : workers) {
                while (worker.isAlive()) {
                    if (!writing && deviceCallsDone) {
                        writing = true;
                        start = System.nanoTime();
                    }
                    long left = waitNanos - (System.nanoTime() - start);
                    if (left <= 0L) {
                        if (writing) {
                            log.accept("PIPELINE_CACHE_SAVE_SLOW");
                        } else {
                            lost = true;
                            log.accept("PIPELINE_BUILD_HUNG");
                        }
                        return;
                    }
                    left = Math.min(left, JOIN_SLICE_NANOS);
                    try {
                        worker.join(Duration.ofNanos(left));
                    } catch (InterruptedException stopped) {
                        interrupted = true;
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // Render thread only, as LiveBridge.releaseClient will call it.
    void retireClient(ClientId client, long frameIndex, long generation) {
        List<PipelinePort.Pipeline> freed = new ArrayList<>();
        synchronized (lifetime) {
            queue.removeIf(request -> {
                if (request.id().owner() != client) {
                    return false;
                }
                forgetQueued(request);
                return true;
            });
            deferred.removeIf(work -> {
                if (work.request().id().owner() != client) {
                    return false;
                }
                forgetQueued(work.request());
                return true;
            });
            for (Map.Entry<PipelineId, Entry> one : pipelines.entrySet()) {
                if (one.getKey().owner() != client) {
                    continue;
                }
                Entry entry = one.getValue();
                if (pipelines.remove(one.getKey()) == null) {
                    continue;
                }
                Shared share = entry.shared();
                if (share != null) {
                    share.refs--;
                    if (share.refs <= 0) {
                        releaseLive();
                        shared.remove(share.key);
                        freed.add(share.build.pipeline());
                    }
                }
            }
            // Drops every entry and kept failure of this client.
            synchronized (counts) {
                perClient.remove(client);
            }
        }
        for (PipelinePort.Pipeline pipeline : freed) {
            if (pipeline != null) {
                retired.addLast(new Retired(pipeline, frameIndex, generation, client));
            }
        }
    }

    // True while this client still owns a retired pipeline.
    boolean hasRetired(ClientId client) {
        for (Retired one : retired) {
            if (one.owner() == client) {
                return true;
            }
        }
        return false;
    }

    // Render thread only; compares completed frame counter.
    int drainRetired(long completedIndex, long generation) {
        int freed = 0;
        while (!retired.isEmpty()) {
            Retired head = retired.peekFirst();
            if (head.generation() != generation) {
                retired.pollFirst();
                port.releaseHostResources(head.pipeline());
                continue;
            }
            if (Long.compareUnsigned(completedIndex, head.tag()) < 0) {
                break;
            }
            retired.pollFirst();
            if (closeGate.mayDestroy()) {
                port.destroyPipeline(head.pipeline(), closeGate);
                freed++;
            } else {
                port.releaseHostResources(head.pipeline());
            }
        }
        return freed;
    }

    // Close point 2 destroys each shared build once.
    int destroyAtPointTwo() {
        if (closed) {
            return 0;
        }
        int freed = 0;
        List<PipelinePort.Pipeline> all = new ArrayList<>();
        synchronized (lifetime) {
            drained = true;
            clearPending();
            for (Shared one : shared.values()) {
                if (one.build != null && one.build.pipeline() != null) {
                    all.add(one.build.pipeline());
                }
            }
            shared.clear();
            failed.clear();
            while (!retired.isEmpty()) {
                PipelinePort.Pipeline pipeline = retired.pollFirst().pipeline();
                if (pipeline != null) {
                    all.add(pipeline);
                }
            }
            pipelines.clear();
        }
        synchronized (counts) {
            perClient.clear();
            pendingTotal = 0;
            pendingSpirvBytes = 0L;
            liveBuilds = 0;
        }
        for (PipelinePort.Pipeline pipeline : all) {
            if (closeGate.mayDestroy()) {
                port.destroyPipeline(pipeline, closeGate);
                freed++;
            } else {
                port.releaseHostResources(pipeline);
            }
        }
        closed = true;
        return freed;
    }

    private final class CloseGate implements PipelineCacheStore.Closing {
        private final Long cacheGeneration;

        CloseGate() {
            this.cacheGeneration = null;
        }

        CloseGate(long cacheGeneration) {
            this.cacheGeneration = cacheGeneration;
        }

        @Override
        public boolean mayCreate() {
            return false;
        }

        @Override
        public void afterDeviceCalls(Runnable write) {
            cacheWrites.add(write);
        }

        @Override
        public boolean mayDestroy() {
            return !gone() && (cacheGeneration == null || cacheGeneration == generation.getAsLong());
        }
    }
}
