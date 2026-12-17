package dev.sandpaper.api.vk;

public record Capability(
        BackendKind backend,
        DeviceLimits limits,
        QueueInfo queues,
        long deviceGeneration) {
}
