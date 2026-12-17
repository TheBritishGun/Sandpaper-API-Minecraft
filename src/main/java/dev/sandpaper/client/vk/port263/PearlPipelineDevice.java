package dev.sandpaper.client.vk.port263;

import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.client.vk.CapabilityPort;
import dev.sandpaper.client.vk.PipelineCacheStore.DriverKey;
import dev.sandpaper.client.vk.PipelineDescriptorLimits;
import java.nio.IntBuffer;
import java.util.function.Consumer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

record PearlPipelineDevice(boolean core12, boolean core13, boolean graphicsCompute,
        StaticProperties properties) {

    record StaticProperties(int apiVersion, PipelineDescriptorLimits descriptors, long drawCount,
            long uniformRange, long storageRange, DriverKey cacheKey) {
    }

    static PearlPipelineDevice capture(VkDevice device, CapabilityPort owner) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Capability selected = owner.capability();
            var caps = device.getCapabilities();
            boolean pushEnabled = caps.VK_KHR_push_descriptor && selected != null;
            int push = pushEnabled ? selected.limits().maxPushDescriptors() : 0;
            StaticProperties properties = readProperties(stack,
                    props -> VK10.vkGetPhysicalDeviceProperties(device.getPhysicalDevice(), props), push);
            boolean core12 = caps.Vulkan12
                    && Integer.compareUnsigned(properties.apiVersion(), VK12.VK_API_VERSION_1_2) >= 0;
            boolean core13 = caps.Vulkan13 && caps.vkCmdPipelineBarrier2 != 0L;
            boolean compute = selected != null
                    && familySupportsCompute(device, selected.queues().graphicsFamily(), stack);
            return new PearlPipelineDevice(core12, core13, compute, properties);
        }
    }

    static StaticProperties readProperties(MemoryStack stack, Consumer<VkPhysicalDeviceProperties> query, int push) {
        VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
        query.accept(props);
        VkPhysicalDeviceLimits limits = props.limits();
        var all = new PipelineDescriptorLimits.Counts(limits.maxDescriptorSetStorageBuffers(),
                limits.maxDescriptorSetUniformBuffers(), limits.maxDescriptorSetStorageImages(),
                limits.maxDescriptorSetSampledImages(), limits.maxDescriptorSetSamplers());
        var stage = new PipelineDescriptorLimits.Counts(limits.maxPerStageDescriptorStorageBuffers(),
                limits.maxPerStageDescriptorUniformBuffers(), limits.maxPerStageDescriptorStorageImages(),
                limits.maxPerStageDescriptorSampledImages(), limits.maxPerStageDescriptorSamplers());
        var descriptors = new PipelineDescriptorLimits(all, stage, limits.maxPerStageResources(),
                limits.maxBoundDescriptorSets(), limits.maxPushConstantsSize(), push);
        byte[] uuid = new byte[VK10.VK_UUID_SIZE];
        props.pipelineCacheUUID().get(uuid);
        var cacheKey = new DriverKey(props.vendorID(), props.deviceID(), props.driverVersion(), uuid);
        long drawCount = Integer.toUnsignedLong(limits.maxDrawIndirectCount());
        return new StaticProperties(props.apiVersion(), descriptors, drawCount,
                Integer.toUnsignedLong(limits.maxUniformBufferRange()),
                Integer.toUnsignedLong(limits.maxStorageBufferRange()), cacheKey);
    }

    private static boolean familySupportsCompute(VkDevice device, int family, MemoryStack stack) {
        if (family < 0) {
            return false;
        }
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device.getPhysicalDevice(), count, null);
        if (family >= count.get(0)) {
            return false;
        }
        VkQueueFamilyProperties.Buffer props = VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(device.getPhysicalDevice(), count, props);
        return family < count.get(0) && (props.get(family).queueFlags() & VK10.VK_QUEUE_COMPUTE_BIT) != 0;
    }
}
