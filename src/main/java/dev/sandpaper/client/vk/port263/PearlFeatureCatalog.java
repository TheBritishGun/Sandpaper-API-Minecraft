package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import dev.sandpaper.api.vk.AskKind;
import dev.sandpaper.api.vk.FeatureAsk;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceMaintenance4Features;
import org.lwjgl.vulkan.VkPhysicalDeviceSynchronization2Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

final class PearlFeatureCatalog {

    private static final VulkanPNextStruct CORE = VulkanFeatureSets.VK10_FEATURES_STRUCT;
    private static final VulkanPNextStruct VULKAN11 = VulkanFeatureSets.VK11_FEATURES_STRUCT;
    private static final VulkanPNextStruct VULKAN12 = VulkanFeatureSets.VK12_FEATURES_STRUCT;
    private static final VulkanPNextStruct SYNC2 = VulkanFeatureSets.SYNC2_FEATURES_STRUCT;
    private static final VulkanPNextStruct DYNAMIC = VulkanFeatureSets.DYNAMIC_RENDERING_FEATURES_STRUCT;
    private static final VulkanPNextStruct MAINTENANCE4 = new VulkanPNextStruct(
            VkPhysicalDeviceMaintenance4Features.class,
            VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_4_FEATURES,
            VkPhysicalDeviceMaintenance4Features.SIZEOF);

    private static final Map<String, VulkanFeature> FEATURES = Map.of(
            "multiDrawIndirect", core("multiDrawIndirect", VkPhysicalDeviceFeatures.MULTIDRAWINDIRECT),
            "drawIndirectFirstInstance", core("drawIndirectFirstInstance",
                    VkPhysicalDeviceFeatures.DRAWINDIRECTFIRSTINSTANCE),
            "shaderDrawParameters", new VulkanFeature(VULKAN11, "shaderDrawParameters",
                    VkPhysicalDeviceVulkan11Features.SHADERDRAWPARAMETERS),
            "timelineSemaphore", new VulkanFeature(VULKAN12, "timelineSemaphore",
                    VkPhysicalDeviceVulkan12Features.TIMELINESEMAPHORE),
            "hostQueryReset", new VulkanFeature(VULKAN12, "hostQueryReset",
                    VkPhysicalDeviceVulkan12Features.HOSTQUERYRESET),
            "drawIndirectCount", new VulkanFeature(VULKAN12, "drawIndirectCount",
                    VkPhysicalDeviceVulkan12Features.DRAWINDIRECTCOUNT),
            "bufferDeviceAddress", new VulkanFeature(VULKAN12, "bufferDeviceAddress",
                    VkPhysicalDeviceVulkan12Features.BUFFERDEVICEADDRESS),
            "synchronization2", new VulkanFeature(SYNC2, "synchronization2",
                    VkPhysicalDeviceSynchronization2Features.SYNCHRONIZATION2),
            "dynamicRendering", new VulkanFeature(DYNAMIC, "dynamicRendering",
                    VkPhysicalDeviceDynamicRenderingFeatures.DYNAMICRENDERING),
            "maintenance4", new VulkanFeature(MAINTENANCE4, "maintenance4",
                    VkPhysicalDeviceMaintenance4Features.MAINTENANCE4));

    private PearlFeatureCatalog() {
    }

    static VkPhysicalDeviceFeatures2 query(VulkanPhysicalDevice physical, MemoryStack stack) {
        VkPhysicalDeviceFeatures2 card = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();
        int apiVersion = PearlDeviceSupport.effectiveApiVersion(physical);
        int major = VK10.VK_API_VERSION_MAJOR(apiVersion);
        boolean hasVulkan13 = major > 1 || (major == 1 && VK10.VK_API_VERSION_MINOR(apiVersion) >= 3);
        VULKAN11.findOrCreateStructInPNextChain(card, stack);
        VULKAN12.findOrCreateStructInPNextChain(card, stack);
        if (hasVulkan13) {
            MAINTENANCE4.findOrCreateStructInPNextChain(card, stack);
        }
        SYNC2.findOrCreateStructInPNextChain(card, stack);
        DYNAMIC.findOrCreateStructInPNextChain(card, stack);
        VK12.vkGetPhysicalDeviceFeatures2(physical.vkPhysicalDevice(), card);
        return card;
    }

    static VulkanFeature feature(String name) {
        return FEATURES.get(name);
    }

    static VulkanFeature feature(FeatureAsk ask) {
        VulkanFeature found = FEATURES.get(ask.name());
        return found != null && kind(found) == ask.kind() ? found : null;
    }

    static boolean supports(AskKind kind, String name, VkPhysicalDeviceFeatures2 card) {
        VulkanFeature found = FEATURES.get(name);
        return found != null && kind(found) == kind && found.get(card);
    }

    static Set<FeatureAsk> enabled(FeatureSet selected) {
        Set<FeatureAsk> enabled = new LinkedHashSet<>();
        for (String extension : selected.extensions()) {
            enabled.add(new FeatureAsk(AskKind.DEVICE_EXTENSION, extension));
        }
        for (VulkanFeature feature : selected.features()) {
            AskKind kind = kind(feature);
            if (kind != null) {
                enabled.add(new FeatureAsk(kind, feature.name()));
            }
        }
        return Set.copyOf(enabled);
    }

    private static VulkanFeature core(String name, int offset) {
        return new VulkanFeature(CORE, name, (long) VkPhysicalDeviceFeatures2.FEATURES + offset);
    }

    private static AskKind kind(VulkanFeature feature) {
        VulkanPNextStruct struct = feature.struct();
        if (CORE.equals(struct)) {
            return AskKind.VULKAN_10_FEATURE;
        }
        if (VULKAN11.equals(struct)) {
            return AskKind.VULKAN_11_FEATURE;
        }
        if (VULKAN12.equals(struct)) {
            return AskKind.VULKAN_12_FEATURE;
        }
        // Vanilla already enabled these extensions on the 1.2 path.
        if (MAINTENANCE4.equals(struct) || SYNC2.equals(struct) || DYNAMIC.equals(struct)) {
            return AskKind.VULKAN_13_FEATURE;
        }
        return null;
    }
}
