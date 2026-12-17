package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.DescriptorLayout;
import java.nio.ByteBuffer;
import java.util.List;

// Native pipeline work, separate from the frame port.
public interface PipelinePort extends PortHost {

    // Counts distinct live pipelines and active builds.
    int MAX_LIVE_PIPELINES = 256;

    interface BuildGate {
        boolean mayCreate();

        boolean mayDestroy();
    }

    interface Pipeline {
    }

    // A transient fault is reported, never cached.
    record Build(BridgeStatus status, Pipeline pipeline, boolean transientFault) {
        public Build(BridgeStatus status, Pipeline pipeline) {
            this(status, pipeline, false);
        }
    }

    // Words are a read only view of the queued copy.
    Build build(ByteBuffer words, DescriptorLayout layout, BuildGate gate);

    default boolean pipelineReady() {
        return true;
    }

    default boolean core12() {
        return true;
    }

    default boolean graphicsCompute() {
        return true;
    }

    default boolean admitsLayout(DescriptorLayout layout) {
        return true;
    }

    void destroyPipeline(Pipeline pipeline, BuildGate gate);

    // Frees off-heap host structs when device destroy is refused.
    default void releaseHostResources(Pipeline pipeline) {
    }

    // Caller may clear `buffers` after return; keep only its ids.
    BridgeStatus bindCompute(Pipeline pipeline, List<BufferId> buffers);

    BridgeStatus dispatch(Pipeline pipeline, int x, int y, int z);

    default BridgeStatus dispatchBatch(Pipeline pipeline, int[] groups) {
        return BridgeStatus.NOT_READY;
    }
}

