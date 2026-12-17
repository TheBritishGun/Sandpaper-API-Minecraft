package dev.sandpaper.client.vk.port263.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import dev.sandpaper.client.vk.port263.PearlDeviceCapture;
import dev.sandpaper.client.vk.port263.PearlFramePort;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Captures the device encoder, then detaches and frees at close.
@Mixin(value = VulkanDevice.class, remap = false)
public class PearlDeviceMixin {

    // The constructor builds the encoder before its tail.
    @Inject(require = 1, allow = 1, method = "<init>", at = @At("TAIL"), remap = false)
    private void sandpaper$attach(CallbackInfo info) {
        PearlDeviceCapture.attach((VulkanDevice) (Object) this, PearlFramePort.INSTANCE);
    }

    // Runs at the head of close, before the device goes.
    @Inject(require = 1, allow = 1, method = "close", at = @At("HEAD"), remap = false)
    private void sandpaper$close(CallbackInfo info) {
        PearlDeviceCapture.teardown(PearlFramePort.INSTANCE);
    }

    // Runs after the encoder destroy, before the allocator goes.
    @Inject(require = 1, allow = 1, method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/"
            + "backend/vulkan/VulkanCommandEncoder;destroy()V", shift = At.Shift.AFTER), remap = false)
    private void sandpaper$closeAllocations(CallbackInfo info) {
        PearlDeviceCapture.teardownPointTwo(PearlFramePort.INSTANCE);
    }
}
