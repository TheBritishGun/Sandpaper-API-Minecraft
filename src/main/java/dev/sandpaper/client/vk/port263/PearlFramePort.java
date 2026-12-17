package dev.sandpaper.client.vk.port263;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.sandpaper.api.vk.Barrier;
import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferDesc;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.BufferResult;
import dev.sandpaper.api.vk.BufferUse;
import dev.sandpaper.api.vk.Capability;
import dev.sandpaper.api.vk.ClientId;
import dev.sandpaper.api.vk.DescriptorLayout;
import dev.sandpaper.api.vk.FeatureAsk;
import dev.sandpaper.api.vk.IndexType;
import dev.sandpaper.api.vk.RecordPoint;
import dev.sandpaper.api.vk.SharingMode;
import dev.sandpaper.client.vk.BufferPort;
import dev.sandpaper.client.vk.CapabilityPort;
import dev.sandpaper.client.vk.PipelinePort;
import dev.sandpaper.client.vk.VkBridgeInstall;
import dev.sandpaper.client.vk.port263.mixin.PearlEncoderAccess;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryBudgetPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties2;

// The 26.3 port: frame reads and bridge buffers.
public final class PearlFramePort implements BufferPort, PipelinePort, PearlCaptureSink {

    public static final PearlFramePort INSTANCE = new PearlFramePort(PearlPort.INSTANCE);

    // VMA usage and flag values, the same numbers RenderPearl passes.
    private static final int USAGE_AUTO_PREFER_DEVICE = 8;

    private static final int USAGE_AUTO_PREFER_HOST = 9;

    private static final int FLAG_HOST_ACCESS_SEQUENTIAL_WRITE = 0x400;

    private static final int SHARING_EXCLUSIVE = 0;

    private static final int SHARING_CONCURRENT = 1;

    private final CapabilityPort base;

    // Render thread only: the one buffer the counter read fills.
    private final long[] counter = new long[1];

    // Render thread only: each buffer's handle, allocation and mapped pointer.
    final Map<BufferId, long[]> allocations = new IdentityHashMap<>();

    volatile PearlEncoderAccess encoder;

    volatile VkDevice device;

    volatile PearlComputePort compute;

    volatile boolean core12;

    volatile boolean core13;

    volatile boolean graphicsCompute;

    volatile long allocator;

    private volatile long semaphore;

    private long maxDrawIndirectCount = 1L;

    private volatile long lastFrame;

    private volatile long lastCompleted;

    private volatile boolean lost;

    private volatile boolean failed;

    PearlFramePort(CapabilityPort base) {
        this.base = base;
    }

    // Takes the encoder, its device and its submit semaphore once.
    public void attach(VulkanCommandEncoder source) {
        try {
            PearlEncoderAccess access = (PearlEncoderAccess) (Object) source;
            VulkanDevice owner = access.sandpaper$device();
            VkDevice vkDevice = owner.vkDevice();
            PearlPipelineDevice profile = PearlPipelineDevice.capture(vkDevice, base);
            if (!profile.core12()) {
                clearAttached();
                this.failed = true;
                return;
            }
            this.device = vkDevice;
            Capability adopted = base.capability();
            this.compute = new PearlComputePort(vkDevice, profile.properties(),
                    adopted == null ? 0L : adopted.deviceGeneration());
            this.core12 = true;
            this.core13 = profile.core13();
            this.graphicsCompute = profile.graphicsCompute();
            this.maxDrawIndirectCount = profile.properties().drawCount();
            this.allocator = owner.vma();
            this.semaphore = access.sandpaper$submitSemaphore();
            this.lastFrame = access.sandpaper$currentSubmitIndex();
            this.lastCompleted = 0L;
            this.encoder = access;
            if (VkBridgeInstall.DIAG_ENABLED) {
                VkBridgeInstall.diagnosticDeviceAttached();
            }
        } catch (RuntimeException | LinkageError fault) {
            clearAttached();
            this.failed = true;
        }
    }

    private void clearAttached() {
        device = null;
        compute = null;
        core12 = false;
        core13 = false;
        graphicsCompute = false;
        allocator = 0L;
        semaphore = 0L;
        encoder = null;
    }

    // Drops the encoder so later reads cannot touch it.
    public void detach() {
        this.encoder = null;
        this.core13 = false;
    }

    // Records a capture failure and empties the record.
    public void captureFailed() {
        this.failed = true;
    }

    @Override
    public void captureAttached(VulkanCommandEncoder encoder) {
        attach(encoder);
    }

    @Override
    public void captureDetached() {
        detach();
    }

