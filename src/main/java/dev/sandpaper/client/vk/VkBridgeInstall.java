package dev.sandpaper.client.vk;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.VkBridge;
import dev.sandpaper.api.vk.VkBridges;
import java.util.function.Consumer;

public final class VkBridgeInstall {

    private static final String CLIENT_PACKAGE = "dev.sandpaper.client.vk.";

    public static final boolean DIAG_ENABLED = Boolean.getBoolean("sandpaper.vkbridge.diag");

    private static LiveBridge pointTwoDiagnostic;

    // The detached registry for close point 2.
    private static LiveBridge closingBridge;

    private VkBridgeInstall() {
    }

    // Captures this thread, publishes the bridge, then starts its worker.
    public static boolean install(VkBridge bridge) {
        if (bridge == null || !bridge.getClass().getName().startsWith(CLIENT_PACKAGE)
                || deviceLost()) {
            return false;
        }
        if (bridge instanceof LiveBridge live) {
            if (live.installed() || !VkBridges.install(live)) {
                return false;
            }
            live.markInstalled();
            try {
                live.startPipelineWorker();
            } catch (RuntimeException | Error failure) {
                // A half start stops its builders, then unpublishes.
                try {
                    live.closePipelineWorker();
                } finally {
                    VkBridges.clear();
                }
                throw failure;
            }
            if (DIAG_ENABLED) {
                live.diagnosticAttach();
            }
            return true;
        }
        return VkBridges.install(bridge);
    }

    public static void diagnosticDeviceAttached() {
        if (VkBridges.current() instanceof LiveBridge live) {
            live.diagnosticAttach();
        }
    }

    public static void diagnosticBuffersFreed(int freed) {
        LiveBridge live = pointTwoDiagnostic;
        pointTwoDiagnostic = null;
        if (live != null) {
            live.diagnosticFree(freed);
        }
    }

    public static void diagnosticSink(Consumer<String> sink) {
        DiagnosticLog.sink = sink;
    }

    static void diagnostic(String message) {
        if (!DiagnosticLog.engaged) {
            DiagnosticLog.engaged = true;
            DiagnosticLog.sink.accept("SANDPAPER_VKB_DIAG ENGAGED diag=1");
        }
        DiagnosticLog.sink.accept("SANDPAPER_VKB_DIAG " + message);
    }

    static String diagnosticApiVersion(int version) {
        return ((version >>> 22) & 0x7f) + "." + ((version >>> 12) & 0x3ff)
                + "." + (version & 0xfff);
    }

    public static void diagnosticAllocLimitRaw(long maxMemoryAllocationSizeBytes, int maxPerSetDescriptors) {
        if (DIAG_ENABLED) {
            diagnostic("event=alloc_limit_raw maxMemoryAllocationSize_bytes="
                    + Long.toUnsignedString(maxMemoryAllocationSizeBytes)
                    + " maxPerSetDescriptors=" + Integer.toUnsignedString(maxPerSetDescriptors));
        }
    }

    public static void diagnosticAllocLimitPublished(long maxMemoryAllocationSizeBytes, long maxBufferSizeBytes,
            int instanceVersion, int effectiveVersion) {
        if (DIAG_ENABLED) {
            diagnostic("event=alloc_limit_published maxMemoryAllocationSize_bytes="
                    + Long.toUnsignedString(maxMemoryAllocationSizeBytes)
                    + " maxBufferSize_bytes=" + Long.toUnsignedString(maxBufferSizeBytes));
            String instance = instanceVersion == 0 ? "UNKNOWN" : diagnosticApiVersion(instanceVersion);
            String effective = effectiveVersion == 0 ? "UNKNOWN" : diagnosticApiVersion(effectiveVersion);
            diagnostic("event=instance_api version=" + instance + " effective=" + effective);
        }
    }

    private static final class DiagnosticLog {
        private static Consumer<String> sink = line ->
                System.getLogger(VkBridgeInstall.class.getName()).log(System.Logger.Level.INFO, line);

        private static boolean engaged;
    }

    public static boolean deviceLost() {
        VkBridge current = VkBridges.current();
        return current instanceof LiveBridge live ? live.lostDevice()
                : current.status() == BridgeStatus.DEVICE_LOST;
    }

    // Retains a lost bridge; one device per process.
    public static void clear() {
        try {
            if (VkBridges.current() instanceof LiveBridge live) {
                closingBridge = live;
                live.closePipelineWorker();
            }
        } finally {
            VkBridges.clear();
        }
    }

    // Returns true if buffer cleanup can use Vulkan.
    public static boolean teardownPointTwo() {
        LiveBridge live = closingBridge;
        closingBridge = null;
        if (live != null) {
            int freed = live.destroyPipelinesAtClose();
            if (DIAG_ENABLED) {
                live.diagnosticPipelinesFreed(freed);
                pointTwoDiagnostic = live;
            }
        }
        return !deviceLost();
    }
}

