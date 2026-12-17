package dev.sandpaper.client.vk.port263;

import dev.sandpaper.api.vk.AccessUse;
import dev.sandpaper.api.vk.Barrier;
import dev.sandpaper.api.vk.BridgeStatus;
import dev.sandpaper.api.vk.BufferId;
import dev.sandpaper.api.vk.DescriptorKind;
import dev.sandpaper.api.vk.IndexType;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkBufferMemoryBarrier2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;

// Maps validated frame records to 26.3 Vulkan commands.
final class PearlRecordPort {

    private PearlRecordPort() {
    }

    // The Vulkan descriptor type of one bridge descriptor kind.
    static int descriptorType(DescriptorKind kind) {
        return kind == DescriptorKind.STORAGE_BUFFER ? VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
                : VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
    }

    static BridgeStatus barrier(VkCommandBuffer commandBuffer, Barrier barrier, boolean core13) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferMemoryBarrier2.Buffer range = VkBufferMemoryBarrier2.calloc(1, stack);
            range.sType$Default().srcStageMask(stage(barrier.src())).srcAccessMask(access(barrier.src()))
                    .dstStageMask(stage(barrier.dst())).dstAccessMask(access(barrier.dst()))
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .buffer(barrier.buffer().vkBufferHandle()).offset(0L).size(VK10.VK_WHOLE_SIZE);
            VkDependencyInfo info = VkDependencyInfo.calloc(stack).sType$Default();
            info.pBufferMemoryBarriers(range);
            if (core13) {
                VK13.vkCmdPipelineBarrier2(commandBuffer, info);
            } else {
                KHRSynchronization2.vkCmdPipelineBarrier2KHR(commandBuffer, info);
            }
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    private static long stage(AccessUse use) {
        if (use == AccessUse.TRANSFER_READ || use == AccessUse.TRANSFER_WRITE) return KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT_KHR;
        if (use == AccessUse.SHADER_READ || use == AccessUse.SHADER_WRITE) return KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
        if (use == AccessUse.INDIRECT_READ) return KHRSynchronization2.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT_KHR;
        if (use == AccessUse.HOST_WRITE) return KHRSynchronization2.VK_PIPELINE_STAGE_2_HOST_BIT_KHR;
        return KHRSynchronization2.VK_PIPELINE_STAGE_2_NONE_KHR;
    }

    private static long access(AccessUse use) {
        if (use == AccessUse.TRANSFER_READ) return KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR;
        if (use == AccessUse.TRANSFER_WRITE) return KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR;
        if (use == AccessUse.SHADER_READ) return KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR
                | KHRSynchronization2.VK_ACCESS_2_UNIFORM_READ_BIT_KHR;
        if (use == AccessUse.SHADER_WRITE) return KHRSynchronization2.VK_ACCESS_2_SHADER_WRITE_BIT_KHR;
        if (use == AccessUse.INDIRECT_READ) return KHRSynchronization2.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT_KHR;
        if (use == AccessUse.HOST_WRITE) return KHRSynchronization2.VK_ACCESS_2_HOST_WRITE_BIT_KHR;
        return KHRSynchronization2.VK_ACCESS_2_NONE_KHR;
    }

    static BridgeStatus draw(VkCommandBuffer commandBuffer, int indexCount, int instanceCount,
            int firstIndex, int vertexOffset, int firstInstance) {
        try {
            VK10.vkCmdDrawIndexed(commandBuffer, indexCount, instanceCount, firstIndex,
                    vertexOffset, firstInstance);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    static BridgeStatus drawIndirect(VkCommandBuffer commandBuffer, BufferId commands, long offset,
            int drawCount, int stride) {
        try {
            VK10.vkCmdDrawIndexedIndirect(commandBuffer, commands.vkBufferHandle(), offset,
                    drawCount, stride);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    static BridgeStatus drawIndirectCount(VkCommandBuffer commandBuffer, BufferId commands,
            long offset, BufferId count, long countOffset, int maxDrawCount, int stride) {
        try {
            VK12.vkCmdDrawIndexedIndirectCount(commandBuffer, commands.vkBufferHandle(), offset,
                    count.vkBufferHandle(), countOffset, maxDrawCount, stride);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    static BridgeStatus bindVertex(VkCommandBuffer commandBuffer, BufferId buffer, long offset) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(commandBuffer, 0, stack.longs(buffer.vkBufferHandle()),
                    stack.longs(offset));
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    static BridgeStatus bindIndex(VkCommandBuffer commandBuffer, BufferId buffer, long offset,
            IndexType type) {
        try {
            int indexType = type == IndexType.UINT16 ? VK10.VK_INDEX_TYPE_UINT16
                    : VK10.VK_INDEX_TYPE_UINT32;
            VK10.vkCmdBindIndexBuffer(commandBuffer, buffer.vkBufferHandle(), offset, indexType);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }

    static BridgeStatus fill(VkCommandBuffer commandBuffer, BufferId buffer, long offset,
            long byteCount, int value) {
        try {
            VK10.vkCmdFillBuffer(commandBuffer, buffer.vkBufferHandle(), offset, byteCount, value);
            return BridgeStatus.OK;
        } catch (RuntimeException | LinkageError fault) {
            return BridgeStatus.NOT_READY;
        }
    }
}
