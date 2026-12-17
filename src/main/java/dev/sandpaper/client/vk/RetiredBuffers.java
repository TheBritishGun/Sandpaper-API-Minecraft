package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferId;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;

final class RetiredBuffers {

    static final int MAX_ENTRIES = 1 << 16;
    private static final int INITIAL_CAPACITY = 16;

    private BufferId[] buffers = new BufferId[INITIAL_CAPACITY];
    private long[] tags = new long[INITIAL_CAPACITY];
    private long[] generations = new long[INITIAL_CAPACITY];
    private int head;
    private int size;

    // Also tracks buffers absent from the bridge registry.
    private final Set<BufferId> ids = Collections.newSetFromMap(new IdentityHashMap<>());

    BridgeStatus add(BufferId buffer, long tag, long generation) {
        if (ids.contains(buffer)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        if (size >= MAX_ENTRIES) {
            return BridgeStatus.REJECTED_LIMIT;
        }
        if (size == buffers.length) {
            grow();
        }
        int tail = (head + size) & (buffers.length - 1);
        buffers[tail] = buffer;
        tags[tail] = tag;
        generations[tail] = generation;
        size++;
        ids.add(buffer);
        return BridgeStatus.OK;
    }

    int drain(long completed, long generation, FramePort port, Consumer<BufferId> removed) {
        int freed = 0;
        while (size != 0) {
            boolean current = generations[head] == generation;
            if (current && Long.compareUnsigned(completed, tags[head]) < 0) {
                break;
            }
            BufferId buffer = buffers[head];
            buffers[head] = null;
            head = (head + 1) & (buffers.length - 1);
            size--;
            ids.remove(buffer);
            removed.accept(buffer);
            if (current) {
                port.destroy(buffer);
                freed++;
            }
        }
        return freed;
    }

    boolean isEmpty() {
        return size == 0;
    }

    boolean room(int count) {
        return count >= 0 && size <= MAX_ENTRIES - count;
    }

    private void grow() {
        int capacity = Math.min(buffers.length * 2, MAX_ENTRIES);
        BufferId[] nextBuffers = new BufferId[capacity];
        long[] nextTags = new long[capacity];
        long[] nextGenerations = new long[capacity];
        for (int i = 0; i < size; i++) {
            int from = (head + i) & (buffers.length - 1);
            nextBuffers[i] = buffers[from];
            nextTags[i] = tags[from];
            nextGenerations[i] = generations[from];
        }
        buffers = nextBuffers;
        tags = nextTags;
        generations = nextGenerations;
        head = 0;
    }
}
