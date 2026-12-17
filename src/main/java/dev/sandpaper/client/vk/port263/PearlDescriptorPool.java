package dev.sandpaper.client.vk.port263;

import dev.sandpaper.client.vk.DescriptorSetVersions;
import dev.sandpaper.client.vk.PipelinePort.BuildGate;
import java.nio.LongBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDevice;

record PearlDescriptorPool(int result, long handle, long[] sets, int setCount) {

    private static final int TYPE_COUNT = VK10.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT + 1;

    static int[] totals() {
        return new int[TYPE_COUNT];
    }

    static PearlDescriptorPool allocate(VkDevice device, long[] layouts, int[] descriptors,
            MemoryStack stack, BuildGate gate) {
        int count = 0;
        for (int total : descriptors) {
            if (total != 0) {
                count++;
            }
        }
        var sizes = VkDescriptorPoolSize.calloc(count, stack);
        int index = 0;
        for (int i = 0; i < descriptors.length; i++) {
            if (descriptors[i] != 0) {
                sizes.get(index).type(i).descriptorCount(descriptors[i] * DescriptorSetVersions.CAPACITY);
                index++;
            }
        }
        int setCount = layouts.length * DescriptorSetVersions.CAPACITY;
        var info = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(setCount).pPoolSizes(sizes);
        LongBuffer output = stack.callocLong(1);
        int result = gate.mayCreate() ? VK10.vkCreateDescriptorPool(device, info, null, output) : VK10.VK_NOT_READY;
        long pool = output.get(0);
        if (result != VK10.VK_SUCCESS) {
            return new PearlDescriptorPool(result, 0L, new long[0], layouts.length);
        }
        int allocation = VK10.VK_NOT_READY;
        try {
            var allocated = allocateSets(device, pool, layouts, setCount, stack, gate);
            allocation = allocated.result();
            return allocated;
        } finally {
            if (allocation != VK10.VK_SUCCESS && allocation != VK10.VK_ERROR_DEVICE_LOST && gate.mayDestroy()) {
                VK10.vkDestroyDescriptorPool(device, pool, null);
            }
        }
    }

    private static PearlDescriptorPool allocateSets(VkDevice device, long pool, long[] layouts, int count,
            MemoryStack stack, BuildGate gate) {
        LongBuffer layoutHandles = stack.mallocLong(count);
        fillLayoutHandles(layoutHandles, layouts, count);
        long[] sets = new long[count];
        var info = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                .descriptorPool(pool).pSetLayouts(layoutHandles);
        int result = gate.mayCreate() ? VK10.vkAllocateDescriptorSets(device, info, sets) : VK10.VK_NOT_READY;
        return new PearlDescriptorPool(result, result == VK10.VK_SUCCESS ? pool : 0L, sets, layouts.length);
    }

    static void fillLayoutHandles(LongBuffer layoutHandles, long[] layouts, int count) {
        if (layouts.length == 1) {
            long layout = layouts[0];
            for (int i = 0; i < count; i++) {
                layoutHandles.put(i, layout);
            }
            return;
        }
        for (int i = 0; i < count; i++) {
            layoutHandles.put(i, layouts[i % layouts.length]);
        }
    }

    long set(int version, int set) {
        return sets[version * setCount + set];
    }

    void destroy(VkDevice device, BuildGate gate) {
        if (handle != 0L && gate.mayDestroy()) {
            VK10.vkDestroyDescriptorPool(device, handle, null);
        }
    }
}
