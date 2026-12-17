package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import dev.sandpaper.api.vk.BackendKind;
import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.api.vk.DeviceAsks;
import dev.sandpaper.api.vk.DeviceLimits;
import dev.sandpaper.api.vk.FeatureAsk;
import dev.sandpaper.client.vk.CapabilityPort;
import dev.sandpaper.client.vk.VkBridgeInstall;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.lwjgl.system.MemoryStack;

public final class PearlPort implements CapabilityPort {

    public static final PearlPort INSTANCE = new PearlPort(PearlPort::mergeOnDevice);

    private static final class Published {
        final boolean available;
        final Capability capability;
        final Set<FeatureAsk> enabled;
        Published(boolean available, Capability capability, Set<FeatureAsk> enabled) {
            this.available = available;
            this.capability = capability;
            this.enabled = enabled;
        }
        boolean available() { return available; }
        Capability capability() { return capability; }
        Set<FeatureAsk> enabled() { return enabled; }
    }

    private final AtomicLong generation = new AtomicLong();
    private final ThreadLocal<Boolean> pending = new ThreadLocal<>();
    private volatile Published published = new Published(true, null, Set.of());

    private final Function<VulkanPhysicalDevice, DeviceAsks.Merged> planDevice;

    PearlPort(Function<VulkanPhysicalDevice, DeviceAsks.Merged> planDevice) {
        this.planDevice = planDevice;
    }

    @Override
    public Capability capability() {
        return published.capability();
    }

    @Override
    public boolean granted(FeatureAsk ask) {
        return ask != null && published.enabled().contains(ask);
    }

    @Override
    public boolean deviceLost() {
        return false;
    }

    @Override
    public boolean available() {
        return published.available();
    }

    public FeatureSet merge(FeatureSet selected, VulkanPhysicalDevice physical) {
        pending.remove();
        published = new Published(true, null, Set.of());
        DeviceAsks.Merged merged = planDevice.apply(physical);
        Set<String> extensions = new LinkedHashSet<>(selected.extensions());
        extensions.addAll(merged.extensions());
        Set<VulkanFeature> features = new LinkedHashSet<>(selected.features());
        for (FeatureAsk ask : merged.features()) {
            features.add(PearlFeatureCatalog.feature(ask));
        }
        pending.set(Boolean.TRUE);
        return new FeatureSet(selected.name(), extensions, features, selected.condition());
    }

    private static DeviceAsks.Merged mergeOnDevice(VulkanPhysicalDevice physical) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return DeviceAsks.merge(new PearlDeviceSupport(
                    physical, PearlFeatureCatalog.query(physical, stack),
                    PearlDeviceSupport.computeCapacity(physical, stack)));
        }
    }

    public Int2IntMap queues(Int2IntMap original) {
        return original;
    }

    public void created(FeatureSet selected, VulkanPhysicalDevice physical) {
        Boolean plan = pending.get();
        pending.remove();
        if (plan == null) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            Set<FeatureAsk> enabled = PearlFeatureCatalog.enabled(selected);
            Capability capability = new Capability(BackendKind.VULKAN_26_3,
                    PearlCapability.limits(physical, selected.extensions(), enabled, selected.features(), stack),
                    PearlCapability.queues(physical, false, -1), generation.incrementAndGet());
            published = new Published(true, capability, enabled);
            if (VkBridgeInstall.DIAG_ENABLED) {
                diagnosticPublished(capability.limits(), PearlDeviceSupport.instanceApiVersion(physical));
            }
        }
    }

    public static void diagnosticPublished(DeviceLimits limits, int instanceVersion) {
        int effectiveVersion = PearlDeviceSupport.effectiveApiVersion(instanceVersion, limits.apiVersion());
        VkBridgeInstall.diagnosticAllocLimitPublished(limits.maxMemoryAllocationSize(), limits.maxBufferSize(),
                instanceVersion, effectiveVersion);
    }

    public void hookFailed() {
        pending.remove();
        published = new Published(false, null, Set.of());
    }
}
