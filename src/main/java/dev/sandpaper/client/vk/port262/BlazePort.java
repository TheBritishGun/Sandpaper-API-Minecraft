package dev.sandpaper.client.vk.port262;

import dev.sandpaper.api.vk.AskKind;
import dev.sandpaper.api.vk.BackendKind;
import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.api.vk.DeviceAsks;
import dev.sandpaper.api.vk.DeviceLimits;
import dev.sandpaper.api.vk.FeatureAsk;
import dev.sandpaper.api.vk.QueueInfo;
import com.mojang.blaze3d.vulkan.init.VulkanFeature;
import dev.sandpaper.client.vk.CapabilityPort;
import dev.sandpaper.client.vk.VkBridgeInstall;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

// The 26.2 port: the record the create-device hook filled.
public final class BlazePort implements CapabilityPort {

    public static final BlazePort INSTANCE = new BlazePort();

    private static final class Published {
        final boolean failed;
        final Capability capability;
        final Set<FeatureAsk> grants;
        Published(boolean failed, Capability capability, Set<FeatureAsk> grants) {
            this.failed = failed;
            this.capability = capability;
            this.grants = grants;
        }
        boolean failed() { return failed; }
        Capability capability() { return capability; }
        Set<FeatureAsk> grants() { return grants; }
    }

    private static final class CreatePlan {
        private final DeviceAsks.Merged merged;
        private final int instanceVersion;

        private CreatePlan(DeviceAsks.Merged merged, int instanceVersion) {
            this.merged = merged;
            this.instanceVersion = instanceVersion;
        }
    }

    private final AtomicLong generation = new AtomicLong();
    private final ThreadLocal<CreatePlan> pending = new ThreadLocal<>();
    private volatile Published published = new Published(false, null, Set.of());

    BlazePort() {
    }

    @Override
    public Capability capability() {
        return published.capability();
    }

    // Both name and ask kind must match the published set.
    @Override
    public boolean granted(FeatureAsk ask) {
        return ask != null && published.grants().contains(ask);
    }

    @Override
    public boolean deviceLost() {
        return false;
    }

    @Override
    public boolean available() {
        return !published.failed();
    }

    void beginCreate() {
        finishCreate();
        published = new Published(false, null, Set.of());
    }

    DeviceAsks.Merged merge(DeviceAsks.DeviceSupport card) {
        DeviceAsks.Merged merged = DeviceAsks.merge(card);
        int instanceVersion = 0;
        if (VkBridgeInstall.DIAG_ENABLED && card instanceof BlazeDeviceSupport support) {
            instanceVersion = support.instanceApiVersion();
        }
        pending.set(new CreatePlan(merged, instanceVersion));
        return merged;
    }

    boolean hasCreatePlan() {
        return pending.get() != null;
    }

    // The created device, with every name it was made with.
    public void adopted(DeviceLimits limits, QueueInfo queues, Set<String> names) {
        publish(limits, queues, grantsOf(names));
    }

    void adopted(DeviceLimits limits, QueueInfo queues, Collection<String> extensions,
            Set<VulkanFeature> features) {
        publish(limits, queues, BlazeFeatureCatalog.grants(extensions, features));
    }

    private void publish(DeviceLimits limits, QueueInfo queues, Set<FeatureAsk> grants) {
        Capability capability = new Capability(BackendKind.VULKAN_26_2, limits, queues,
                generation.incrementAndGet());
        published = new Published(false, capability, grants);
        if (VkBridgeInstall.DIAG_ENABLED) {
            CreatePlan plan = pending.get();
            diagnosticPublished(capability.limits(), plan == null ? 0 : plan.instanceVersion);
        }
    }

    public static void diagnosticPublished(DeviceLimits limits, int instanceVersion) {
        int effectiveVersion = BlazeDeviceSupport.effectiveApiVersion(instanceVersion, limits.apiVersion());
        VkBridgeInstall.diagnosticAllocLimitPublished(limits.maxMemoryAllocationSize(), limits.maxBufferSize(),
                instanceVersion, effectiveVersion);
    }

    void finishCreate() {
        pending.remove();
    }

    // A hook failure leaves every grant false.
    void hookFailed() {
        finishCreate();
        published = new Published(true, null, Set.of());
    }

    // Extensions keep their kind; core features keep their carrying kind.
    private static Set<FeatureAsk> grantsOf(Set<String> names) {
        Set<FeatureAsk> grants = new LinkedHashSet<>();
        for (String name : names) {
            grants.add(new FeatureAsk(kindOf(name), name));
        }
        return Set.copyOf(grants);
    }

    // Names only. The create path classifies by struct.
    private static AskKind kindOf(String name) {
        return switch (name) {
            case "multiDrawIndirect", "drawIndirectFirstInstance" -> AskKind.VULKAN_10_FEATURE;
            case "shaderDrawParameters" -> AskKind.VULKAN_11_FEATURE;
            case "timelineSemaphore", "hostQueryReset", "drawIndirectCount",
                    "bufferDeviceAddress" -> AskKind.VULKAN_12_FEATURE;
            case "maintenance4", "synchronization2", "dynamicRendering" -> AskKind.VULKAN_13_FEATURE;
            default -> AskKind.DEVICE_EXTENSION;
        };
    }
}
