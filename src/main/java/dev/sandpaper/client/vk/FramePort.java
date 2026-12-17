package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.Barrier;
import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.IndexType;
import dev.sandpaper.api.vk.RecordPoint;

// Port half that reads the frame and records.
public interface FramePort extends CapabilityPort {

    // The submit index being recorded, or the last good one.
    long frameIndex();

    // GPU counter read without a wait, else the last good.
    long completedIndex();

    RecordPoint recordPoint();

    // Records one indexed draw into the current command buffer.
    default BridgeStatus drawIndexed(int indexCount, int instanceCount, int firstIndex,
            int vertexOffset, int firstInstance) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus barrier(Barrier barrier) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus drawIndexedIndirect(BufferId commands, long offset, int drawCount,
            int stride) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus drawIndexedIndirectCount(BufferId commands, long offset,
            BufferId countBuffer, long countOffset, int maxDrawCount, int stride) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus bindVertexBuffer(BufferId buffer, long offset) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus bindIndexBuffer(BufferId buffer, long offset, IndexType type) {
        return BridgeStatus.NOT_READY;
    }

    default BridgeStatus fill(BufferId buffer, long offset, long byteCount, int value) {
        return BridgeStatus.NOT_READY;
    }

    // True when this port can destroy the buffer.
    default boolean canDestroy(BufferId buffer) {
        return false;
    }

    // Destroys a buffer whose last GPU use has completed.
    default void destroy(BufferId buffer) {
    }
}
