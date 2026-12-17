package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferDesc;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.BufferResult;
import dev.sandpaper.api.vk.ClientId;
import java.lang.foreign.MemorySegment;

// Port half that allocates bridge buffers and fills them.
public interface BufferPort extends FramePort {

    // One allocation on the device allocator, or a refusal.
    BufferResult create(ClientId owner, BufferDesc desc, boolean hostVisible);

    // Writes caller bytes into a host visible buffer.
    BridgeStatus write(BufferId staging, long offset, byte[] src, int srcOffset, int length);

    // Records one buffer to buffer copy.
    BridgeStatus copy(BufferId src, long srcOffset, BufferId dst, long dstOffset, long byteCount);

    default BridgeStatus write(BufferId staging, long offset, MemorySegment src,
            long srcOffset, int length) {
        return BridgeStatus.NOT_READY;
    }

    // Device local bytes left, or a negative value.
    default long remainingDeviceLocalBytes() {
        return -1L;
    }
}