    @Override
    public void capturePointTwo(boolean deviceUsable) {
        freeAllAtClose(deviceUsable);
    }

    // One failed flag empties every read of the base.
    @Override
    public Capability capability() {
        Capability read = base.capability();
        return failed ? null : read;
    }

    @Override
    public boolean granted(FeatureAsk ask) {
        boolean granted = base.granted(ask);
        return !failed && granted;
    }

    @Override
    public boolean deviceLost() {
        PearlComputePort port = compute;
        return lost || (port != null && port.lost()) || base.deviceLost();
    }

    @Override
    public boolean available() {
        boolean available = base.available();
        return !failed && available;
    }

    @Override
    public long frameIndex() {
        PearlEncoderAccess access = encoder;
        if (access == null) {
            return lastFrame;
        }
        try {
            long read = access.sandpaper$currentSubmitIndex();
            if (lastFrame != read) {
                lastFrame = read;
            }
            return read;
        } catch (RuntimeException | LinkageError fault) {
            return lastFrame;
        }
    }

    // The counter read has no wait: RenderPearl waits with vkWaitSemaphores.
    @Override
    public long completedIndex() {
        PearlEncoderAccess access = encoder;
        VkDevice created = device;
        if (access == null || created == null || lost) {
            return lastCompleted;
        }
        try {
            int result = VK12.vkGetSemaphoreCounterValue(created, semaphore, counter);
            if (result == VK10.VK_SUCCESS) {
                lastCompleted = counter[0];
            } else if (result == VK10.VK_ERROR_DEVICE_LOST) {
                lost = true;
            }
        } catch (RuntimeException | LinkageError fault) {
            return lastCompleted;
        }
        return lastCompleted;
    }

    @Override
    public RecordPoint recordPoint() {
        PearlEncoderAccess access = encoder;
        if (access == null) {
            return RecordPoint.NONE;
        }
        try {
            if (access.sandpaper$currentCommandBuffer() == null) {
                return RecordPoint.NONE;
            }
            return access.sandpaper$currentRenderPass() == null ? RecordPoint.OUTSIDE_PASS
                    : RecordPoint.INSIDE_PASS;
        } catch (RuntimeException | LinkageError fault) {
            return RecordPoint.NONE;
        }
    }

