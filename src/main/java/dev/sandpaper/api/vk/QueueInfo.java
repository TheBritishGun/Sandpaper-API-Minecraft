package dev.sandpaper.api.vk;

public record QueueInfo(
        int graphicsFamily,
        int computeFamily,
        int transferFamily,
        boolean computeMatchesGraphics,
        boolean transferIsDistinct,
        boolean extraQueueGranted,
        int extraQueueIndex) {
}
