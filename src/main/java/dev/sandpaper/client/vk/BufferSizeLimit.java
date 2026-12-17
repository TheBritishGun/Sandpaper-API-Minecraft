package dev.sandpaper.client.vk;

import java.util.function.LongSupplier;

public final class BufferSizeLimit {

    private BufferSizeLimit() {
    }

    public static long read(int effectiveVersion, boolean maintenance4Readable, LongSupplier query) {
        if (!VkBridgeInstall.DIAG_ENABLED) {
            return read(maintenance4Readable, query);
        }
        long raw = maintenance4Readable ? query.getAsLong() : -1L;
        long applied = raw < 0L ? Long.MAX_VALUE : raw;
        String bytes = maintenance4Readable ? Long.toUnsignedString(raw) : "not_queried";
        int major = (effectiveVersion >>> 22) & 0x7f;
        int minor = (effectiveVersion >>> 12) & 0x3ff;
        boolean core13 = major > 1 || (major == 1 && minor >= 3);
        String rule = "maintenance4_disabled";
        if (maintenance4Readable) {
            rule = core13 ? "core_1_3_maintenance4" : "extension_maintenance4";
        }
        VkBridgeInstall.diagnostic("event=limits apiVersion="
                + VkBridgeInstall.diagnosticApiVersion(effectiveVersion)
                + " rule=" + rule + " device_maxBufferSize_bytes=" + bytes
                + " applied_maxBufferSize_bytes=" + applied);
        return applied;
    }

    public static long read(boolean maintenance4Enabled, LongSupplier query) {
        if (!maintenance4Enabled) {
            return Long.MAX_VALUE;
        }
        long bytes = query.getAsLong();
        // VkDeviceSize may exceed the signed Java range.
        return bytes < 0L ? Long.MAX_VALUE : bytes;
    }
}