    @Override
    public BufferResult create(ClientId owner, BufferDesc desc, boolean hostVisible) {
        long made = allocator;
        if (made == 0L || lost) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        }
        long bufferHandle = 0L;
        long allocationHandle = 0L;
        long mapped = 0L;
        boolean registered = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            boolean concurrent = desc.sharing() == SharingMode.CONCURRENT
                    && desc.familyA() != desc.familyB();
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default();
            info.size(desc.sizeBytes());
            info.usage(usageOf(desc.uses()));
            info.sharingMode(concurrent ? SHARING_CONCURRENT : SHARING_EXCLUSIVE);
            IntBuffer families = null;
            if (concurrent) {
                families = stack.callocInt(2);
                families.put(0, desc.familyA());
                families.put(1, desc.familyB());
            }
            info.pQueueFamilyIndices(families);
            VmaAllocationCreateInfo wants = VmaAllocationCreateInfo.calloc(stack);
            wants.usage(hostVisible ? USAGE_AUTO_PREFER_HOST : USAGE_AUTO_PREFER_DEVICE);
            if (hostVisible) {
                wants.requiredFlags(VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                        | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                wants.flags(FLAG_HOST_ACCESS_SEQUENTIAL_WRITE);
            }
            LongBuffer handle = stack.callocLong(1);
            PointerBuffer allocation = stack.callocPointer(1);
            int result = Vma.vmaCreateBuffer(made, info, wants, handle, allocation, null);
            if (result != VK10.VK_SUCCESS) {
                if (result == VK10.VK_ERROR_DEVICE_LOST) {
                    lost = true;
                }
                return new BufferResult(result == VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY
                        ? BridgeStatus.REJECTED_BUDGET : BridgeStatus.NOT_READY, null);
            }
            bufferHandle = handle.get(0);
            allocationHandle = allocation.get(0);
            if (hostVisible) {
                PointerBuffer pointer = stack.callocPointer(1);
                result = Vma.vmaMapMemory(made, allocationHandle, pointer);
                if (result != VK10.VK_SUCCESS) {
                    if (result == VK10.VK_ERROR_DEVICE_LOST) {
                        lost = true;
                    }
                    return new BufferResult(BridgeStatus.NOT_READY, null);
                }
                mapped = pointer.get(0);
            }
            BufferId id = new BufferId(owner, desc.sizeBytes(), bufferHandle);
            allocations.put(id, new long[] {bufferHandle, allocationHandle, mapped});
            registered = true;
            return new BufferResult(BridgeStatus.OK, id);
        } catch (RuntimeException | LinkageError fault) {
            return new BufferResult(BridgeStatus.NOT_READY, null);
        } finally {
            if (!registered && bufferHandle != 0L) {
                releaseUnregistered(made, bufferHandle, allocationHandle, mapped);
            }
        }
    }

    // One destroy for a buffer that never reached the registry.
    private static void releaseUnregistered(long allocator, long buffer, long allocation, long mapped) {
        try {
            if (mapped != 0L) {
                Vma.vmaUnmapMemory(allocator, allocation);
            }
            Vma.vmaDestroyBuffer(allocator, buffer, allocation);
        } catch (RuntimeException | LinkageError fault) {
            return;
        }
    }

    @Override
    public BridgeStatus write(BufferId staging, long offset, byte[] src, int srcOffset, int length) {
        long[] entry = allocations.get(staging);
        BridgeStatus status = mapped(entry);
        if (status != BridgeStatus.OK) {
            return status;
        }
        try {
            ByteBuffer into = MemoryUtil.memByteBuffer(entry[2] + offset, length);
            into.put(src, srcOffset, length);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    @Override
    public BridgeStatus write(BufferId staging, long offset, MemorySegment src, long srcOffset,
            int length) {
        long[] entry = allocations.get(staging);
        BridgeStatus status = mapped(entry);
        if (status != BridgeStatus.OK) {
            return status;
        }
        try {
            MemorySegment into = MemorySegment.ofBuffer(
                    MemoryUtil.memByteBuffer(entry[2] + offset, length));
            MemorySegment.copy(src, srcOffset, into, 0L, length);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    // A live, host mapped allocation.
    private BridgeStatus mapped(long[] entry) {
        if (entry == null || allocator == 0L || lost) {
            return BridgeStatus.NOT_OWNER;
        }
        return entry[2] == 0L ? BridgeStatus.NOT_READY : BridgeStatus.OK;
    }

    @Override
    public BridgeStatus copy(BufferId src, long srcOffset, BufferId dst, long dstOffset,
            long byteCount) {
        long[] from = allocations.get(src);
        long[] to = allocations.get(dst);
        PearlEncoderAccess access = encoder;
        if (from == null || to == null) {
            return BridgeStatus.NOT_OWNER;
        }
        if (byteCount <= 0L || (from[0] == to[0] && srcOffset < dstOffset + byteCount
                && dstOffset < srcOffset + byteCount)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        VkCommandBuffer buffer = access == null ? null : access.sandpaper$currentCommandBuffer();
        if (buffer == null || lost) {
            return BridgeStatus.NO_COMMAND_BUFFER;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            region.srcOffset(srcOffset);
            region.dstOffset(dstOffset);
            region.size(byteCount);
            VK10.vkCmdCopyBuffer(buffer, from[0], to[0], region);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    private VkCommandBuffer currentBuffer() {
        PearlEncoderAccess access = encoder;
        if (access == null || deviceLost()) {
            return null;
        }
        try {
            return access.sandpaper$currentCommandBuffer();
        } catch (RuntimeException | LinkageError fault) {
            return null;
        }
    }

    @Override
    public Build build(ByteBuffer words, DescriptorLayout layout, BuildGate gate) {
        PearlComputePort port = compute;
        return port == null ? new Build(BridgeStatus.NOT_READY, null) : port.build(words, layout, gate);
    }

    @Override
    public boolean pipelineReady() {
        return compute != null;
    }

    @Override
    public boolean core12() {
        return core12;
    }

    @Override
    public boolean graphicsCompute() {
        return graphicsCompute;
    }

    @Override
    public boolean admitsLayout(DescriptorLayout layout) {
        PearlComputePort driver = compute;
        return driver != null && driver.admits(layout);
    }

    @Override
    public void destroyPipeline(Pipeline pipeline, BuildGate gate) {
        if (pipeline instanceof PearlComputePort.Handles handles) {
            handles.owner().destroy(handles, gate);
        }
    }

    @Override
    public void releaseHostResources(Pipeline pipeline) {
        if (pipeline instanceof PearlComputePort.Handles handles) {
            handles.releaseHost();
        }
    }

    // Shared entry check: command buffer, compute port and owned handles.
    private ComputeEntry entry(Pipeline pipeline) {
        VkCommandBuffer commands = currentBuffer();
        PearlComputePort port = compute;
        if (commands == null || port == null) {
            return new ComputeEntry(null, null, null, BridgeStatus.NO_COMMAND_BUFFER);
        }
        if (!(pipeline instanceof PearlComputePort.Handles handles) || handles.owner() != port) {
            return new ComputeEntry(null, null, null, BridgeStatus.NOT_OWNER);
        }
        return new ComputeEntry(commands, port, handles, BridgeStatus.OK);
    }

    private static final class ComputeEntry {
        final VkCommandBuffer commands;
        final PearlComputePort port;
        final PearlComputePort.Handles handles;
        final BridgeStatus refused;
        ComputeEntry(VkCommandBuffer commands, PearlComputePort port, PearlComputePort.Handles handles, BridgeStatus refused) {
            this.commands = commands;
            this.port = port;
            this.handles = handles;
            this.refused = refused;
        }
        VkCommandBuffer commands() { return commands; }
        PearlComputePort port() { return port; }
        PearlComputePort.Handles handles() { return handles; }
        BridgeStatus refused() { return refused; }
    }

    @Override
    public BridgeStatus bindCompute(Pipeline pipeline, List<BufferId> buffers) {
        ComputeEntry entry = entry(pipeline);
        if (entry.refused() != BridgeStatus.OK) {
            return entry.refused();
        }
        try {
            var attached = encoder;
            Capability active = capability();
            if (attached == null || active == null) {
                return BridgeStatus.NOT_READY;
            }
            long submitTag = attached.sandpaper$currentSubmitIndex();
            long completed = entry.handles().ordinary() == null ? 0L : completedIndex();
            if (deviceLost()) {
                return BridgeStatus.DEVICE_LOST;
            }
            return entry.port().bind(entry.commands(), submitTag, completed, active.deviceGeneration(),
                    entry.handles(), buffers);
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    @Override
    public BridgeStatus dispatch(Pipeline pipeline, int x, int y, int z) {
        ComputeEntry entry = entry(pipeline);
        if (entry.refused() != BridgeStatus.OK) {
            return entry.refused();
        }
        try {
            var attached = encoder;
            Capability active = capability();
            if (attached == null || active == null) {
                return BridgeStatus.NOT_READY;
            }
            long submitTag = attached.sandpaper$currentSubmitIndex();
            return entry.port().dispatch(entry.commands(), submitTag, active.deviceGeneration(),
                    entry.handles(), x, y, z);
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    @Override
    public BridgeStatus dispatchBatch(Pipeline pipeline, int[] groups) {
        ComputeEntry entry = entry(pipeline);
        if (entry.refused() != BridgeStatus.OK) {
            return entry.refused();
        }
        try {
            var attached = encoder;
            Capability active = capability();
            if (attached == null || active == null) {
                return BridgeStatus.NOT_READY;
            }
            long submitTag = attached.sandpaper$currentSubmitIndex();
            return entry.port().dispatch(entry.commands(), submitTag, active.deviceGeneration(),
                    entry.handles(), groups);
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    @Override
    public BridgeStatus barrier(Barrier barrier) {
        VkCommandBuffer commands = currentBuffer();
        if (commands == null) {
            return BridgeStatus.NO_COMMAND_BUFFER;
        }
        return PearlRecordPort.barrier(commands, barrier, coreBarrierPath());
    }

    // Live VkDevice Vulkan13 barrier entry, not the GPU apiVersion.
    private boolean coreBarrierPath() {
        return core13;
    }

    @Override
    public BridgeStatus drawIndexed(int indexCount, int instanceCount, int firstIndex,
            int vertexOffset, int firstInstance) {
        VkCommandBuffer commands = currentBuffer();
        return commands == null ? BridgeStatus.NO_COMMAND_BUFFER
                : PearlRecordPort.draw(commands, indexCount, instanceCount, firstIndex,
                        vertexOffset, firstInstance);
    }

    @Override
    public BridgeStatus drawIndexedIndirect(BufferId commands, long offset, int drawCount,
            int stride) {
        VkCommandBuffer commandBuffer = currentBuffer();
        if (commandBuffer == null) {
            return BridgeStatus.NO_COMMAND_BUFFER;
        }
        if (drawCount > maxDrawIndirectCount) {
            return BridgeStatus.REJECTED_LIMIT;
        }
        return PearlRecordPort.drawIndirect(commandBuffer, commands, offset, drawCount, stride);
    }

    @Override
    public BridgeStatus drawIndexedIndirectCount(BufferId commands, long offset,
            BufferId countBuffer, long countOffset, int maxDrawCount, int stride) {
        VkCommandBuffer commandBuffer = currentBuffer();
        if (commandBuffer == null) {
            return BridgeStatus.NO_COMMAND_BUFFER;
        }
        if (maxDrawCount > maxDrawIndirectCount) {
            return BridgeStatus.REJECTED_LIMIT;
        }
        return PearlRecordPort.drawIndirectCount(commandBuffer, commands, offset, countBuffer,
                countOffset, maxDrawCount, stride);
    }

    @Override
    public BridgeStatus bindVertexBuffer(BufferId buffer, long offset) {
        VkCommandBuffer commands = currentBuffer();
        return commands == null ? BridgeStatus.NO_COMMAND_BUFFER
                : PearlRecordPort.bindVertex(commands, buffer, offset);
    }

    @Override
    public BridgeStatus bindIndexBuffer(BufferId buffer, long offset, IndexType type) {
        VkCommandBuffer commands = currentBuffer();
        return commands == null ? BridgeStatus.NO_COMMAND_BUFFER
                : PearlRecordPort.bindIndex(commands, buffer, offset, type);
    }

    @Override
    public BridgeStatus fill(BufferId buffer, long offset, long byteCount, int value) {
        VkCommandBuffer commands = currentBuffer();
        return commands == null ? BridgeStatus.NO_COMMAND_BUFFER
                : PearlRecordPort.fill(commands, buffer, offset, byteCount, value);
    }

    private long[] bufferBackend(BufferId buffer) {
        return buffer == null ? null : allocations.get(buffer);
    }

    @Override
    public boolean canDestroy(BufferId buffer) {
        return bufferBackend(buffer) != null;
    }

    @Override
    public void destroy(BufferId buffer) {
        if (lost) {
            return;
        }
        long[] entry = allocations.remove(buffer);
        long made = allocator;
        if (entry == null || made == 0L) {
            return;
        }
        try {
            if (entry[2] != 0L) {
                Vma.vmaUnmapMemory(made, entry[1]);
            }
            Vma.vmaDestroyBuffer(made, entry[0], entry[1]);
        } catch (RuntimeException | LinkageError fault) {
            return;
        }
    }

    // Teardown point 2: frees what the counter never proved.
    void freeAllAtClose(boolean deviceUsable) {
        List<long[]> left = deviceUsable ? new ArrayList<>(allocations.values()) : List.of();
        allocations.clear();
        long made = allocator;
        clearAttached();
        int freed = 0;
        if (deviceUsable && made != 0L) {
            for (long[] entry : left) {
                try {
                    if (entry[2] != 0L) {
                        Vma.vmaUnmapMemory(made, entry[1]);
                    }
                    Vma.vmaDestroyBuffer(made, entry[0], entry[1]);
                    freed++;
                } catch (RuntimeException | LinkageError fault) {
                    continue;
                }
            }
        }
        if (VkBridgeInstall.DIAG_ENABLED) {
            VkBridgeInstall.diagnosticBuffersFreed(freed);
        }
    }

    @Override
    public long remainingDeviceLocalBytes() {
        VkDevice created = device;
        if (created == null || lost) {
            return -1L;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceMemoryProperties2 properties =
                    VkPhysicalDeviceMemoryProperties2.calloc(stack).sType$Default();
            VkPhysicalDeviceMemoryBudgetPropertiesEXT budget =
                    VkPhysicalDeviceMemoryBudgetPropertiesEXT.calloc(stack).sType$Default();
            properties.pNext(budget);
            VK11.vkGetPhysicalDeviceMemoryProperties2(created.getPhysicalDevice(), properties);
            long remaining = 0L;
            int heaps = properties.memoryProperties().memoryHeapCount();
            for (int heap = 0; heap < heaps; heap++) {
                int flags = properties.memoryProperties().memoryHeaps(heap).flags();
                if ((flags & VK10.VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) == 0) {
                    continue;
                }
                long limit = budget.heapBudget(heap);
                long used = budget.heapUsage(heap);
                remaining += Math.max(0L, limit - used);
            }
            return remaining;
        } catch (RuntimeException | LinkageError fault) {
            return -1L;
        }
    }

    private static int usageOf(List<BufferUse> uses) {
        int bits = 0;
        for (BufferUse use : uses) {
            if (use == BufferUse.TRANSFER_SRC) bits |= VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
            else if (use == BufferUse.TRANSFER_DST) bits |= VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
            else if (use == BufferUse.VERTEX) bits |= VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
            else if (use == BufferUse.INDEX) bits |= VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
            else if (use == BufferUse.UNIFORM) bits |= VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
            else if (use == BufferUse.STORAGE) bits |= VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
            else if (use == BufferUse.INDIRECT) bits |= VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
        }
        return bits == 0 ? VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT : bits;
    }
}
