package dev.sandpaper.client.vk.port262.mixin;

import com.mojang.blaze3d.vulkan.VulkanDevice;
import dev.sandpaper.client.vk.port262.BlazeDeviceCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Captures the device encoder, then detaches and frees at close.
@Mixin(value = VulkanDevice.class, remap = false)
public class BlazeDeviceMixin {

    // The constructor builds the encoder before its tail.
    @Inject(require = 1, allow = 1, method = "<init>", at = @At("TAIL"), remap = false)
    private void sandpaper$attach(CallbackInfo info) {
        BlazeDeviceCapture.attach((VulkanDevice) (Object) this);
    }

    // Runs at the head of close, before the device goes.
    @Inject(require = 1, allow = 1, method = "close", at = @At("HEAD"), remap = false)
    private void sandpaper$close(CallbackInfo info) {
        BlazeDeviceCapture.teardown();
    }

    // Runs after the encoder destroy, before the allocator goes.
    @Inject(require = 1, allow = 1, method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vulkan/"
            + "VulkanCommandEncoder;destroy()V", shift = At.Shift.AFTER), remap = false)
    private void sandpaper$closeAllocations(CallbackInfo info) {
        BlazeDeviceCapture.teardownPointTwo();
    }
}
