package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import dev.sandpaper.api.vk.AskKind;
import dev.sandpaper.api.vk.DeviceLimits;
import dev.sandpaper.api.vk.FeatureAsk;
import dev.sandpaper.api.vk.QueueInfo;
import dev.sandpaper.client.vk.BufferSizeLimit;
import dev.sandpaper.client.vk.VkBridgeInstall;
import java.nio.IntBuffer;
import java.util.Set;
import java.util.function.LongSupplier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkMemoryHeap;
import org.lwjgl.vulkan.VkPhysicalDeviceLimits;
import org.lwjgl.vulkan.VkPhysicalDeviceMaintenance3Properties;
import org.lwjgl.vulkan.VkPhysicalDeviceMaintenance4Properties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDevicePushDescriptorPropertiesKHR;
import org.slf4j.LoggerFactory;

public final class PearlCapability {

    private static final String MEMORY_BUDGET = "VK_EXT_memory_budget";

    private static final String PUSH_DESCRIPTOR = "VK_KHR_push_descriptor";

    private static final String MAINTENANCE4_EXTENSION = "VK_KHR_maintenance4";

    private PearlCapability() {
    }

    static DeviceLimits limits(VulkanPhysicalDevice physical, Set<String> extensions,
            Set<FeatureAsk> enabled, Set<VulkanFeature> features, MemoryStack stack) {
        if (VkBridgeInstall.DIAG_ENABLED) {
            VkBridgeInstall.diagnosticSink(LoggerFactory.getLogger("sandpaper")::info);
        }
        VkPhysicalDeviceProperties properties = physical.vkPhysicalDeviceProperties();
        VkPhysicalDeviceLimits limits = properties.limits();
        IntBuffer groups = limits.maxComputeWorkGroupCount();
        return new DeviceLimits(
                properties.apiVersion(),
                maxBufferSize(PearlDeviceSupport.effectiveApiVersion(physical),
                        extensions.contains(MAINTENANCE4_EXTENSION), features,
                        () -> queryMaxBufferSize(physical, stack)),
                maxAllocationSize(physical, stack),
                deviceLocalHeapBytes(physical, stack),
                groups.get(0),
                groups.get(1),
                groups.get(2),
                limits.maxComputeWorkGroupInvocations(),
                maxPushDescriptors(physical, stack),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_10_FEATURE, "multiDrawIndirect")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_10_FEATURE, "drawIndirectFirstInstance")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_12_FEATURE, "drawIndirectCount")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_11_FEATURE, "shaderDrawParameters")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_12_FEATURE, "timelineSemaphore")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_13_FEATURE, "synchronization2")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_13_FEATURE, "dynamicRendering")),
                enabled.contains(new FeatureAsk(AskKind.VULKAN_12_FEATURE, "bufferDeviceAddress")),
                extensions.contains(MEMORY_BUDGET));
    }

    static QueueInfo queues(VulkanPhysicalDevice physical, boolean extraGranted, int extraIndex) {
        int graphics = PearlDeviceSupport.family(physical.graphicsQueueFamilyAndIndex());
        int compute = PearlDeviceSupport.family(physical.computeQueueFamilyAndIndex());
        int transfer = PearlDeviceSupport.family(physical.transferQueueFamilyAndIndex());
        boolean computeMatchesGraphics = compute >= 0 && compute == graphics;
        boolean transferIsDistinct = transfer >= 0 && transfer != graphics && transfer != compute;
        return new QueueInfo(graphics, compute, transfer, computeMatchesGraphics, transferIsDistinct,
                extraGranted, extraGranted ? extraIndex : -1);
    }

    public static long maxBufferSize(int effectiveVersion, boolean maintenance4Extension,
            Set<VulkanFeature> features, LongSupplier query) {
        return BufferSizeLimit.read(effectiveVersion,
                readable(effectiveVersion, maintenance4Extension, features), query);
    }

    private static boolean readable(int effectiveVersion, boolean maintenance4Extension,
            Set<VulkanFeature> features) {
        if (atLeast(effectiveVersion, 3)) {
            return true;
        }
        boolean maintenance4 = features.stream().anyMatch(feature -> "maintenance4".equals(feature.name()));
        return maintenance4 && maintenance4Extension;
    }

    private static boolean atLeast(int apiVersion, int minor) {
        int major = (apiVersion >>> 22) & 0x7F;
        int found = (apiVersion >>> 12) & 0x3FF;
        return major > 1 || (major == 1 && found >= minor);
    }

    private static long queryMaxBufferSize(VulkanPhysicalDevice physical, MemoryStack stack) {
        VkPhysicalDeviceMaintenance4Properties maintenance =
                VkPhysicalDeviceMaintenance4Properties.calloc(stack).sType$Default();
        VkPhysicalDeviceProperties2 properties =
                VkPhysicalDeviceProperties2.calloc(stack).sType$Default();
        properties.pNext(maintenance);
        VK11.vkGetPhysicalDeviceProperties2(physical.vkPhysicalDevice(), properties);
        return maintenance.maxBufferSize();
    }

    private static long maxAllocationSize(VulkanPhysicalDevice physical, MemoryStack stack) {
        VkPhysicalDeviceMaintenance3Properties maintenance =
                VkPhysicalDeviceMaintenance3Properties.calloc(stack).sType$Default();
        VkPhysicalDeviceProperties2 properties =
                VkPhysicalDeviceProperties2.calloc(stack).sType$Default();
        properties.pNext(maintenance);
        VK11.vkGetPhysicalDeviceProperties2(physical.vkPhysicalDevice(), properties);
        if (VkBridgeInstall.DIAG_ENABLED) {
            VkBridgeInstall.diagnosticAllocLimitRaw(maintenance.maxMemoryAllocationSize(),
                    maintenance.maxPerSetDescriptors());
        }
        return maintenance.maxMemoryAllocationSize();
    }

    private static long deviceLocalHeapBytes(VulkanPhysicalDevice physical, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
        VK10.vkGetPhysicalDeviceMemoryProperties(physical.vkPhysicalDevice(), memory);
        long best = 0L;
        for (int at = 0; at < memory.memoryHeapCount(); at++) {
            VkMemoryHeap heap = memory.memoryHeaps(at);
            if ((heap.flags() & VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) != 0) {
                best = Math.max(best, heap.size());
            }
        }
        return best;
    }

    private static int maxPushDescriptors(VulkanPhysicalDevice physical, MemoryStack stack) {
        if (!physical.hasDeviceExtension(PUSH_DESCRIPTOR)) {
            return 0;
        }
        VkPhysicalDevicePushDescriptorPropertiesKHR push =
                VkPhysicalDevicePushDescriptorPropertiesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceProperties2 properties =
                VkPhysicalDeviceProperties2.calloc(stack).sType$Default();
        properties.pNext(push);
        VK11.vkGetPhysicalDeviceProperties2(physical.vkPhysicalDevice(), properties);
        return push.maxPushDescriptors();
    }
}
