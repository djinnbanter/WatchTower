package dev.mcstatus.watchtower.neoforge.mixin;

import dev.mcstatus.watchtower.neoforge.DyingCrashPage;
import net.minecraft.CrashReport;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Runs when the server loop dies on an exception, after the crash report is saved. */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerCrashMixin {

    @Inject(method = "onServerCrash", at = @At("HEAD"))
    private void watchtower$onServerCrash(CrashReport report, CallbackInfo ci) {
        try {
            DyingCrashPage.onCrash(report.getSaveFile(), report.getException());
        } catch (Throwable ignored) {
            // A missing page is not a second crash.
        }
    }
}
