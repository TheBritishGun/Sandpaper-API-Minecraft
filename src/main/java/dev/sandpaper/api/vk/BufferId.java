package dev.sandpaper.api.vk;

import java.util.Objects;

public final class BufferId {

    private final ClientId owner;

    private final long sizeBytes;

    private final long vkBufferHandle;

    public BufferId(ClientId owner, long sizeBytes, long vkBufferHandle) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.sizeBytes = sizeBytes;
        this.vkBufferHandle = vkBufferHandle;
    }

    public ClientId owner() {
        return owner;
    }

    public long sizeBytes() {
        return sizeBytes;
    }

    public long vkBufferHandle() {
        return vkBufferHandle;
    }

    @Override
    public String toString() {
        return "BufferId[" + owner.modId() + " " + sizeBytes + "B]";
    }
}
