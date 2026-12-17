package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BufferId;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Objects;
import java.util.RandomAccess;

final class ComputeBindBuffers extends AbstractList<BufferId> implements RandomAccess {

    private final BufferId[] buffers;
    private int size;

    ComputeBindBuffers(int capacity) {
        buffers = new BufferId[capacity];
    }

    ComputeBindBuffers acquire(int count) {
        ComputeBindBuffers snapshot = size == 0 ? this : new ComputeBindBuffers(count);
        snapshot.size = count;
        return snapshot;
    }

    void save(int index, BufferId buffer) {
        buffers[index] = buffer;
    }

    void release() {
        Arrays.fill(buffers, 0, size, null);
        size = 0;
    }

    @Override
    public BufferId get(int index) {
        return buffers[Objects.checkIndex(index, size)];
    }

    @Override
    public int size() {
        return size;
    }
}
