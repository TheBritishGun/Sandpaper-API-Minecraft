package dev.sandpaper.client.vk.port263.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Reads the encoder fields the frame model needs.
@Mixin(value = VulkanCommandEncoder.class, remap = false)
public interface PearlEncoderAccess {

    @Accessor(value = "currentCommandBuffer", remap = false)
    VkCommandBuffer sandpaper$currentCommandBuffer();

    @Accessor(value = "currentRenderPass", remap = false)
    VulkanRenderPass sandpaper$currentRenderPass();

    @Accessor(value = "currentSubmitIndex", remap = false)
    long sandpaper$currentSubmitIndex();

    @Accessor(value = "submitSemaphore", remap = false)
    long sandpaper$submitSemaphore();

    @Accessor(value = "device", remap = false)
    VulkanDevice sandpaper$device();
}
