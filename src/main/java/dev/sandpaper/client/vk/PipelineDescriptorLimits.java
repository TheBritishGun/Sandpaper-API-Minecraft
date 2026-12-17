package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.DescriptorBinding;
import dev.sandpaper.api.vk.DescriptorKind;
import dev.sandpaper.api.vk.DescriptorLayout;

public final class PipelineDescriptorLimits {

    public enum Path {
        PUSH,
        ORDINARY
    }

    private static final int MAX_SETS = 8;
    private static final int MAX_BINDINGS_PER_LAYOUT = 16;

    public record Counts(int storageBuffers, int uniformBuffers, int storageImages, int sampledImages, int samplers) {

        private boolean fits(long storage, long uniform) {
            return storage <= storageBuffers && uniform <= uniformBuffers;
        }
    }

    private final Counts all;
    private final Counts stage;
    private final int stagesResources;
    private final int sets;
    private final int pushBytes;
    private final int maxPushDescriptors;

    public PipelineDescriptorLimits(Counts all, Counts stage, int stagesResources, int sets, int pushBytes,
            int maxPushDescriptors) {
        this.all = u32(all);
        this.stage = u32(stage);
        this.stagesResources = u32(stagesResources);
        this.sets = Math.min(u32(sets), MAX_SETS);
        this.pushBytes = u32(pushBytes);
        this.maxPushDescriptors = u32(maxPushDescriptors);
    }

    private static int u32(int v) {
        return v < 0 ? Integer.MAX_VALUE : v;
    }

    private static Counts u32(Counts counts) {
        return new Counts(u32(counts.storageBuffers()), u32(counts.uniformBuffers()),
                u32(counts.storageImages()), u32(counts.sampledImages()), u32(counts.samplers()));
    }

    public boolean admits(DescriptorLayout layout) {
        if (layout.bindings().size() > MAX_BINDINGS_PER_LAYOUT || sets < 1) {
            return false;
        }
        long storage = 0L;
        long uniform = 0L;
        for (DescriptorBinding binding : layout.bindings()) {
            if (binding.kind() == DescriptorKind.STORAGE_BUFFER) {
                storage++;
            } else {
                uniform++;
            }
        }
        return all.fits(storage, uniform) && stage.fits(storage, uniform)
                && layout.bindings().size() <= stagesResources;
    }

    public Path choose(DescriptorLayout layout) {
        return maxPushDescriptors != 0
                && layout.bindings().size() <= Integer.toUnsignedLong(maxPushDescriptors)
                ? Path.PUSH : Path.ORDINARY;
    }

    // Returns the captured push constant byte limit.
    public int pushConstantBytes() {
        return pushBytes;
    }
}
