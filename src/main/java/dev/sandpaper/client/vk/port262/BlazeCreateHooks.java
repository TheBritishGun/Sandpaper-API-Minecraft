package dev.sandpaper.client.vk.port262;

import com.mojang.blaze3d.vulkan.VulkanPhysicalDevice;
import com.mojang.blaze3d.vulkan.init.VulkanFeature;
import dev.sandpaper.api.vk.DeviceAsks;
import dev.sandpaper.api.vk.FeatureAsk;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import java.nio.IntBuffer;
import java.util.Collection;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

public final class BlazeCreateHooks {

    private BlazeCreateHooks() {
    }

    public static void ask(Collection<String> extensions, VulkanPhysicalDevice physical,
            Set<VulkanFeature> features) {
        BlazePort port = BlazePort.INSTANCE;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            port.beginCreate();
            VkPhysicalDeviceFeatures2 card = BlazeFeatureCatalog.query(physical, stack);
            DeviceAsks.Merged merged = port.merge(
                    new BlazeDeviceSupport(physical, card, computeCapacity(physical, stack)));
            extensions.addAll(merged.extensions());
            for (FeatureAsk ask : merged.features()) {
                VulkanFeature feature = BlazeFeatureCatalog.feature(ask.name());
                if (feature != null) {
                    features.add(feature);
                }
            }
        } catch (Throwable failure) {
            port.hookFailed();
        }
    }

    // A null queue map is passed through.
    public static Int2IntMap extraQueue(Int2IntMap original) {
        return original;
    }

    public static void created(Collection<String> extensions, VulkanPhysicalDevice physical,
            Set<VulkanFeature> features, boolean created) {
        BlazePort port = BlazePort.INSTANCE;
        try {
            if (!created) {
                port.hookFailed();
                return;
            }
            if (!port.hasCreatePlan()) {
                return;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                port.adopted(
                        BlazeCapability.limits(physical, extensions, features, stack),
                        BlazeCapability.queues(physical, false, -1),
                        extensions,
                        features);
            }
        } catch (Throwable failure) {
            port.hookFailed();
        } finally {
            port.finishCreate();
        }
    }

    // The card's queue count for the compute family, or zero.
    private static int computeCapacity(VulkanPhysicalDevice physical, MemoryStack stack) {
        int family = BlazeDeviceSupport.family(physical.computeQueueFamilyAndIndex());
        if (family < 0) {
            return 0;
        }
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical.vkPhysicalDevice(), count, null);
        VkQueueFamilyProperties.Buffer families =
                VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical.vkPhysicalDevice(), count, families);
        return family < families.capacity() ? families.get(family).queueCount() : 0;
    }
}
