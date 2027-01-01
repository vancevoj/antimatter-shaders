package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.CrashGuard;
import net.minecraft.CrashReport;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.File;

/** The game ends with a crash report: was it the graphics card under a pack? */
@Mixin(Minecraft.class)
abstract class CrashMixin {
    @Inject(method = "crash", at = @At("HEAD"))
    private static void antimatterShaders$crash(Minecraft minecraft, File folder, CrashReport report, int code, CallbackInfo ci) {
        CrashGuard.crashed(report.getException());
    }
}
