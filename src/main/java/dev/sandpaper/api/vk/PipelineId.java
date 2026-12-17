package dev.sandpaper.api.vk;

import java.util.Objects;

public final class PipelineId {

    private final ClientId owner;

    private final VkBridge bridge;

    // The bridge registry decides pipeline readiness.
    public PipelineId(ClientId owner, boolean ready) {
        this.owner = Objects.requireNonNull(owner, "owner");
        this.bridge = VkBridges.current();
    }

    public ClientId owner() {
        return owner;
    }

    public boolean ready() {
        return bridge.pipelineStatus(owner, this) == BridgeStatus.OK;
    }

    @Override
    public String toString() {
        return "PipelineId[" + owner.modId() + " ready=" + ready() + "]";
    }
}
