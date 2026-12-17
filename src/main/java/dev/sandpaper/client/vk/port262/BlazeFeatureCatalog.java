package dev.sandpaper.client.vk.port262;

import com.mojang.blaze3d.vulkan.VulkanPhysicalDevice;
import com.mojang.blaze3d.vulkan.init.VulkanFeature;
import com.mojang.blaze3d.vulkan.init.VulkanPNextStruct;
import dev.sandpaper.api.vk.AskKind;
import dev.sandpaper.api.vk.FeatureAsk;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkPhysicalDeviceDynamicRenderingFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceSynchronization2Features;
import org.lwjgl.vulkan.VkPhysicalDeviceMaintenance4Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

// Mojang's feature type for every core feature asked.
final class BlazeFeatureCatalog {

    // Each tag is the LWJGL constant of its struct.
    private static final int CORE_STYPE = VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;

    private static final int VULKAN11_STYPE = VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES;

    private static final int VULKAN12_STYPE = VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES;

    private static final int MAINTENANCE4_STYPE =
            VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_MAINTENANCE_4_FEATURES;

    private static final int SYNC2_STYPE = VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES;

    private static final int DYNAMIC_RENDERING_STYPE =
            VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES;

    private static final VulkanPNextStruct CORE =
            new VulkanPNextStruct(CORE_STYPE, VkPhysicalDeviceFeatures2.SIZEOF);

    private static final VulkanPNextStruct VULKAN11 =
            new VulkanPNextStruct(VULKAN11_STYPE, VkPhysicalDeviceVulkan11Features.SIZEOF);

    private static final VulkanPNextStruct VULKAN12 =
            new VulkanPNextStruct(VULKAN12_STYPE, VkPhysicalDeviceVulkan12Features.SIZEOF);

    private static final VulkanPNextStruct MAINTENANCE4 =
            new VulkanPNextStruct(MAINTENANCE4_STYPE, VkPhysicalDeviceMaintenance4Features.SIZEOF);

    private static final VulkanPNextStruct SYNC2 =
            new VulkanPNextStruct(SYNC2_STYPE, VkPhysicalDeviceSynchronization2Features.SIZEOF);

    private static final VulkanPNextStruct DYNAMIC_RENDERING =
            new VulkanPNextStruct(DYNAMIC_RENDERING_STYPE,
                    VkPhysicalDeviceDynamicRenderingFeatures.SIZEOF);

    private static final class Entry {
        final AskKind kind;
        final VulkanFeature feature;
        Entry(AskKind kind, VulkanFeature feature) {
            this.kind = kind;
            this.feature = feature;
        }
        AskKind kind() { return kind; }
        VulkanFeature feature() { return feature; }
    }

    private static final Map<String, Entry> FEATURES = build();

    private BlazeFeatureCatalog() {
    }

    private static Map<String, Entry> build() {
        Map<String, Entry> map = new LinkedHashMap<>();
        add(map, AskKind.VULKAN_10_FEATURE, CORE, "multiDrawIndirect",
                VkPhysicalDeviceFeatures.MULTIDRAWINDIRECT);
        add(map, AskKind.VULKAN_10_FEATURE, CORE, "drawIndirectFirstInstance",
                VkPhysicalDeviceFeatures.DRAWINDIRECTFIRSTINSTANCE);
        add(map, AskKind.VULKAN_11_FEATURE, VULKAN11, "shaderDrawParameters",
                VkPhysicalDeviceVulkan11Features.SHADERDRAWPARAMETERS);
        add(map, AskKind.VULKAN_12_FEATURE, VULKAN12, "timelineSemaphore",
                VkPhysicalDeviceVulkan12Features.TIMELINESEMAPHORE);
        add(map, AskKind.VULKAN_12_FEATURE, VULKAN12, "hostQueryReset",
                VkPhysicalDeviceVulkan12Features.HOSTQUERYRESET);
        add(map, AskKind.VULKAN_12_FEATURE, VULKAN12, "drawIndirectCount",
                VkPhysicalDeviceVulkan12Features.DRAWINDIRECTCOUNT);
        add(map, AskKind.VULKAN_12_FEATURE, VULKAN12, "bufferDeviceAddress",
                VkPhysicalDeviceVulkan12Features.BUFFERDEVICEADDRESS);
        add(map, AskKind.VULKAN_13_FEATURE, MAINTENANCE4, "maintenance4",
                VkPhysicalDeviceMaintenance4Features.MAINTENANCE4);
        add(map, AskKind.VULKAN_13_FEATURE, SYNC2, "synchronization2",
                VkPhysicalDeviceSynchronization2Features.SYNCHRONIZATION2);
        add(map, AskKind.VULKAN_13_FEATURE, DYNAMIC_RENDERING, "dynamicRendering",
                VkPhysicalDeviceDynamicRenderingFeatures.DYNAMICRENDERING);
        return Map.copyOf(map);
    }

