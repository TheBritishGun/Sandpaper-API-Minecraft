package dev.sandpaper.client.vk.port262;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import dev.sandpaper.client.vk.VkBridgeInstall;

// The capture and teardown bodies, kept out of the injectors.
public final class BlazeDeviceCapture {

    private BlazeDeviceCapture() {
    }

    // Attaches the port to the device encoder, never throwing.
    public static void attach(VulkanDevice device) {
        if (VkBridgeInstall.deviceLost()) {
            return;
        }
        try {
            BlazeFramePort.INSTANCE.attach(device.createCommandEncoder());
        } catch (Throwable failure) {
            BlazeFramePort.INSTANCE.captureFailed();
        }
    }

    // Teardown point 1: stop the worker before detaching the encoder.
    public static void teardown() {
        try {
            VkBridgeInstall.clear();
        } catch (Throwable failure) {
            BlazeFramePort.INSTANCE.captureFailed();
        } finally {
            BlazeFramePort.INSTANCE.detach();
        }
    }

    // Teardown point 2: free every remaining allocation, waiting on nothing.
    public static void teardownPointTwo() {
        try {
            boolean deviceUsable = VkBridgeInstall.teardownPointTwo();
            BlazeFramePort.INSTANCE.freeAllAtClose(deviceUsable);
        } catch (Throwable failure) {
            BlazeFramePort.INSTANCE.captureFailed();
        }
    }
}
