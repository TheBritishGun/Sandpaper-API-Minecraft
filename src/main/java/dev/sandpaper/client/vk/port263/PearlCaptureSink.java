package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;

// Capture callback interface invoked by device hooks.
interface PearlCaptureSink {

    // Takes the encoder of a new device.
    void captureAttached(VulkanCommandEncoder encoder);

    // Stops every read before the device goes.
    void captureDetached();

    // Records a failed capture or teardown.
    void captureFailed();

    // Teardown point two: frees what the counter never proved.
    void capturePointTwo(boolean deviceUsable);
}
