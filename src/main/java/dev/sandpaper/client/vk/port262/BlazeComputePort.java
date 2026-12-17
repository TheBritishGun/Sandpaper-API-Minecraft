package dev.sandpaper.client.vk.port262;

import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.DescriptorBinding;
import dev.sandpaper.api.vk.DescriptorKind;
import dev.sandpaper.api.vk.DescriptorLayout;
import dev.sandpaper.client.vk.DescriptorSetVersions;
import dev.sandpaper.client.vk.LayoutShares;
import dev.sandpaper.client.vk.PipelineCacheStore;
import dev.sandpaper.client.vk.PipelineDescriptorLimits;
import dev.sandpaper.client.vk.PipelineDescriptorLimits.Path;
import dev.sandpaper.client.vk.PipelinePort;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRPushDescriptor;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPipelineCacheCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

final class BlazeComputePort {

    // VK_ERROR_INVALID_SHADER_NV: the driver refused the module itself.
    private static final int INVALID_SHADER = -1000012000;

    // Constant write structs; rows are filled per bind.
    record Handles(BlazeComputePort owner, long pipeline, LayoutShares.Lease shared,
            List<DescriptorBinding> bindings, OrdinarySets ordinary,
            VkWriteDescriptorSet.Buffer writes, VkDescriptorBufferInfo.Buffer rows,
            boolean[] hostReleased) implements PipelinePort.Pipeline {

        long layout() {
            return shared.pipelineLayout();
        }

        // Frees all native host allocations once.
        boolean releaseHost() {
            if (hostReleased[0]) {
                return false;
            }
            hostReleased[0] = true;
            free(writes, rows);
            return true;
        }
    }

    record OrdinarySets(BlazeDescriptorPool pool, DescriptorSetVersions versions) {
    }

    private static final class CompileHandles {
        final long layout;
        final long shader;
        CompileHandles(long layout, long shader) {
            this.layout = layout;
            this.shader = shader;
        }
        long layout() { return layout; }
        long shader() { return shader; }
    }

    private final VkDevice device;
    private final PipelineDescriptorLimits descriptors;
    private final long generation;
    private final long maxUniformRange;
    private final long maxStorageRange;
    private final PipelineCacheStore.DriverKey cacheKey;
    private final LayoutShares layouts = new LayoutShares();
    private long cacheHandle;
    // Tests point this at a temp folder.
    java.nio.file.Path cacheFolder;
    private volatile boolean lost = false;

    private VkCommandBuffer boundBuffer = null;
    private long boundFrame = 0L;
    private Handles boundPipeline = null;
    private int boundSlot = DescriptorSetVersions.FULL;

    BlazeComputePort(VkDevice device, BlazePipelineDevice.StaticProperties properties, long generation) {
        this.device = device;
        this.descriptors = properties.descriptors();
        this.generation = generation;
        this.maxUniformRange = properties.uniformRange();
        this.maxStorageRange = properties.storageRange();
        this.cacheKey = properties.cacheKey();
    }

    boolean admits(DescriptorLayout layout) {
        return descriptors.admits(layout);
    }

    boolean lost() {
        return lost;
    }

