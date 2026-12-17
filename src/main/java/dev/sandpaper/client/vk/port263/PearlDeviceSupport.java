package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import dev.sandpaper.api.vk.AskKind;
import dev.sandpaper.api.vk.DeviceAsks;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.IntIntPair;
import java.nio.IntBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VKCapabilitiesInstance;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

public final class PearlDeviceSupport implements DeviceAsks.DeviceSupport {

    private final VulkanPhysicalDevice physical;

    private final VkPhysicalDeviceFeatures2 card;

    private final int graphicsFamily;

    private final int computeFamily;

    private final int computeCount;

    private final int computeCapacity;

    PearlDeviceSupport(VulkanPhysicalDevice physical, VkPhysicalDeviceFeatures2 card,
            int computeCapacity) {
        this.physical = physical;
        this.card = card;
        this.graphicsFamily = family(physical.graphicsQueueFamilyAndIndex());
        this.computeFamily = family(physical.computeQueueFamilyAndIndex());
        Int2IntMap counts = physical.queueFamilyCreateInfoMap();
        this.computeCount = computeFamily < 0 ? -1 : counts.get(computeFamily);
        this.computeCapacity = computeCapacity;
    }

    static int computeCapacity(VulkanPhysicalDevice physical, MemoryStack stack) {
        int family = family(physical.computeQueueFamilyAndIndex());
        if (family < 0) {
            return 0;
        }
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical.vkPhysicalDevice(), count, null);
        VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical.vkPhysicalDevice(), count, families);
        return family < count.get(0) ? families.get(family).queueCount() : 0;
    }

    static int family(IntIntPair pair) {
        return pair == null ? -1 : pair.firstInt();
    }

    @Override
    public int apiVersion() {
        return effectiveApiVersion(physical);
    }

    static int effectiveApiVersion(VulkanPhysicalDevice physical) {
        int card = physical.vkPhysicalDeviceProperties().apiVersion();
        return effectiveApiVersion(instanceApiVersion(physical), card);
    }

    public static int effectiveApiVersion(int created, int card) {
        return Integer.compareUnsigned(created, card) <= 0 ? created : card;
    }

    // Zero means the created instance version is unknown.
    static int instanceApiVersion(VulkanPhysicalDevice physical) {
        VkPhysicalDevice device = physical.vkPhysicalDevice();
        if (device == null) {
            return 0;
        }
        VkInstance instance = device.getInstance();
        if (instance == null) {
            return 0;
        }
        VKCapabilitiesInstance capabilities = instance.getCapabilities();
        return capabilities == null ? 0 : capabilities.apiVersion;
    }

    @Override
    public boolean hasExtension(String name) {
        return physical.hasDeviceExtension(name);
    }

    @Override
    public boolean supports(AskKind kind, String name) {
        return PearlFeatureCatalog.supports(kind, name, card);
    }

    @Override
    public int graphicsFamily() {
        return graphicsFamily;
    }

    @Override
    public int computeFamily() {
        return computeFamily;
    }

    @Override
    public int computeQueueCount() {
        return computeCount;
    }

    @Override
    public int computeQueueCapacity() {
        return computeCapacity;
    }
}
