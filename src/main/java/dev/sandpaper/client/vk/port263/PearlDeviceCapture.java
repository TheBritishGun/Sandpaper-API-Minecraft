package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.sandpaper.client.vk.VkBridgeInstall;

// The capture and teardown bodies, kept out of the injectors.
public final class PearlDeviceCapture {

    private PearlDeviceCapture() {
    }

    // Attaches the port to the device encoder, never throwing.
    public static void attach(VulkanDevice device, PearlCaptureSink sink) {
        if (VkBridgeInstall.deviceLost()) {
            return;
        }
        try {
            sink.captureAttached(device.createCommandEncoder());
        } catch (Throwable failure) {
            record(sink);
        }
    }

    // Teardown point one: stop the worker, then detach the encoder.
    public static void teardown(PearlCaptureSink sink) {
        try {
            VkBridgeInstall.clear();
        } catch (Throwable failure) {
            record(sink);
        }
        try {
            sink.captureDetached();
        } catch (Throwable failure) {
            record(sink);
        }
    }

    // Teardown point two: free every remaining allocation, waiting on nothing.
    public static void teardownPointTwo(PearlCaptureSink sink) {
        try {
            boolean deviceUsable = VkBridgeInstall.teardownPointTwo();
            sink.capturePointTwo(deviceUsable);
        } catch (Throwable failure) {
            record(sink);
        }
    }

    // Records the failure without letting the record throw into close.
    private static void record(PearlCaptureSink sink) {
        try {
            sink.captureFailed();
        } catch (Throwable ignored) {
            return;
        }
    }
}
