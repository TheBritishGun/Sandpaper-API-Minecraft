package dev.sandpaper.api.vk;

import java.util.List;

public interface VkFrame {

    long frameIndex();

    long completedIndex();

    RecordPoint recordPoint();

    BridgeStatus copy(ClientId client, BufferId src, long srcOffset,
            BufferId dst, long dstOffset, long byteCount);

    BridgeStatus barrier(ClientId client, Barrier barrier);

    BridgeStatus dispatch(ClientId client, PipelineId pipeline, int groupX, int groupY, int groupZ);

    BridgeStatus bindCompute(ClientId client, PipelineId pipeline, List<BufferId> storageBuffers);

    BridgeStatus drawIndexed(ClientId client, int indexCount, int instanceCount,
            int firstIndex, int vertexOffset, int firstInstance);

    BridgeStatus drawIndexedIndirect(ClientId client, BufferId commands, long offset,
            int drawCount, int stride);

    BridgeStatus drawIndexedIndirectCount(ClientId client, BufferId commands, long offset,
            BufferId countBuffer, long countOffset, int maxDrawCount, int stride);

    BridgeStatus bindVertexBuffer(ClientId client, BufferId buffer, long offset);

    BridgeStatus bindIndexBuffer(ClientId client, BufferId buffer, long offset, IndexType type);

    BridgeStatus fill(ClientId client, BufferId buffer, long offset, long byteCount, int value);

    BridgeStatus bindGraphicsStorage(ClientId client, int binding, BufferId buffer);

    BridgeStatus bindGraphicsUniform(ClientId client, int binding, BufferId buffer);

    // Triples of group counts on one pipeline.
    default BridgeStatus dispatchBatch(ClientId client, PipelineId pipeline, int[] groups) {
        return BridgeStatus.NOT_AVAILABLE;
    }
}
