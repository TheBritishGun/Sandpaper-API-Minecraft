package dev.sandpaper.api.vk;

public record DeviceLimits(
        int apiVersion,
        long maxBufferSize,
        long maxMemoryAllocationSize,
        long deviceLocalHeapBytes,
        int maxComputeWorkGroupCountX,
        int maxComputeWorkGroupCountY,
        int maxComputeWorkGroupCountZ,
        int maxComputeWorkGroupInvocations,
        int maxPushDescriptors,
        boolean multiDrawIndirect,
        boolean drawIndirectFirstInstance,
        boolean drawIndirectCount,
        boolean shaderDrawParameters,
        boolean timelineSemaphore,
        boolean synchronization2,
        boolean dynamicRendering,
        boolean bufferDeviceAddress,
        boolean memoryBudget) {
}
