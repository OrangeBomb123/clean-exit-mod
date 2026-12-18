package com.orangebomb123.cleanexit.mixin;

import com.orangebomb123.cleanexit.ShutdownCoordinator;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Version adapter for Minecraft 26.3 (single place that knows the vanilla shutdown method).
 *
 * <p>Verified against the 26.3 client jar: {@code Main.main} calls {@code Minecraft.run()}, then
 * {@code Minecraft.exitWorldAndClose()}, and only afterwards starts the post-main shutdown
 * watchdog. {@code exitWorldAndClose()} disconnects the level (singleplayer: halts the integrated
 * server and waits for the save to finish), then calls {@code close()} which tears down all client
 * resources, so its RETURN is reached after the world has been saved and vanilla teardown is
 * complete.</p>
 *
 * <p>Not {@code Minecraft.stop()}: that method only flips the running flag. Not the crash path:
 * a crash inside {@code Minecraft.run()} calls {@code System.exit} there and never returns to
 * {@code Main.main}, so this injection is only reached on a normal shutdown.</p>
 */
@Mixin(Minecraft.class)
public abstract class MinecraftShutdownMixin {

    @Inject(method = "exitWorldAndClose", at = @At("RETURN"))
    private void cleanexit$onNormalShutdown(CallbackInfo ci) {
        ShutdownCoordinator.onNormalShutdownDetected("Minecraft.exitWorldAndClose");
    }
}
