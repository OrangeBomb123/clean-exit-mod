package com.orangebomb123.cleanexit;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Client-only entrypoint. Loads the configuration, opens the dedicated log and arms the shutdown
 * coordinator. Nothing runs during normal gameplay.
 */
public final class CleanExit implements ClientModInitializer {

    public static final String MOD_ID = "clean-exit";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitializeClient() {
        try {
            FabricLoader loader = FabricLoader.getInstance();
            Path configFile = loader.getConfigDir().resolve(CleanExitConfig.FILE_NAME);
            Path logsDir = loader.getGameDir().resolve("logs");

            List<String> warnings = new ArrayList<>();
            CleanExitConfig config = CleanExitConfig.load(configFile, warnings);
            CleanExitLog log = new CleanExitLog(logsDir, config.maxLogBytes(), warnings);

            log.info("=== CleanExit " + modVersion(loader)
                    + " initialized (Minecraft 26.3, client-only) ===");
            log.info("config: " + configFile.getFileName() + " -> " + config.describeForLog());
            for (String warning : warnings) {
                log.warn("config warning: " + warning);
                LOGGER.warn("[{}] {}", MOD_ID, warning);
            }

            ShutdownCoordinator.configure(config, log);

            if (!config.enabled()) {
                log.info("enabled=false: CleanExit is inactive and will not touch shutdown");
                LOGGER.info("[{}] disabled by config (enabled=false)", MOD_ID);
                return;
            }

            ShutdownCoordinator.installShutdownHook();
            log.info("ready: shutdown coordinator armed on Minecraft.exitWorldAndClose() RETURN");
            LOGGER.info("[{}] initialized; clean-exit log at logs/{}", MOD_ID, CleanExitLog.FILE_NAME);
        } catch (Throwable t) {
            // A broken mod must never prevent the client from starting.
            LOGGER.error("[{}] failed to initialize; the game continues without CleanExit", MOD_ID, t);
        }
    }

    private static String modVersion(FabricLoader loader) {
        return loader.getModContainer(MOD_ID)
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("unknown");
    }
}
