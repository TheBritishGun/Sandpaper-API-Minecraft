package dev.sandpaper.api.vk;

public final class VkLimits {

    public static final long HEAP_FLOOR_BYTES = 4L * 1024L * 1024L * 1024L;

    public static final long DEVICE_LOCAL_CAP_ON_FLOOR_BYTES = 256L * 1024L * 1024L;

    public static final long DEVICE_LOCAL_CAP_ABOVE_FLOOR_BYTES = 512L * 1024L * 1024L;

    public static final long HOST_VISIBLE_CAP_BYTES = 64L * 1024L * 1024L;

    public static final long STAGING_RING_DEFAULT_BYTES = 16L * 1024L * 1024L;

    public static final long BUDGET_RESERVE_BYTES = 64L * 1024L * 1024L;

    public static final int MAX_CLIENTS = 8;

    public static final long TEARDOWN_PIPELINE_WAIT_MILLIS = 10000L;

    private VkLimits() {
    }
}
