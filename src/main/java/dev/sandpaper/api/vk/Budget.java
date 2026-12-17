package dev.sandpaper.api.vk;

public record Budget(
        long deviceLocalCapBytes,
        long deviceLocalUsedBytes,
        long hostVisibleCapBytes,
        long hostVisibleUsedBytes) {

    // Cheap read before a client lowers detail.
    public long availableDeviceLocalBytes() {
        return Math.max(0L, deviceLocalCapBytes - deviceLocalUsedBytes);
    }
}
