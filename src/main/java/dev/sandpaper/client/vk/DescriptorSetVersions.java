package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BufferId;
import java.util.List;

public final class DescriptorSetVersions {

    public static final int CAPACITY = 8;
    public static final int FULL = -1;

    private final long generation;
    private final BufferId[][] contents;
    private final long[] lastUse;
    private final boolean[] pinned;
    private final boolean[] valid;

    public DescriptorSetVersions(int versionCount, int bindingCount, long generation) {
        this.generation = generation;
        this.contents = new BufferId[versionCount][bindingCount];
        this.lastUse = new long[versionCount];
        this.pinned = new boolean[versionCount];
        this.valid = new boolean[versionCount];
    }

    public int take(List<BufferId> buffers, long current, long submitTag, long completedTag) {
        if (generation != current || Long.compareUnsigned(submitTag, completedTag) <= 0) {
            return FULL;
        }
        int free = FULL;
        for (int i = 0; i < contents.length; i++) {
            if (valid[i] && same(contents[i], buffers)) {
                if (Long.compareUnsigned(submitTag, lastUse[i]) > 0) {
                    lastUse[i] = submitTag;
                }
                pinned[i] = true;
                return i;
            }
            if (free == FULL && (!pinned[i] || Long.compareUnsigned(lastUse[i], completedTag) <= 0)) {
                free = i;
            }
        }
        if (free != FULL) {
            BufferId[] version = contents[free];
            for (int i = 0; i < version.length; i++) {
                version[i] = buffers.get(i);
            }
            valid[free] = false;
            lastUse[free] = submitTag;
            pinned[free] = true;
        }
        return free;
    }

    public boolean needsWrite(int slot) {
        return !valid[slot];
    }

    public void updated(int slot) {
        valid[slot] = true;
    }

    public boolean pinnedFor(int slot, long current, long submitTag) {
        return current == generation && pinned[slot] && valid[slot] && lastUse[slot] == submitTag;
    }

    private static boolean same(BufferId[] version, List<BufferId> buffers) {
        for (int i = 0; i < version.length; i++) {
            if (version[i] != buffers.get(i)) {
                return false;
            }
        }
        return true;
    }
}
