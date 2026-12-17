package dev.sandpaper.api.vk;

import java.lang.foreign.MemorySegment;

public interface VkBridge {

    BridgeStatus status();

    BackendKind backend();

    long deviceGeneration();

    Capability capability();

    Budget budget();

    boolean granted(FeatureAsk ask);

    ClientResult client(String modId);

    BridgeStatus releaseClient(ClientId client);

    VkFrame frame();

    BufferResult createBuffer(ClientId client, BufferDesc desc);

    BufferResult createStagingRing(ClientId client, long byteCount);

    BridgeStatus writeStaging(ClientId client, BufferId staging, long offset, byte[] src,
            int srcOffset, int length);

    default BridgeStatus writeStaging(ClientId client, BufferId staging, long offset,
            MemorySegment src, long srcOffset, int length) {
        return BridgeStatus.NOT_AVAILABLE;
    }

    BridgeStatus retire(ClientId client, BufferId buffer);

    int drainRetired(ClientId client);

    PipelineResult createCompute(ClientId client, SpirvModule module, DescriptorLayout layout);

    BridgeStatus pipelineStatus(ClientId client, PipelineId pipeline);
}
