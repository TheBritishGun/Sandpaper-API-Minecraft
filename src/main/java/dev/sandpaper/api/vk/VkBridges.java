package dev.sandpaper.api.vk;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public final class VkBridges {

    // The bridge every caller sees before the client installs one.
    private static final VkBridge ABSENT = new Absent();

    private static final AtomicReference<VkBridge> CURRENT = new AtomicReference<>(ABSENT);

    private static final QueueInfo NO_QUEUES = new QueueInfo(-1, -1, -1, false, false, false, -1);

    private static final DeviceLimits NO_LIMITS = new DeviceLimits(0, 0L, 0L, 0L, 0, 0, 0, 0, 0,
            false, false, false, false, false, false, false, false, false);

    private static final Capability NO_CAPABILITY =
            new Capability(BackendKind.NONE, NO_LIMITS, NO_QUEUES, 0L);

    private static final Budget NO_BUDGET = new Budget(0L, 0L, 0L, 0L);

    private VkBridges() {
    }

    public static VkBridge current() {
        return CURRENT.get();
    }

    public static boolean install(VkBridge bridge) {
        Objects.requireNonNull(bridge, "bridge");
        return CURRENT.compareAndSet(ABSENT, bridge);
    }

    public static void clear() {
        CURRENT.updateAndGet(bridge -> bridge.status() == BridgeStatus.DEVICE_LOST ? bridge : ABSENT);
    }

    private static final class Absent implements VkBridge {

        @Override
        public BridgeStatus status() {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BackendKind backend() {
            return BackendKind.NONE;
        }

        @Override
        public long deviceGeneration() {
            return 0L;
        }

        @Override
        public Capability capability() {
            return NO_CAPABILITY;
        }

        @Override
        public Budget budget() {
            return NO_BUDGET;
        }

        @Override
        public boolean granted(FeatureAsk ask) {
            return false;
        }

        @Override
        public ClientResult client(String modId) {
            return new ClientResult(BridgeStatus.NOT_AVAILABLE, null);
        }

        @Override
        public BridgeStatus releaseClient(ClientId client) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public VkFrame frame() {
            return new AbsentFrame();
        }

        @Override
        public BufferResult createBuffer(ClientId client, BufferDesc desc) {
            return new BufferResult(BridgeStatus.NOT_AVAILABLE, null);
        }

        @Override
        public BufferResult createStagingRing(ClientId client, long byteCount) {
            return new BufferResult(BridgeStatus.NOT_AVAILABLE, null);
        }

        @Override
        public BridgeStatus writeStaging(ClientId client, BufferId staging, long offset, byte[] src,
                int srcOffset, int length) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus retire(ClientId client, BufferId buffer) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public int drainRetired(ClientId client) {
            return 0;
        }

        @Override
        public PipelineResult createCompute(ClientId client, SpirvModule module,
                DescriptorLayout layout) {
            return new PipelineResult(BridgeStatus.NOT_AVAILABLE, null);
        }

        @Override
        public BridgeStatus pipelineStatus(ClientId client, PipelineId pipeline) {
            return BridgeStatus.NOT_AVAILABLE;
        }
    }

    private static final class AbsentFrame implements VkFrame {

        @Override
        public long frameIndex() {
            return 0L;
        }

        @Override
        public long completedIndex() {
            return 0L;
        }

        @Override
        public RecordPoint recordPoint() {
            return RecordPoint.NONE;
        }

        @Override
        public BridgeStatus copy(ClientId client, BufferId src, long srcOffset, BufferId dst,
                long dstOffset, long byteCount) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus barrier(ClientId client, Barrier barrier) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus dispatch(ClientId client, PipelineId pipeline, int groupX, int groupY,
                int groupZ) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus bindCompute(ClientId client, PipelineId pipeline,
                List<BufferId> storageBuffers) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus drawIndexed(ClientId client, int indexCount, int instanceCount,
                int firstIndex, int vertexOffset, int firstInstance) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus drawIndexedIndirect(ClientId client, BufferId commands, long offset,
                int drawCount, int stride) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus drawIndexedIndirectCount(ClientId client, BufferId commands, long offset,
                BufferId countBuffer, long countOffset, int maxDrawCount, int stride) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus bindVertexBuffer(ClientId client, BufferId buffer, long offset) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus bindIndexBuffer(ClientId client, BufferId buffer, long offset,
                IndexType type) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus fill(ClientId client, BufferId buffer, long offset, long byteCount,
                int value) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus bindGraphicsStorage(ClientId client, int binding, BufferId buffer) {
            return BridgeStatus.NOT_AVAILABLE;
        }

        @Override
        public BridgeStatus bindGraphicsUniform(ClientId client, int binding, BufferId buffer) {
            return BridgeStatus.NOT_AVAILABLE;
        }
    }
}
