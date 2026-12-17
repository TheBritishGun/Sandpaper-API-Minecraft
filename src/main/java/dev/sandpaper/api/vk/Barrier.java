package dev.sandpaper.api.vk;

public record Barrier(BufferId buffer, AccessUse src, AccessUse dst) {
}
