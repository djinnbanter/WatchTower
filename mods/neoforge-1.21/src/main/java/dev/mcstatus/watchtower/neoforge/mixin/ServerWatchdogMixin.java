package dev.mcstatus.watchtower.neoforge.mixin;

import dev.mcstatus.watchtower.neoforge.DyingCrashPage;
import net.minecraft.server.dedicated.ServerWatchdog;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The watchdog saves its own report and exits without calling onServerCrash. */
@Mixin(ServerWatchdog.class)
public abstract class ServerWatchdogMixin {

    @Inject(method = "run",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/dedicated/ServerWatchdog;exit()V"))
    private void watchtower$beforeExit(CallbackInfo ci) {
        try {
            DyingCrashPage.onWatchdog();
        } catch (Throwable ignored) {
            // Same rule as the crash mixin.
        }
    }
}
