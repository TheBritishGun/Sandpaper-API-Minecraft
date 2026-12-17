package dev.sandpaper.mixin;

import dev.sandpaper.SandpaperClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftRenderMixin {
    @Inject(require = 1, method = "renderFrame(Z)V", at = @At("TAIL"))
    private void sandpaper$pumpRenderLane(boolean tick, CallbackInfo ci) {
        SandpaperClient.onRenderedFrame((Minecraft) (Object) this);
    }
}