    private static void add(Map<String, Entry> map, AskKind kind, VulkanPNextStruct struct,
            String name, int offset) {
        long at = Integer.toUnsignedLong(offset);
        if (kind == AskKind.VULKAN_10_FEATURE) {
            at += VkPhysicalDeviceFeatures2.FEATURES;
        }
        map.put(name, new Entry(kind, new VulkanFeature(struct, name, at)));
    }

    // The card's own answers for every feature this catalog names.
    static VkPhysicalDeviceFeatures2 query(VulkanPhysicalDevice physical, MemoryStack stack) {
        VkPhysicalDeviceFeatures2 card = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default();
        int apiVersion = BlazeDeviceSupport.effectiveApiVersion(physical);
        int major = VK10.VK_API_VERSION_MAJOR(apiVersion);
        boolean hasVulkan13 = major > 1 || (major == 1 && VK10.VK_API_VERSION_MINOR(apiVersion) >= 3);
        for (Entry one : FEATURES.values()) {
            VulkanPNextStruct struct = one.feature().struct();
            if (struct == CORE) {
                continue;
            }
            if (struct != MAINTENANCE4 || hasVulkan13) {
                struct.findOrCreateStructInPNextChain(card, stack);
            }
        }
        VK12.vkGetPhysicalDeviceFeatures2(physical.vkPhysicalDevice(), card);
        return card;
    }

    static VulkanFeature feature(String name) {
        Entry one = FEATURES.get(name);
        return one == null ? null : one.feature();
    }

    // True when this catalog knows the name, kind, and card.
    static boolean supports(AskKind kind, String name, VkPhysicalDeviceFeatures2 card) {
        Entry one = FEATURES.get(name);
        return one != null && one.kind() == kind && one.feature().get(card);
    }

    // Match a struct by its sType.
    static AskKind kind(VulkanFeature feature) {
        if (feature == null || feature.struct() == null) {
            return null;
        }
        int sType = feature.struct().sType();
        if (sType == CORE_STYPE) {
            return AskKind.VULKAN_10_FEATURE;
        }
        if (sType == VULKAN11_STYPE) {
            return AskKind.VULKAN_11_FEATURE;
        }
        if (sType == VULKAN12_STYPE) {
            return AskKind.VULKAN_12_FEATURE;
        }
        if (sType == MAINTENANCE4_STYPE || sType == SYNC2_STYPE || sType == DYNAMIC_RENDERING_STYPE) {
            return AskKind.VULKAN_13_FEATURE;
        }
        return null;
    }

    static Set<FeatureAsk> grants(Collection<String> extensions, Collection<VulkanFeature> features) {
        Set<FeatureAsk> grants = new LinkedHashSet<>();
        for (String extension : extensions) {
            grants.add(new FeatureAsk(AskKind.DEVICE_EXTENSION, extension));
        }
        for (VulkanFeature feature : features) {
            AskKind kind = kind(feature);
            if (kind != null) {
                grants.add(new FeatureAsk(kind, feature.name()));
            }
        }
        return Set.copyOf(grants);
    }
}
