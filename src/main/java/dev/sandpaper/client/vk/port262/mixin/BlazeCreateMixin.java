package dev.sandpaper.client.vk.port262.mixin;

import com.mojang.blaze3d.vulkan.VulkanBackend;
import com.mojang.blaze3d.vulkan.VulkanPhysicalDevice;
import com.mojang.blaze3d.vulkan.init.VulkanFeature;
import dev.sandpaper.client.vk.port262.BlazeCreateHooks;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import java.util.Collection;
import java.util.Set;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Adds the merged asks, then reads what was made.
@Mixin(value = VulkanBackend.class, remap = false)
public abstract class BlazeCreateMixin {

    private static final String CREATE = "createDevice(Ljava/util/Collection;"
            + "Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;Ljava/util/Set;)"
            + "Lorg/lwjgl/vulkan/VkDevice;";

    @Inject(require = 1, allow = 1, method = CREATE, at = @At("HEAD"), remap = false)
    private static void sandpaper$ask(Collection<String> extensions, VulkanPhysicalDevice physical,
            Set<VulkanFeature> features, CallbackInfoReturnable<VkDevice> result) {
        BlazeCreateHooks.ask(extensions, physical, features);
    }

    @ModifyVariable(require = 1, allow = 1, method = CREATE, at = @At(value = "INVOKE_ASSIGN",
            target = "Lcom/mojang/blaze3d/vulkan/VulkanPhysicalDevice;"
                    + "queueFamilyCreateInfoMap()Lit/unimi/dsi/fastutil/ints/Int2IntMap;"),
            remap = false)
    private static Int2IntMap sandpaper$extraQueue(Int2IntMap original) {
        return BlazeCreateHooks.extraQueue(original);
    }

    @Inject(require = 1, allow = 1, method = CREATE, at = @At("RETURN"), remap = false)
    private static void sandpaper$created(Collection<String> extensions,
            VulkanPhysicalDevice physical, Set<VulkanFeature> features,
            CallbackInfoReturnable<VkDevice> result) {
        BlazeCreateHooks.created(extensions, physical, features, result.getReturnValue() != null);
    }
}