    PipelinePort.Build build(ByteBuffer words, DescriptorLayout layout, PipelinePort.BuildGate gate) {
        LayoutShares.Lease shared = null;
        long shader = 0L;
        long pipeline = 0L;
        OrdinarySets ordinary = null;
        boolean keep = false;
        VkWriteDescriptorSet.Buffer writes = null;
        VkDescriptorBufferInfo.Buffer rows = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer output = stack.callocLong(1);
            List<DescriptorBinding> bindings = layout.bindings();
            Path path = descriptors.choose(layout);
            LayoutShares.Lease taken = layouts.acquire(layout, () -> makeLayouts(stack, bindings, path, gate));
            if (taken.result() != VK10.VK_SUCCESS) {
                return fail(taken.result());
            }
            shared = taken;
            int result;
            if (path == Path.ORDINARY && !bindings.isEmpty()) {
                DescriptorSetVersions pins = new DescriptorSetVersions(DescriptorSetVersions.CAPACITY,
                        bindings.size(), generation);
                var pool = createPool(stack, bindings, shared.set(), gate);
                if (pool.result() != VK10.VK_SUCCESS) {
                    return fail(pool.result());
                }
                ordinary = new OrdinarySets(pool, pins);
            }
            output.put(0, 0L);
            result = createShader(stack, words, output, gate);
            if (result != VK10.VK_SUCCESS) {
                return fail(result);
            }
            shader = output.get(0);
            output.put(0, 0L);
            result = createPipeline(stack, new CompileHandles(shared.pipelineLayout(), shader), output, gate);
            if (result != VK10.VK_SUCCESS) {
                return fail(result);
            }
            pipeline = output.get(0);
            rows = hostRowCount(ordinary, bindings) == 0 ? null
                    : VkDescriptorBufferInfo.calloc(bindings.size());
            writes = writeTemplate(bindings, rows);
            Handles ready = new Handles(this, pipeline, shared, bindings, ordinary, writes,
                    rows, new boolean[1]);
            keep = true;
            return new PipelinePort.Build(BridgeStatus.OK, ready);
        } catch (RuntimeException | LinkageError failure) {
            return new PipelinePort.Build(BridgeStatus.NOT_AVAILABLE, null, true);
        } finally {
            if (shader != 0L && gate.mayDestroy()) {
                VK10.vkDestroyShaderModule(device, shader, null);
            }
            if (!keep) {
                destroy(pipeline, shared, ordinary, gate);
                free(writes, rows);
            }
        }
    }

    // Builds both shared layouts, or neither.
    private LayoutShares.Made makeLayouts(MemoryStack stack, List<DescriptorBinding> bindings, Path path,
            PipelinePort.BuildGate gate) {
        LongBuffer output = stack.callocLong(1);
        long set = 0L;
        long pipelineLayout = 0L;
        boolean made = false;
        try {
            int result = createSet(stack, bindings, output, path, gate);
            if (result == VK10.VK_SUCCESS) {
                set = output.get(0);
                output.put(0, 0L);
                result = createLayout(stack, set, output, gate);
                if (result == VK10.VK_SUCCESS) {
                    pipelineLayout = output.get(0);
                }
            }
            made = result == VK10.VK_SUCCESS;
            return new LayoutShares.Made(result, set, pipelineLayout);
        } finally {
            if (!made) {
                destroyLayouts(set, pipelineLayout, gate);
            }
        }
    }

    // Only the push path reads host rows.
    static int hostRowCount(OrdinarySets ordinary, List<DescriptorBinding> bindings) {
        return ordinary == null ? bindings.size() : 0;
    }

    // Constant part of each push descriptor write, built once.
    private static VkWriteDescriptorSet.Buffer writeTemplate(List<DescriptorBinding> bindings,
            VkDescriptorBufferInfo.Buffer rows) {
        if (rows == null) {
            return null;
        }
        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(bindings.size());
        for (int i = 0; i < bindings.size(); i++) {
            DescriptorBinding binding = bindings.get(i);
            writes.get(i).sType$Default().dstBinding(binding.binding())
                    .descriptorType(type(binding.kind())).descriptorCount(1)
                    .pBufferInfo(rows.slice(i, 1));
        }
        return writes;
    }

    // Free host structs even after device loss.
    private static void free(VkWriteDescriptorSet.Buffer writes, VkDescriptorBufferInfo.Buffer rows) {
        if (writes != null) {
            MemoryUtil.memFree(writes);
        }
        if (rows != null) {
            MemoryUtil.memFree(rows);
        }
    }

    private PipelinePort.Build fail(int result) {
        if (result == VK10.VK_ERROR_DEVICE_LOST) {
            lost = true;
            return new PipelinePort.Build(BridgeStatus.DEVICE_LOST, null);
        }
        BridgeStatus status = switch (result) {
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY, VK10.VK_ERROR_OUT_OF_HOST_MEMORY ->
                BridgeStatus.REJECTED_BUDGET;
            case VK10.VK_NOT_READY -> BridgeStatus.NOT_READY;
            case VK11.VK_ERROR_OUT_OF_POOL_MEMORY, VK10.VK_ERROR_TOO_MANY_OBJECTS ->
                BridgeStatus.REJECTED_LIMIT;
            default -> BridgeStatus.NOT_AVAILABLE;
        };
        return new PipelinePort.Build(status, null,
                status == BridgeStatus.NOT_AVAILABLE && result != INVALID_SHADER);
    }

    private BlazeDescriptorPool createPool(MemoryStack stack, List<DescriptorBinding> rows, long set,
            PipelinePort.BuildGate gate) {
        int[] totals = BlazeDescriptorPool.totals();
        for (DescriptorBinding row : rows) {
            totals[type(row.kind())]++;
        }
        return BlazeDescriptorPool.allocate(device, new long[] {set}, totals, stack, gate);
    }

    private int createSet(MemoryStack stack, List<DescriptorBinding> bindings, LongBuffer output, Path path,
            PipelinePort.BuildGate gate) {
        VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default();
        if (path == Path.PUSH) {
            info.flags(KHRPushDescriptor.VK_DESCRIPTOR_SET_LAYOUT_CREATE_PUSH_DESCRIPTOR_BIT_KHR);
        }
        if (!bindings.isEmpty()) {
            VkDescriptorSetLayoutBinding.Buffer rows = VkDescriptorSetLayoutBinding.calloc(bindings.size(), stack);
            for (int i = 0; i < bindings.size(); i++) {
                DescriptorBinding binding = bindings.get(i);
                rows.get(i).binding(binding.binding()).descriptorType(type(binding.kind()))
                        .descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
            }
            info.pBindings(rows);
        }
        return gate.mayCreate() ? VK10.vkCreateDescriptorSetLayout(device, info, null, output) : VK10.VK_NOT_READY;
    }

    private int createLayout(MemoryStack stack, long set, LongBuffer output, PipelinePort.BuildGate gate) {
        VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                .pSetLayouts(stack.longs(set));
        return gate.mayCreate() ? VK10.vkCreatePipelineLayout(device, info, null, output) : VK10.VK_NOT_READY;
    }

    private int createShader(MemoryStack stack, ByteBuffer words, LongBuffer output, PipelinePort.BuildGate gate) {
        ByteBuffer code = MemoryUtil.memAlloc(words.remaining());
        try {
            code.put(words.duplicate()).flip();
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(code);
            return gate.mayCreate() ? VK10.vkCreateShaderModule(device, info, null, output) : VK10.VK_NOT_READY;
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private int createPipeline(MemoryStack stack, CompileHandles inputs, LongBuffer output,
            PipelinePort.BuildGate gate) {
        VkComputePipelineCreateInfo.Buffer infos = VkComputePipelineCreateInfo.calloc(1, stack);
        VkComputePipelineCreateInfo info = infos.get(0).sType$Default().layout(inputs.layout()).basePipelineIndex(-1);
        info.stage().sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT).module(inputs.shader())
                .pName(stack.UTF8("main"));
        long cache = pipelineCache(gate);
        if (lost) {
            return VK10.VK_ERROR_DEVICE_LOST;
        }
        return gate.mayCreate() ? VK10.vkCreateComputePipelines(device, cache, infos, null, output)
                : VK10.VK_NOT_READY;
    }

    // Default Vulkan flags allow concurrent pipeline creation.
    private synchronized long pipelineCache(PipelinePort.BuildGate gate) {
        if (cacheHandle != 0L || !PipelineCacheStore.canOwn(gate) || !gate.mayCreate()) {
            return cacheHandle;
        }
        PipelineCacheStore store = cacheStore();
        byte[] seed = store == null ? null : store.load();
        long made = openCache(seed, gate);
        if (made == 0L && seed != null && seed.length != 0 && !lost) {
            made = openCache(null, gate);
        }
        // A refused open stays untried, so later builds retry.
        if (made != 0L) {
            cacheHandle = made;
            PipelineCacheStore.onClose(gate, close -> closeCache(store, close));
        }
        return made;
    }

    private PipelineCacheStore cacheStore() {
        try {
            var folder = cacheFolder != null ? cacheFolder : FabricLoader.getInstance().getConfigDir();
            return new PipelineCacheStore(folder.resolve("sandpaper-vk-pipeline.bin"), cacheKey);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private long openCache(byte[] seed, PipelinePort.BuildGate gate) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineCacheCreateInfo info = VkPipelineCacheCreateInfo.calloc(stack).sType$Default();
            ByteBuffer initial;
            try {
                initial = seed == null || seed.length == 0 ? null : MemoryUtil.memAlloc(seed.length);
            } catch (OutOfMemoryError noRoom) {
                return 0L;
            }
            try {
                if (initial != null) {
                    info.pInitialData(initial.put(seed).flip());
                }
                if (!gate.mayCreate()) {
                    return 0L;
                }
                LongBuffer handle = stack.callocLong(1);
                int result = VK10.vkCreatePipelineCache(device, info, null, handle);
                if (result == VK10.VK_ERROR_DEVICE_LOST) {
                    lost = true;
                }
                return result == VK10.VK_SUCCESS ? handle.get(0) : 0L;
            } finally {
                MemoryUtil.memFree(initial);
            }
        }
    }

    private void closeCache(PipelineCacheStore store, PipelinePort.BuildGate gate) {
        long handle = cacheHandle;
        cacheHandle = 0L;
        if (handle == 0L || !gate.mayDestroy()) {
            return;
        }
        ByteBuffer data = null;
        boolean handedOver = false;
        try {
            try {
                if (store != null) {
                    data = exportCache(handle, gate);
                }
            } finally {
                if (gate.mayDestroy()) {
                    VK10.vkDestroyPipelineCache(device, handle, null);
                }
            }
            if (data != null) {
                ByteBuffer saved = data;
                PipelineCacheStore.persistAfterDevice(gate, () -> save(store, saved));
                handedOver = true;
            }
        } finally {
            if (!handedOver) {
                MemoryUtil.memFree(data);
            }
        }
    }

    private static void save(PipelineCacheStore store, ByteBuffer data) {
        try {
            store.save(data);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    // The caller frees the returned buffer.
    private ByteBuffer exportCache(long handle, PipelinePort.BuildGate gate) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer size = stack.callocPointer(1);
            if (VK10.vkGetPipelineCacheData(device, handle, size, null) != VK10.VK_SUCCESS) {
                return null;
            }
            long length = size.get(0);
            if (length <= 0L || length > PipelineCacheStore.MAX_DATA_BYTES || !gate.mayDestroy()) {
                return null;
            }
            ByteBuffer data = MemoryUtil.memAlloc((int) length);
            boolean keep = false;
            try {
                if (VK10.vkGetPipelineCacheData(device, handle, size, data) != VK10.VK_SUCCESS
                        || size.get(0) <= 0L || size.get(0) > length) {
                    return null;
                }
                data.limit((int) size.get(0));
                keep = true;
                return data;
            } finally {
                if (!keep) {
                    MemoryUtil.memFree(data);
                }
            }
        }
    }

    void destroy(Handles handles, PipelinePort.BuildGate gate) {
        destroy(handles.pipeline(), handles.shared(), handles.ordinary(), gate);
        handles.releaseHost();
    }

    // Host structs outlive a refused device destroy.
    void releaseHostResources(Handles handles) {
        handles.releaseHost();
    }

    private void destroy(long pipeline, LayoutShares.Lease shared, OrdinarySets ordinary,
            PipelinePort.BuildGate gate) {
        if (ordinary != null) {
            ordinary.pool().destroy(device, gate);
        }
        if (pipeline != 0L && gate.mayDestroy()) {
            VK10.vkDestroyPipeline(device, pipeline, null);
        }
        if (shared != null && layouts.release(shared)) {
            destroyLayouts(shared.set(), shared.pipelineLayout(), gate);
        }
    }

    private void destroyLayouts(long set, long layout, PipelinePort.BuildGate gate) {
        if (layout != 0L && gate.mayDestroy()) {
            VK10.vkDestroyPipelineLayout(device, layout, null);
        }
        if (set != 0L && gate.mayDestroy()) {
            VK10.vkDestroyDescriptorSetLayout(device, set, null);
        }
    }

    BridgeStatus bind(VkCommandBuffer commands, long frame, long completed, long current,
            Handles handles, List<BufferId> buffers) {
        if (current != generation) {
            return BridgeStatus.NOT_READY;
        }
        if (!validRanges(handles.bindings(), buffers)) {
            return BridgeStatus.REJECTED_LIMIT;
        }
        OrdinarySets ordinary = handles.ordinary();
        int slot = DescriptorSetVersions.FULL;
        if (ordinary != null) {
            slot = ordinary.versions().take(buffers, current, frame, completed);
            if (slot == DescriptorSetVersions.FULL) {
                return BridgeStatus.REJECTED_LIMIT;
            }
        }
        boundPipeline = null;
        if (handles.bindings().isEmpty()) {
            bindPipeline(commands, handles);
        } else {
            bindDescriptors(commands, handles, buffers, slot);
        }
        boundPipeline = handles;
        boundBuffer = commands;
        boundFrame = frame;
        boundSlot = slot;
        return BridgeStatus.OK;
    }

    private boolean validRanges(List<DescriptorBinding> bindings, List<BufferId> buffers) {
        for (int i = 0; i < bindings.size(); i++) {
            long limit = bindings.get(i).kind() == DescriptorKind.STORAGE_BUFFER ? maxStorageRange : maxUniformRange;
            if (buffers.get(i).sizeBytes() > limit) {
                return false;
            }
        }
        return true;
    }

    private void bindDescriptors(VkCommandBuffer commands, Handles handles, List<BufferId> buffers, int slot) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            OrdinarySets ordinary = handles.ordinary();
            if (ordinary == null) {
                List<DescriptorBinding> bindings = handles.bindings();
                for (int i = 0; i < bindings.size(); i++) {
                    BufferId buffer = buffers.get(i);
                    handles.rows().get(i).buffer(buffer.vkBufferHandle()).offset(0L)
                            .range(buffer.sizeBytes());
                }
                bindPipeline(commands, handles);
                KHRPushDescriptor.vkCmdPushDescriptorSetKHR(commands,
                        VK10.VK_PIPELINE_BIND_POINT_COMPUTE, handles.layout(), 0, handles.writes());
            } else {
                long set = ordinary.pool().set(slot, 0);
                if (ordinary.versions().needsWrite(slot)) {
                    VK10.vkUpdateDescriptorSets(device, writes(stack, handles.bindings(), buffers, set), null);
                    ordinary.versions().updated(slot);
                }
                bindPipeline(commands, handles);
                VK10.vkCmdBindDescriptorSets(commands, VK10.VK_PIPELINE_BIND_POINT_COMPUTE,
                        handles.layout(), 0, stack.longs(set), null);
            }
        }
    }

    private static VkWriteDescriptorSet.Buffer writes(MemoryStack stack, List<DescriptorBinding> bindings,
            List<BufferId> buffers, long set) {
        var writes = VkWriteDescriptorSet.calloc(bindings.size(), stack);
        var rows = VkDescriptorBufferInfo.calloc(bindings.size(), stack);
        for (int i = 0; i < bindings.size(); i++) {
            BufferId buffer = buffers.get(i);
            var row = VkDescriptorBufferInfo.create(rows.get(i).address(), 1);
            row.buffer(buffer.vkBufferHandle()).offset(0L).range(buffer.sizeBytes());
            DescriptorBinding binding = bindings.get(i);
            writes.get(i).sType$Default().dstSet(set).dstBinding(binding.binding())
                    .descriptorType(type(binding.kind())).descriptorCount(1).pBufferInfo(row);
        }
        return writes;
    }

    BridgeStatus dispatch(VkCommandBuffer commands, long frame, long current, Handles handles, int x, int y, int z) {
        BridgeStatus ready = ready(commands, frame, current, handles);
        if (ready == BridgeStatus.OK) {
            VK10.vkCmdDispatch(commands, x, y, z);
        }
        return ready;
    }

    BridgeStatus dispatch(VkCommandBuffer commands, long frame, long current, Handles handles,
            int[] groups) {
        BridgeStatus ready = ready(commands, frame, current, handles);
        if (ready == BridgeStatus.OK) {
            for (int i = 0; i < groups.length; i += 3) {
                VK10.vkCmdDispatch(commands, groups[i], groups[i + 1], groups[i + 2]);
            }
        }
        return ready;
    }

    // Binding-less pipelines bind here, once per call.
    private BridgeStatus ready(VkCommandBuffer commands, long frame, long current,
            Handles handles) {
        if (current != generation) {
            return BridgeStatus.NOT_READY;
        }
        if (!handles.bindings().isEmpty() && !boundTo(commands, frame, current, handles)) {
            return BridgeStatus.NOT_READY;
        }
        if (handles.bindings().isEmpty()) {
            bindPipeline(commands, handles);
            boundPipeline = null;
        }
        return BridgeStatus.OK;
    }

    private boolean boundTo(VkCommandBuffer commands, long frame, long current, Handles handles) {
        return boundPipeline == handles && boundBuffer == commands && boundFrame == frame
                && (handles.ordinary() == null || handles.ordinary().versions().pinnedFor(boundSlot, current, frame));
    }

    private static void bindPipeline(VkCommandBuffer commands, Handles handles) {
        VK10.vkCmdBindPipeline(commands, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, handles.pipeline());
    }

    private static int type(DescriptorKind kind) {
        return kind == DescriptorKind.STORAGE_BUFFER ? VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
                : VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
    }
}
