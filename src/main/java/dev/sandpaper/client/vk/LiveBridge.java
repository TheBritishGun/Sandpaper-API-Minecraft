package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BackendKind;
import dev.sandpaper.api.vk.Barrier;
import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.Budget;
import dev.sandpaper.api.vk.BufferDesc;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.BufferResult;
import dev.sandpaper.api.vk.BufferUse;
import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.api.vk.ClientId;
import dev.sandpaper.api.vk.ClientResult;
import dev.sandpaper.api.vk.DescriptorBinding;
import dev.sandpaper.api.vk.DescriptorKind;
import dev.sandpaper.api.vk.DescriptorLayout;
import dev.sandpaper.api.vk.DeviceLimits;
import dev.sandpaper.api.vk.FeatureAsk;
import dev.sandpaper.api.vk.IndexType;
import dev.sandpaper.api.vk.PipelineId;
import dev.sandpaper.api.vk.PipelineResult;
import dev.sandpaper.api.vk.QueueInfo;
import dev.sandpaper.api.vk.RecordPoint;
import dev.sandpaper.api.vk.SharingMode;
import dev.sandpaper.api.vk.SpirvModule;
import dev.sandpaper.api.vk.VkBridge;
import dev.sandpaper.api.vk.VkFrame;
import dev.sandpaper.api.vk.VkLimits;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class LiveBridge implements VkBridge {

    private static final QueueInfo NO_QUEUES = new QueueInfo(-1, -1, -1, false, false, false, -1);

    private static final DeviceLimits NO_LIMITS = new DeviceLimits(0, 0L, 0L, 0L, 0, 0, 0, 0, 0,
            false, false, false, false, false, false, false, false, false);

    private static final Capability NO_CAPABILITY =
            new Capability(BackendKind.NONE, NO_LIMITS, NO_QUEUES, 0L);

    private static final Budget NO_BUDGET = new Budget(0L, 0L, 0L, 0L);

    private static final int INDEXED_INDIRECT_STRIDE = 20;

    private static final int SPIRV_HEADER_BYTES = 20;

    private static final int SPIRV_MAGIC = 0x07230203;

    private static final int SPIRV_MODULE_BUDGET_BYTES = 1024 * 1024;

    private static final int MAX_BINDINGS_PER_LAYOUT = 16;

    private static final List<BufferUse> STAGING_USES =
            List.of(BufferUse.TRANSFER_SRC, BufferUse.TRANSFER_DST);

    private final PortHost host;

    private final CapabilityPort device;

    private final FramePort frames;

    private final BufferPort buffers;

    private final PipelinePort compute;

    final PipelineThread pipelines;

    private final VkFrame frame = new ShellFrame();

    // Render thread only: one retire list for each client.
    private final Map<ClientId, RetiredBuffers> retired = new HashMap<>();

    // One id per mod id, plus the released ids.
    private final Map<String, ClientId> clients = new ConcurrentHashMap<>();

    private final Set<ClientId> released = ConcurrentHashMap.newKeySet();

    // Render thread only: each buffer with its size.
    private final Map<BufferId, BufferRecord> allocated = new IdentityHashMap<>();

    // Render thread only: the one ring of each client.
    private final Map<ClientId, BufferId> rings = new HashMap<>();

    // Guards both running byte totals.
    private final Object byteTotals = new Object();

    private long usedDeviceLocalBytes;

    private long usedHostVisibleBytes;

    // Accessed on the render thread only.
    private long gateFrame;

    private BridgeStatus gateState = BridgeStatus.NOT_READY;

    private boolean gateValid;

    private volatile Thread renderThread;

    private volatile boolean closeJoined;
    private long diagnosticGeneration;

    private boolean diagnosticClosed;

    private int diagnosticFreedPipelines;

    private volatile long lastFrame;

    private volatile long lastCompleted;

    private static final class BufferRecord {
        private final long sizeBytes;

        private final boolean hostVisible;

        private final int useMask;

        private boolean retiring;

        BufferRecord(long sizeBytes, boolean hostVisible, List<BufferUse> uses) {
            this.sizeBytes = sizeBytes;
            this.hostVisible = hostVisible;
            int mask = 0;
            for (BufferUse use : uses) {
                mask |= 1 << use.ordinal();
            }
            this.useMask = mask;
        }

        boolean allows(BufferUse use) {
            return (useMask & (1 << use.ordinal())) != 0;
        }
    }

    public LiveBridge(PortHost host) {
        this.host = Objects.requireNonNull(host, "host");
        this.device = host instanceof CapabilityPort port ? port : null;
        this.frames = host instanceof FramePort port ? port : null;
        this.buffers = host instanceof BufferPort port ? port : null;
        this.compute = host instanceof PipelinePort port ? port : null;
        this.pipelines = compute == null ? null : makePipelineThread(host);
    }

    private PipelineThread makePipelineThread(PortHost port) {
        if (port instanceof PipelineTeardownPort teardown) {
            return new PipelineThread(compute, this::readDeviceGeneration, this::registered,
                    teardown.pipelineTeardownWaitMillis(), teardown::pipelineTeardownLog);
        }
        return new PipelineThread(compute, this::readDeviceGeneration, this::registered,
                VkLimits.TEARDOWN_PIPELINE_WAIT_MILLIS,
                line -> System.getLogger(LiveBridge.class.getName())
                        .log(System.Logger.Level.WARNING, line));
    }

    public boolean pipelineWorkerAlive() {
        return pipelines != null && pipelines.workerAlive();
    }

    public record RegistrySizes(int allocated, int rings, int released, int pipelineIds, int retiredPipelines) {
    }

    // Accessed on the render thread only.
    public RegistrySizes registrySizes() {
        return new RegistrySizes(allocated.size(), rings.size(), released.size(),
                pipelines == null ? 0 : pipelines.pipelineIds(),
                pipelines == null ? 0 : pipelines.retiredPipelines());
    }

    void startPipelineWorker() {
        if (pipelines != null) {
            pipelines.start();
        }
    }

    void closePipelineWorker() {
        long joinNanos = pipelines == null ? 0L : pipelines.close();
        if (VkBridgeInstall.DIAG_ENABLED && diagnosticGeneration != 0L && !closeJoined) {
            VkBridgeInstall.diagnostic("event=seal point=1 deviceGeneration=" + diagnosticGeneration
                    + " PIPELINE_JOIN_MS=" + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(joinNanos));
        }
        closeJoined = true;
    }

    int destroyPipelinesAtClose() {
        return pipelines == null ? 0 : pipelines.destroyAtPointTwo();
    }

    void diagnosticAttach() {
        Capability caps = filled();
        if (caps.backend() == BackendKind.NONE || diagnosticGeneration == caps.deviceGeneration()) {
            return;
        }
        diagnosticGeneration = caps.deviceGeneration();
        diagnosticClosed = false;
        int apiVersion = caps.limits().apiVersion();
        VkBridgeInstall.diagnostic("event=attach status=" + state() + " backend=" + caps.backend()
                + " deviceGeneration=" + diagnosticGeneration
                + " apiVersion=" + VkBridgeInstall.diagnosticApiVersion(apiVersion));
        QueueInfo queues = caps.queues();
        int family = queues.extraQueueGranted() ? queues.computeFamily() : -1;
        VkBridgeInstall.diagnostic("event=queues graphics_family=" + queues.graphicsFamily()
                + " compute_family=" + queues.computeFamily() + " transfer_family=" + queues.transferFamily()
                + " transferIsDistinct=" + queues.transferIsDistinct() + " extra_granted=" + queues.extraQueueGranted()
                + " extra_family=" + family + " extra_index=" + queues.extraQueueIndex());
    }

    void diagnosticPipelinesFreed(int count) {
        diagnosticFreedPipelines = count;
    }

    void diagnosticFree(int buffersFreed) {
        if (diagnosticGeneration == 0L || diagnosticClosed) {
            return;
        }
        diagnosticClosed = true;
        VkBridgeInstall.diagnostic("event=free point=2 deviceGeneration=" + diagnosticGeneration
                + " pipelines_freed=" + diagnosticFreedPipelines + " buffers_freed=" + buffersFreed);
    }

    boolean lostDevice() {
        return (pipelines != null && pipelines.lost()) || host.deviceLost();
    }

    void markInstalled() {
        if (renderThread == null) {
            renderThread = Thread.currentThread();
        }
    }

    boolean installed() {
        return renderThread != null;
    }

    // The record the create hook filled, or empty.
    private Capability filled() {
        Capability read = device == null ? null : device.capability();
        return read == null ? NO_CAPABILITY : read;
    }

    private boolean hasDevice() {
        return filled().backend() != BackendKind.NONE;
    }

    private BridgeStatus state() {
        if (lostDevice()) {
            return BridgeStatus.DEVICE_LOST;
        }
        if (closeJoined || !installed()) {
            return BridgeStatus.NOT_AVAILABLE;
        }
        if (pipelines != null && pipelines.closing()) {
            return BridgeStatus.DEVICE_LOST;
        }
        if (device != null && !device.available()) {
            return BridgeStatus.NOT_AVAILABLE;
        }
        if (frames == null || Thread.currentThread() != renderThread) {
            return hasDevice() ? BridgeStatus.OK : BridgeStatus.NOT_READY;
        }
        long frame = frames.frameIndex();
        // Same value needs no new publication.
        if (lastFrame != frame) {
            lastFrame = frame;
        }
        if (!gateValid || gateFrame != frame) {
            gateFrame = frame;
            gateState = hasDevice() ? BridgeStatus.OK : BridgeStatus.NOT_READY;
            gateValid = true;
        }
        return gateState;
    }

    // NOT_READY means the call may go on to the gates.
    private BridgeStatus refusal() {
        BridgeStatus state = state();
        if (state == BridgeStatus.DEVICE_LOST || state == BridgeStatus.NOT_AVAILABLE) {
            return state;
        }
        return Thread.currentThread() == renderThread ? BridgeStatus.NOT_READY
                : BridgeStatus.WRONG_THREAD;
    }

    // True with a frame port and a filled device.
    private boolean live() {
        if (frames == null) {
            return false;
        }
        return Thread.currentThread() == renderThread && gateValid ? gateState == BridgeStatus.OK
                : hasDevice();
    }

    // Frame reads need the render thread and a usable bridge.
    private boolean readable() {
        return frames != null && Thread.currentThread() == renderThread
                && state() == BridgeStatus.OK;
    }

    // Transfer and compute commands stay outside a render pass.
    private BridgeStatus outsidePass() {
        RecordPoint point = frames.recordPoint();
        if (point == RecordPoint.NONE) {
            return BridgeStatus.NO_COMMAND_BUFFER;
        }
        return point == RecordPoint.INSIDE_PASS ? BridgeStatus.INSIDE_RENDER_PASS
                : BridgeStatus.OK;
    }

    private BridgeStatus insidePass() {
        return switch (frames.recordPoint()) {
            case NONE -> BridgeStatus.NO_COMMAND_BUFFER;
            case OUTSIDE_PASS -> BridgeStatus.OUTSIDE_RENDER_PASS;
            case INSIDE_PASS -> BridgeStatus.OK;
        };
    }

    private BridgeStatus recordClient(BridgeStatus phase, ClientId client) {
        return phase != BridgeStatus.OK ? phase
                : registered(client) ? BridgeStatus.OK : BridgeStatus.NOT_OWNER;
    }

    private BridgeStatus recordBuffer(ClientId client, BufferId buffer, BufferUse use) {
        BufferRecord record = allocated.get(buffer);
        if (!canRecord(client, buffer, record)) {
            return BridgeStatus.NOT_OWNER;
        }
        if (use != null && !record.allows(use)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        return BridgeStatus.OK;
    }

    private boolean canRecord(ClientId client, BufferId buffer, BufferRecord record) {
        return buffer.owner() == client && record != null && !record.retiring
                && frames.canDestroy(buffer);
    }

    private static boolean rangeFits(long size, long offset, long byteCount) {
        return offset >= 0L && byteCount >= 0L && offset <= size && byteCount <= size - offset;
    }

    // Same buffer with crossing ranges breaks VUID-vkCmdCopyBuffer-pRegions-00117.
    private static boolean overlaps(BufferId src, long srcOffset, BufferId dst, long dstOffset,
            long byteCount) {
        return src.equals(dst) && srcOffset < dstOffset + byteCount
                && dstOffset < srcOffset + byteCount;
    }

    private static boolean indirectRange(BufferId commands, long offset, int count, int stride) {
        return count >= 0 && stride == INDEXED_INDIRECT_STRIDE && offset % Integer.BYTES == 0L
                && rangeFits(commands.sizeBytes(), offset, (long) count * INDEXED_INDIRECT_STRIDE);
    }

    private long readFrameIndex() {
        // state() stores the frame index.
        state();
        return lastFrame;
    }

    private long readCompletedIndex() {
        if (!readable()) {
            return lastCompleted;
        }
        long read = frames.completedIndex();
        lastCompleted = read;
        return read;
    }

    // True only for the id this bridge answered with.
    private boolean registered(ClientId client) {
        return clients.get(client.modId()) == client;
    }

    private void removeRetired(BufferId buffer) {
        BufferRecord record = allocated.remove(buffer);
        if (record == null) {
            return;
        }
        ClientId client = buffer.owner();
        if (rings.get(client) == buffer) {
            rings.remove(client);
        }
        synchronized (byteTotals) {
            if (record.hostVisible) {
                usedHostVisibleBytes -= record.sizeBytes;
            } else {
                usedDeviceLocalBytes -= record.sizeBytes;
            }
        }
    }

    private static boolean hasFamily(QueueInfo queues, int family) {
        return family >= 0 && (family == queues.graphicsFamily() || family == queues.computeFamily()
                || family == queues.transferFamily());
    }

    // Concurrent sharing needs two families the card really has.
    private BridgeStatus sharingAllowed(BufferDesc desc) {
        if (desc.sharing() != SharingMode.CONCURRENT || desc.familyA() == desc.familyB()) {
            return BridgeStatus.OK;
        }
        QueueInfo queues = filled().queues();
        if (!hasFamily(queues, desc.familyA()) || !hasFamily(queues, desc.familyB())) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        return BridgeStatus.OK;
    }

    @Override
    public BridgeStatus status() {
        return state();
    }

    @Override
    public BackendKind backend() {
        return lostDevice() ? BackendKind.NONE : filled().backend();
    }

    @Override
    public long deviceGeneration() {
        return lostDevice() ? 0L : readDeviceGeneration();
    }

    private long readDeviceGeneration() {
        return filled().deviceGeneration();
    }

    @Override
    public Capability capability() {
        return filled();
    }

    @Override
    public Budget budget() {
        if (state() != BridgeStatus.OK) {
            return NO_BUDGET;
        }
        DeviceLimits limits = filled().limits();
        // VkDeviceSize is unsigned; a huge heap reads negative.
        long hardCap = Long.compareUnsigned(limits.deviceLocalHeapBytes(), VkLimits.HEAP_FLOOR_BYTES) <= 0
                ? VkLimits.DEVICE_LOCAL_CAP_ON_FLOOR_BYTES
                : VkLimits.DEVICE_LOCAL_CAP_ABOVE_FLOOR_BYTES;
        long left = limits.memoryBudget() && buffers != null
                ? buffers.remainingDeviceLocalBytes() : -1L;
        synchronized (byteTotals) {
            long cap;
            if (left < 0L) {
                cap = hardCap;
            } else {
                long headroom = Math.max(0L, left - VkLimits.BUDGET_RESERVE_BYTES);
                long dynamicCap = usedDeviceLocalBytes > Long.MAX_VALUE - headroom
                        ? Long.MAX_VALUE : usedDeviceLocalBytes + headroom;
                cap = Math.min(hardCap, dynamicCap);
            }
            return new Budget(cap, usedDeviceLocalBytes, VkLimits.HOST_VISIBLE_CAP_BYTES,
                    usedHostVisibleBytes);
        }
    }

    @Override
    public boolean granted(FeatureAsk ask) {
        if (state() == BridgeStatus.DEVICE_LOST) {
            return false;
        }
        Objects.requireNonNull(ask, "ask");
        return device != null && device.granted(ask);
    }

    @Override
    public ClientResult client(String modId) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return new ClientResult(status, null);
        }
        Objects.requireNonNull(modId, "modId");
        if (!hasDevice()) {
            return new ClientResult(BridgeStatus.NOT_READY, null);
        }
        ClientId known = clients.get(modId);
        if (known != null) {
            return new ClientResult(BridgeStatus.OK, known);
        }
        synchronized (clients) {
            ClientId raced = clients.get(modId);
            if (raced != null) {
                return new ClientResult(BridgeStatus.OK, raced);
            }
            if (clients.size() >= VkLimits.MAX_CLIENTS) {
                return new ClientResult(BridgeStatus.REJECTED_LIMIT, null);
            }
            ClientId made = new ClientId(modId);
            clients.put(modId, made);
            return new ClientResult(BridgeStatus.OK, made);
        }
    }

    @Override
    public BridgeStatus releaseClient(ClientId client) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return status;
        }
        Objects.requireNonNull(client, "client");
        if (!hasDevice()) {
            return BridgeStatus.NOT_READY;
        }
        if (!registered(client)) {
            return BridgeStatus.NOT_OWNER;
        }
        if (!hasRetireSlot(client)) {
            return lostDevice() ? BridgeStatus.DEVICE_LOST : BridgeStatus.REJECTED_LIMIT;
        }
        clients.remove(client.modId(), client);
        released.add(client);
        if (pipelines != null) {
            pipelines.retireClient(client, readFrameIndex(), readDeviceGeneration());
        }
        retireOwnedBuffers(client);
        return BridgeStatus.OK;
    }

    private List<BufferId> liveOwned(ClientId client) {
        List<BufferId> owned = new ArrayList<>();
        synchronized (allocated) {
            for (Map.Entry<BufferId, BufferRecord> one : allocated.entrySet()) {
                BufferRecord record = one.getValue();
                if (one.getKey().owner() == client && !record.retiring) {
                    owned.add(one.getKey());
                }
            }
        }
        return owned;
    }

    // True when one retire list can take every live buffer.
    private boolean hasRetireSlot(ClientId client) {
        if (frames == null) {
            return true;
        }
        List<BufferId> owned = liveOwned(client);
        RetiredBuffers list = retired.get(client);
        if (list == null) {
            return owned.isEmpty()
                    || (owned.size() <= RetiredBuffers.MAX_ENTRIES && !retireListsFull());
        }
        return list.room(owned.size());
    }

    // Reclaims released lists before a new list is refused.
    private boolean retireListsFull() {
        if (retired.size() >= VkLimits.MAX_CLIENTS) {
            drainReleased();
        }
        return retired.size() >= VkLimits.MAX_CLIENTS;
    }

    // Render thread; same completed-frame rule as the owner's drain.
    private void drainReleased() {
        if (released.isEmpty() || !live()) {
            return;
        }
        long completed = readCompletedIndex();
        long generation = readDeviceGeneration();
        if (!lostDevice()) {
            sweepReleased(completed, generation);
        }
    }

    // Reuse the drain's sample; later reads could free counted buffers.
    private void sweepReleased(long completed, long generation) {
        boolean pipelinesLeft = false;
        for (ClientId gone : released) {
            RetiredBuffers list = retired.get(gone);
            if (list != null) {
                list.drain(completed, generation, frames, this::removeRetired);
                if (list.isEmpty()) {
                    retired.remove(gone);
                }
            }
            pipelinesLeft |= pipelines != null && pipelines.hasRetired(gone);
        }
        if (pipelinesLeft) {
            pipelines.drainRetired(completed, generation);
        }
        released.removeIf(gone -> !retired.containsKey(gone)
                && (pipelines == null || !pipelines.hasRetired(gone)));
    }

    // Render thread only; a list is free.
    private void retireOwnedBuffers(ClientId client) {
        if (frames == null) {
            return;
        }
        List<BufferId> owned = liveOwned(client);
        if (owned.isEmpty()) {
            return;
        }
        RetiredBuffers list = retired.get(client);
        if (list == null) {
            list = new RetiredBuffers();
        }
        long frameIndex = readFrameIndex();
        long generation = readDeviceGeneration();
        boolean stored = false;
        for (BufferId buffer : owned) {
            if (!frames.canDestroy(buffer)) {
                continue;
            }
            BufferRecord record = allocated.get(buffer);
            if (record == null || record.retiring) {
                continue;
            }
            if (list.add(buffer, frameIndex, generation) != BridgeStatus.OK) {
                break;
            }
            record.retiring = true;
            stored = true;
        }
        if (stored) {
            retired.put(client, list);
        }
    }

    @Override
    public VkFrame frame() {
        return frame;
    }

    @Override
    public BufferResult createBuffer(ClientId client, BufferDesc desc) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return new BufferResult(status, null);
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(desc, "desc");
        if (!live() || buffers == null) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        }
        if (!registered(client)) {
            return new BufferResult(BridgeStatus.NOT_OWNER, null);
        }
        if (desc.sizeBytes() <= 0L) {
            return new BufferResult(BridgeStatus.BAD_ARGUMENT, null);
        }
        // Unsigned: UINT64_MAX means no limit and reads as -1.
        DeviceLimits limits = filled().limits();
        // Unsigned: UINT64_MAX means no limit and reads as -1.
        if (desc.sizeBytes() > limits.maxBufferSize()
                || Long.compareUnsigned(desc.sizeBytes(), limits.maxMemoryAllocationSize()) > 0) {
            return new BufferResult(BridgeStatus.REJECTED_LIMIT, null);
        }
        BridgeStatus sharing = sharingAllowed(desc);
        if (sharing != BridgeStatus.OK) {
            return new BufferResult(sharing, null);
        }
        if (desc.sizeBytes() > budget().availableDeviceLocalBytes()) {
            return new BufferResult(BridgeStatus.REJECTED_BUDGET, null);
        }
        BufferResult made = buffers.create(client, desc, false);
        if (made == null) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        }
        if (made.status() != BridgeStatus.OK || made.buffer() == null) {
            return new BufferResult(made.status(), null);
        }
        registerBuffer(client, made.buffer(), desc.sizeBytes(), false, desc.uses());
        synchronized (byteTotals) {
            usedDeviceLocalBytes += desc.sizeBytes();
        }
        return made;
    }

    @Override
    public BufferResult createStagingRing(ClientId client, long byteCount) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return new BufferResult(status, null);
        }
        Objects.requireNonNull(client, "client");
        if (byteCount < 0L) {
            return new BufferResult(BridgeStatus.BAD_ARGUMENT, null);
        }
        if (!live() || buffers == null) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        }
        if (!registered(client)) {
            return new BufferResult(BridgeStatus.NOT_OWNER, null);
        }
        if (rings.containsKey(client)) {
            return new BufferResult(BridgeStatus.BAD_ARGUMENT, null);
        }
        long size = byteCount == 0L ? VkLimits.STAGING_RING_DEFAULT_BYTES : byteCount;
        DeviceLimits limits = filled().limits();
        // Unsigned: UINT64_MAX means no limit and reads as -1.
        if (size > limits.maxBufferSize()
                || Long.compareUnsigned(size, limits.maxMemoryAllocationSize()) > 0) {
            return new BufferResult(BridgeStatus.REJECTED_LIMIT, null);
        }
        synchronized (byteTotals) {
            if (size > VkLimits.HOST_VISIBLE_CAP_BYTES - usedHostVisibleBytes) {
                return new BufferResult(BridgeStatus.REJECTED_BUDGET, null);
            }
        }
        int graphics = filled().queues().graphicsFamily();
        BufferDesc desc = new BufferDesc(size, STAGING_USES, SharingMode.EXCLUSIVE, graphics,
                graphics);
        BufferResult made = buffers.create(client, desc, true);
        if (made == null) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        }
        if (made.status() != BridgeStatus.OK || made.buffer() == null) {
            return new BufferResult(made.status(), null);
        }
        registerBuffer(client, made.buffer(), size, true, STAGING_USES);
        synchronized (byteTotals) {
            usedHostVisibleBytes += size;
        }
        rings.put(client, made.buffer());
        return made;
    }

    void registerBuffer(ClientId client, BufferId buffer, long sizeBytes, boolean hostVisible,
            List<BufferUse> uses) {
        synchronized (allocated) {
            allocated.put(buffer, new BufferRecord(sizeBytes, hostVisible, uses));
        }
    }

    @Override
    public BridgeStatus writeStaging(ClientId client, BufferId staging, long offset, byte[] src,
            int srcOffset, int length) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return status;
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(staging, "staging");
        Objects.requireNonNull(src, "src");
        if (!rangeFits(staging.sizeBytes(), offset, length)
                || !rangeFits(src.length, srcOffset, length)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        status = stagingTarget(client, staging);
        return status == BridgeStatus.OK
                ? buffers.write(staging, offset, src, srcOffset, length) : status;
    }

    @Override
    public BridgeStatus writeStaging(ClientId client, BufferId staging, long offset,
            MemorySegment src, long srcOffset, int length) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return status;
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(staging, "staging");
        Objects.requireNonNull(src, "src");
        if (!src.scope().isAlive() || !src.isAccessibleBy(Thread.currentThread())
                || !rangeFits(staging.sizeBytes(), offset, length)
                || !rangeFits(src.byteSize(), srcOffset, length)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        status = stagingTarget(client, staging);
        return status == BridgeStatus.OK
                ? buffers.write(staging, offset, src, srcOffset, length) : status;
    }

    // Shared by both source forms.
    private BridgeStatus stagingTarget(ClientId client, BufferId staging) {
        if (!live() || buffers == null) {
            return BridgeStatus.NOT_READY;
        }
        if (!registered(client) || staging.owner() != client) {
            return BridgeStatus.NOT_OWNER;
        }
        BufferRecord record = allocated.get(staging);
        if (record == null || record.retiring || !frames.canDestroy(staging)) {
            return BridgeStatus.NOT_OWNER;
        }
        if (!record.hostVisible) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        return frames.recordPoint() == RecordPoint.INSIDE_PASS
                ? BridgeStatus.INSIDE_RENDER_PASS : BridgeStatus.OK;
    }

    @Override
    public BridgeStatus retire(ClientId client, BufferId buffer) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return status;
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(buffer, "buffer");
        if (!live()) {
            return BridgeStatus.NOT_READY;
        }
        if (!registered(client) || buffer.owner() != client) {
            return BridgeStatus.NOT_OWNER;
        }
        if (!frames.canDestroy(buffer)) {
            return BridgeStatus.NOT_READY;
        }
        RetiredBuffers list = retired.get(client);
        if (list == null) {
            if (retireListsFull()) {
                return lostDevice() ? BridgeStatus.DEVICE_LOST : BridgeStatus.REJECTED_LIMIT;
            }
            list = new RetiredBuffers();
        }
        long frameIndex = readFrameIndex();
        long generation = readDeviceGeneration();
        BufferRecord record = allocated.get(buffer);
        if (record != null && record.retiring) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        BridgeStatus added = list.add(buffer, frameIndex, generation);
        if (added == BridgeStatus.OK) {
            retired.put(client, list);
            if (record != null) {
                record.retiring = true;
            }
        }
        return added;
    }

    @Override
    public int drainRetired(ClientId client) {
        BridgeStatus status = refusal();
        if (status == BridgeStatus.DEVICE_LOST && Thread.currentThread() == renderThread) {
            retired.clear();
        }
        if (status != BridgeStatus.NOT_READY) {
            return 0;
        }
        Objects.requireNonNull(client, "client");
        if (!registered(client) && !released.contains(client)) {
            return 0;
        }
        RetiredBuffers list = live() ? retired.get(client) : null;
        if (list == null && released.isEmpty() && (pipelines == null || !pipelines.hasRetired(client))) {
            return 0;
        }
        // One sample serves the whole call, the released sweep too.
        long completed = readCompletedIndex();
        long generation = readDeviceGeneration();
        // The counter read can find the device lost.
        if (lostDevice()) {
            retired.clear();
            return 0;
        }
        int freed = 0;
        if (list != null) {
            freed = list.drain(completed, generation, frames, this::removeRetired);
            if (list.isEmpty()) {
                retired.remove(client);
            }
        }
        boolean pipelinesLeft = false;
        if (pipelines != null && (released.contains(client) || pipelines.hasRetired(client))) {
            freed += pipelines.drainRetired(completed, generation);
            pipelinesLeft = pipelines.hasRetired(client);
        }
        boolean buffersLeft = retired.containsKey(client);
        if (!buffersLeft && !pipelinesLeft) {
            released.remove(client);
        }
        if (!released.isEmpty() && live()) {
            sweepReleased(completed, generation);
        }
        return freed;
    }

    @Override
    public PipelineResult createCompute(ClientId client, SpirvModule module,
            DescriptorLayout layout) {
        BridgeStatus status = refusal();
        if (status != BridgeStatus.NOT_READY) {
            return new PipelineResult(status, null);
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(module, "module");
        Objects.requireNonNull(layout, "layout");
        if (!hasDevice()) {
            return new PipelineResult(BridgeStatus.NOT_READY, null);
        }
        if (!registered(client)) {
            return new PipelineResult(BridgeStatus.NOT_OWNER, null);
        }
        if (module.byteLength() > SPIRV_MODULE_BUDGET_BYTES) {
            return new PipelineResult(BridgeStatus.REJECTED_BUDGET, null);
        }
        if (module.byteLength() < SPIRV_HEADER_BYTES || module.byteLength() % Integer.BYTES != 0) {
            return new PipelineResult(BridgeStatus.BAD_ARGUMENT, null);
        }
        // The one clone; the queue keeps it.
        byte[] words = module.littleEndianWords();
        if (ByteBuffer.wrap(words).order(ByteOrder.LITTLE_ENDIAN).getInt() != SPIRV_MAGIC) {
            return new PipelineResult(BridgeStatus.BAD_ARGUMENT, null);
        }
        BridgeStatus layoutStatus = bindingStatus(layout.bindings());
        if (layoutStatus != BridgeStatus.OK) {
            return new PipelineResult(layoutStatus, null);
        }
        if (pipelines == null || !compute.pipelineReady()) {
            return new PipelineResult(BridgeStatus.NOT_READY, null);
        }
        if (!compute.core12()) {
            return new PipelineResult(BridgeStatus.NOT_GRANTED, null);
        }
        if (!compute.admitsLayout(layout)) {
            return new PipelineResult(BridgeStatus.REJECTED_LIMIT, null);
        }
        return pipelines.enqueue(client, module, words, layout);
    }

    static BridgeStatus bindingStatus(List<DescriptorBinding> bindings) {
        int count = bindings.size();
        if (count > MAX_BINDINGS_PER_LAYOUT) {
            return BridgeStatus.REJECTED_LIMIT;
        }
        long seen = 0L;
        for (int i = 0; i < count; i++) {
            DescriptorBinding binding = bindings.get(i);
            int number = binding.binding();
            if (number < 0 || binding.kind() == null) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            if (number < Long.SIZE) {
                long bit = 1L << number;
                if ((seen & bit) != 0L) {
                    return BridgeStatus.BAD_ARGUMENT;
                }
                seen |= bit;
            } else {
                for (int prior = 0; prior < i; prior++) {
                    if (bindings.get(prior).binding() == number) {
                        return BridgeStatus.BAD_ARGUMENT;
                    }
                }
            }
        }
        return BridgeStatus.OK;
    }

    @Override
    public BridgeStatus pipelineStatus(ClientId client, PipelineId pipeline) {
        if (pipelines != null && pipelines.closing()) {
            return BridgeStatus.DEVICE_LOST;
        }
        BridgeStatus status = state();
        if (status != BridgeStatus.OK) {
            return status;
        }
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(pipeline, "pipeline");
        if (!registered(client) || pipeline.owner() != client) {
            return BridgeStatus.NOT_OWNER;
        }
        PipelineThread.Entry entry = pipelines == null ? null : pipelines.entry(pipeline);
        return entry == null ? BridgeStatus.NOT_OWNER : entry.build().status();
    }

    enum ComputeDispatchPath {
        GRAPHICS,
        SPLIT_UNPROVED
    }

    ComputeDispatchPath computeDispatchPath() {
        boolean supportsCompute = filled().queues().computeMatchesGraphics();
        if (compute != null && compute.pipelineReady()) {
            supportsCompute = compute.graphicsCompute();
        }
        return supportsCompute ? ComputeDispatchPath.GRAPHICS : ComputeDispatchPath.SPLIT_UNPROVED;
    }

    private final class ShellFrame implements VkFrame {

        private final ComputeBindBuffers computeBuffers = new ComputeBindBuffers(MAX_BINDINGS_PER_LAYOUT);

        // Render thread only: the last bind that landed.
        private PipelineId boundPipelineId;

        @Override
        public long frameIndex() {
            return readFrameIndex();
        }

        @Override
        public long completedIndex() {
            return readCompletedIndex();
        }

        @Override
        public RecordPoint recordPoint() {
            return readable() ? frames.recordPoint() : RecordPoint.NONE;
        }

        @Override
        public BridgeStatus copy(ClientId client, BufferId src, long srcOffset, BufferId dst,
                long dstOffset, long byteCount) {
            BridgeStatus status = refusal();
            if (status != BridgeStatus.NOT_READY) {
                return status;
            }
            Objects.requireNonNull(client, "client");
            Objects.requireNonNull(src, "src");
            Objects.requireNonNull(dst, "dst");
            if (!live()) {
                return BridgeStatus.NOT_READY;
            }
            BridgeStatus guard = outsidePass();
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (buffers == null) {
                return BridgeStatus.NOT_READY;
            }
            BufferRecord from = allocated.get(src);
            if (!canRecord(client, src, from)) {
                return BridgeStatus.NOT_OWNER;
            }
            BufferRecord to = allocated.get(dst);
            if (!canRecord(client, dst, to)) {
                return BridgeStatus.NOT_OWNER;
            }
            if (byteCount <= 0L || !rangeFits(src.sizeBytes(), srcOffset, byteCount)
                    || !rangeFits(dst.sizeBytes(), dstOffset, byteCount)
                    || overlaps(src, srcOffset, dst, dstOffset, byteCount)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            if (!from.allows(BufferUse.TRANSFER_SRC) || !to.allows(BufferUse.TRANSFER_DST)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return buffers.copy(src, srcOffset, dst, dstOffset, byteCount);
        }

        @Override
        public BridgeStatus barrier(ClientId client, Barrier barrier) {
            BridgeStatus guard = frameClient(client, true);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(barrier, "barrier");
            if (!filled().limits().synchronization2()) {
                return BridgeStatus.NOT_GRANTED;
            }
            BufferId buffer = Objects.requireNonNull(barrier.buffer(), "barrier buffer");
            Objects.requireNonNull(barrier.src(), "source access");
            Objects.requireNonNull(barrier.dst(), "destination access");
            BridgeStatus owned = recordBuffer(client, buffer, null);
            return owned == BridgeStatus.OK ? frames.barrier(barrier) : owned;
        }

        @Override
        public BridgeStatus dispatch(ClientId client, PipelineId pipeline, int groupX, int groupY,
                int groupZ) {
            BridgeStatus guard = computeClient(client, pipeline);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            guard = groupCounts(filled().limits(), groupX, groupY, groupZ);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (!boundTo(pipeline)) {
                return BridgeStatus.NOT_READY;
            }
            return compute.dispatch(pipelines.entry(pipeline).build().pipeline(), groupX, groupY,
                    groupZ);
        }

        @Override
        public BridgeStatus dispatchBatch(ClientId client, PipelineId pipeline, int[] groups) {
            BridgeStatus guard = computeClient(client, pipeline);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (Objects.requireNonNull(groups, "groups").length % 3 != 0) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            int[] batch = groups.clone();
            DeviceLimits limits = filled().limits();
            for (int i = 0; i < batch.length; i += 3) {
                guard = groupCounts(limits, batch[i], batch[i + 1], batch[i + 2]);
                if (guard != BridgeStatus.OK) {
                    return guard;
                }
            }
            if (batch.length == 0) {
                return BridgeStatus.OK;
            }
            if (!boundTo(pipeline)) {
                return BridgeStatus.NOT_READY;
            }
            return compute.dispatchBatch(pipelines.entry(pipeline).build().pipeline(), batch);
        }

        // One shared pipeline still needs each id bound.
        private boolean boundTo(PipelineId pipeline) {
            PipelineThread.Entry entry = pipelines.entry(pipeline);
            if (entry == null || entry.layout().bindings().isEmpty()) {
                return true;
            }
            return pipeline == boundPipelineId;
        }

        private BridgeStatus groupCounts(DeviceLimits limits, int groupX, int groupY,
                int groupZ) {
            if (groupX < 0 || groupY < 0 || groupZ < 0) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            // uint32_t limits: UINT32_MAX reads as -1 in an int.
            if (groupX > Integer.toUnsignedLong(limits.maxComputeWorkGroupCountX())
                    || groupY > Integer.toUnsignedLong(limits.maxComputeWorkGroupCountY())
                    || groupZ > Integer.toUnsignedLong(limits.maxComputeWorkGroupCountZ())) {
                return BridgeStatus.REJECTED_LIMIT;
            }
            return BridgeStatus.OK;
        }

        @Override
        public BridgeStatus bindCompute(ClientId client, PipelineId pipeline,
                List<BufferId> storageBuffers) {
            // Any render-thread bind attempt drops the recorded id.
            if (Thread.currentThread() == renderThread) {
                boundPipelineId = null;
            }
            BridgeStatus guard = computeClient(client, pipeline);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(storageBuffers, "storageBuffers");
            PipelineThread.Entry entry = pipelines.entry(pipeline);
            List<DescriptorBinding> bindings = entry.layout().bindings();
            int count = bindings.size();
            if (storageBuffers.size() != count) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            if (count == 0) {
                return compute.bindCompute(entry.build().pipeline(), List.of());
            }
            ComputeBindBuffers snapshot = computeBuffers.acquire(count);
            try {
                for (int i = 0; i < count; i++) {
                    BufferId buffer = storageBuffers.get(i);
                    if (buffer == null) {
                        return BridgeStatus.BAD_ARGUMENT;
                    }
                    BufferUse use = bindings.get(i).kind() == DescriptorKind.STORAGE_BUFFER
                            ? BufferUse.STORAGE : BufferUse.UNIFORM;
                    guard = recordBuffer(client, buffer, use);
                    if (guard != BridgeStatus.OK) {
                        return guard;
                    }
                    snapshot.save(i, buffer);
                }
                BridgeStatus bound = compute.bindCompute(entry.build().pipeline(), snapshot);
                if (bound == BridgeStatus.OK) {
                    boundPipelineId = pipeline;
                }
                return bound;
            } finally {
                snapshot.release();
            }
        }

        private BridgeStatus computeClient(ClientId client, PipelineId pipeline) {
            BridgeStatus guard = frameClient(client, true);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            BridgeStatus ready = pipelineStatus(client, pipeline);
            if (ready != BridgeStatus.OK) {
                return ready;
            }
            return computeDispatchPath() == ComputeDispatchPath.GRAPHICS ? BridgeStatus.OK : BridgeStatus.NOT_GRANTED;
        }

        private BridgeStatus frameClient(ClientId client, boolean outsideOnly) {
            BridgeStatus state = refusal();
            if (state != BridgeStatus.NOT_READY) {
                return state;
            }
            Objects.requireNonNull(client, "client");
            if (!live()) {
                return BridgeStatus.NOT_READY;
            }
            return recordClient(outsideOnly ? outsidePass() : insidePass(), client);
        }

        private BridgeStatus drawClient(ClientId client, boolean countDraw) {
            BridgeStatus state = refusal();
            if (state != BridgeStatus.NOT_READY) {
                return state;
            }
            Objects.requireNonNull(client, "client");
            if (!live()) {
                return BridgeStatus.NOT_READY;
            }
            if (countDraw && !filled().limits().drawIndirectCount()) {
                return BridgeStatus.NOT_GRANTED;
            }
            return recordClient(insidePass(), client);
        }

        @Override
        public BridgeStatus drawIndexed(ClientId client, int indexCount, int instanceCount,
                int firstIndex, int vertexOffset, int firstInstance) {
            BridgeStatus guard = drawClient(client, false);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (indexCount < 0 || instanceCount < 0 || firstIndex < 0 || firstInstance < 0) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return frames.drawIndexed(indexCount, instanceCount, firstIndex, vertexOffset,
                    firstInstance);
        }

        @Override
        public BridgeStatus drawIndexedIndirect(ClientId client, BufferId commands, long offset,
                int drawCount, int stride) {
            BridgeStatus guard = drawClient(client, false);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(commands, "commands");
            guard = recordBuffer(client, commands, BufferUse.INDIRECT);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (!indirectRange(commands, offset, drawCount, stride)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            if (drawCount > 1 && !filled().limits().multiDrawIndirect()) {
                return BridgeStatus.NOT_GRANTED;
            }
            return frames.drawIndexedIndirect(commands, offset, drawCount, stride);
        }

        @Override
        public BridgeStatus drawIndexedIndirectCount(ClientId client, BufferId commands, long offset,
                BufferId countBuffer, long countOffset, int maxDrawCount, int stride) {
            BridgeStatus guard = drawClient(client, true);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(commands, "commands");
            Objects.requireNonNull(countBuffer, "countBuffer");
            guard = recordBuffer(client, commands, BufferUse.INDIRECT);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            guard = recordBuffer(client, countBuffer, BufferUse.INDIRECT);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (!indirectRange(commands, offset, maxDrawCount, stride)
                    || countOffset % Integer.BYTES != 0L
                    || !rangeFits(countBuffer.sizeBytes(), countOffset, Integer.BYTES)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return frames.drawIndexedIndirectCount(commands, offset, countBuffer, countOffset,
                    maxDrawCount, stride);
        }

        @Override
        public BridgeStatus bindVertexBuffer(ClientId client, BufferId buffer, long offset) {
            BridgeStatus guard = frameClient(client, false);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(buffer, "buffer");
            guard = recordBuffer(client, buffer, BufferUse.VERTEX);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (!rangeFits(buffer.sizeBytes(), offset, 1L)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return frames.bindVertexBuffer(buffer, offset);
        }

        @Override
        public BridgeStatus bindIndexBuffer(ClientId client, BufferId buffer, long offset,
                IndexType type) {
            BridgeStatus guard = frameClient(client, false);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(buffer, "buffer");
            Objects.requireNonNull(type, "type");
            guard = recordBuffer(client, buffer, BufferUse.INDEX);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            int alignment = type == IndexType.UINT16 ? Short.BYTES : Integer.BYTES;
            if (offset % alignment != 0L || !rangeFits(buffer.sizeBytes(), offset, alignment)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return frames.bindIndexBuffer(buffer, offset, type);
        }

        @Override
        public BridgeStatus fill(ClientId client, BufferId buffer, long offset, long byteCount,
                int value) {
            BridgeStatus guard = frameClient(client, true);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            Objects.requireNonNull(buffer, "buffer");
            guard = recordBuffer(client, buffer, BufferUse.TRANSFER_DST);
            if (guard != BridgeStatus.OK) {
                return guard;
            }
            if (offset % Integer.BYTES != 0L || byteCount <= 0L || byteCount % Integer.BYTES != 0L
                    || !rangeFits(buffer.sizeBytes(), offset, byteCount)) {
                return BridgeStatus.BAD_ARGUMENT;
            }
            return frames.fill(buffer, offset, byteCount, value);
        }

        @Override
        public BridgeStatus bindGraphicsStorage(ClientId client, int binding, BufferId buffer) {
            BridgeStatus guard = refusal();
            if (guard != BridgeStatus.NOT_READY) {
                return guard;
            }
            Objects.requireNonNull(client, "client");
            Objects.requireNonNull(buffer, "buffer");
            return hasDevice() ? BridgeStatus.NOT_GRANTED : BridgeStatus.NOT_READY;
        }

        @Override
        public BridgeStatus bindGraphicsUniform(ClientId client, int binding, BufferId buffer) {
            BridgeStatus guard = refusal();
            if (guard != BridgeStatus.NOT_READY) {
                return guard;
            }
            Objects.requireNonNull(client, "client");
            Objects.requireNonNull(buffer, "buffer");
            return hasDevice() ? BridgeStatus.NOT_GRANTED : BridgeStatus.NOT_READY;
        }
    }
}
