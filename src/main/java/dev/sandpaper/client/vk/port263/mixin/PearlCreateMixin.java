package dev.sandpaper.client.vk.port263.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanPhysicalDevice;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import dev.sandpaper.client.vk.port263.PearlPort;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = VulkanBackend.class, remap = false)
public abstract class PearlCreateMixin {

    private static final String CREATE =
            "createDevice(Lcom/mojang/renderpearl/backend/vulkan/init/FeatureSet;"
            + "Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;)Lorg/lwjgl/vulkan/VkDevice;";

    // RenderPearl copies the sets, so the hook replaces the argument.
    @ModifyVariable(require = 1, allow = 1, method = CREATE, at = @At("HEAD"), argsOnly = true,
            index = 0, remap = false)
    private static FeatureSet sandpaper$ask(FeatureSet selected, FeatureSet original,
            VulkanPhysicalDevice physical) {
        try {
            return PearlPort.INSTANCE.merge(selected, physical);
        } catch (Throwable failure) {
            PearlPort.INSTANCE.hookFailed();
            return selected;
        }
    }

    @ModifyVariable(require = 1, allow = 1, method = CREATE, at = @At(value = "INVOKE_ASSIGN",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanPhysicalDevice;"
                    + "queueFamilyCreateInfoMap()Lit/unimi/dsi/fastutil/ints/Int2IntMap;"),
            remap = false)
    private static Int2IntMap sandpaper$extraQueue(Int2IntMap original) {
        try {
            return PearlPort.INSTANCE.queues(original);
        } catch (Throwable failure) {
            PearlPort.INSTANCE.hookFailed();
            return original;
        }
    }

    @Inject(require = 1, allow = 1, method = CREATE, at = @At("RETURN"), remap = false)
    private static void sandpaper$created(FeatureSet selected, VulkanPhysicalDevice physical,
            CallbackInfoReturnable<VkDevice> result) {
        try {
            if (result.getReturnValue() == null) {
                PearlPort.INSTANCE.hookFailed();
                return;
            }
            PearlPort.INSTANCE.created(selected, physical);
        } catch (Throwable failure) {
            PearlPort.INSTANCE.hookFailed();
        }
    }
}
