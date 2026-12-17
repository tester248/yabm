package dev.yabm;

import dev.yabm.backup.CloudTarget;
import dev.yabm.backup.ZipArchiver;
import dev.yabm.cloud.GraphTransport;
import dev.yabm.cloud.JdkGraphTransport;
import dev.yabm.cloud.OneDriveCloudTarget;
import dev.yabm.cloud.TokenStore;
import dev.yabm.commands.YabmCommands;
import dev.yabm.config.ConfigManager;
import dev.yabm.config.YabmConfig;
import dev.yabm.runtime.YabmRuntime;
import dev.yabm.server.MinecraftSaveCoordinator;
import dev.yabm.server.MinecraftServerProbe;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class YabmMod implements ModInitializer {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");

    @Override
    public void onInitialize() {
        Path serverRoot = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        Path configPath = serverRoot.resolve("config/yabm.json");
        Path tokenPath = serverRoot.resolve("config/onedrive-token.json");

        ConfigManager configManager = new ConfigManager();
        YabmConfig initialConfig = configManager.load(configPath);

        GraphTransport transport = new JdkGraphTransport();
        TokenStore tokenStore = new TokenStore();
        CloudTarget cloud = new OneDriveCloudTarget(transport, tokenStore, tokenPath,
                () -> tokenStore.load(tokenPath).orElse(null),
                initialConfig.keepRemoteBackups(), initialConfig.onedriveClientId(),
                initialConfig.onedriveStorage(), initialConfig.onedriveFolder(),
                initialConfig.onedriveShareUrl());

        MinecraftServerProbe probe = new MinecraftServerProbe();
        MinecraftSaveCoordinator saveCoordinator = new MinecraftSaveCoordinator();
        AtomicReference<MinecraftServer> serverRef = new AtomicReference<>();
        AtomicReference<YabmRuntime> runtimeRef = new AtomicReference<>();

        Consumer<String> notify = message -> {
            LOGGER.info(message);
            MinecraftServer server = serverRef.get();
            if (server != null) {
                YabmRuntime rt = runtimeRef.get();
                if (rt != null && !rt.shouldBroadcast(message)) {
                    return;
                }
                server.execute(() -> server.getPlayerList()
                        .broadcastSystemMessage(Component.literal("[YABM] " + message), false));
            }
        };

        ExecutorService backupExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "yabm-backup");
            thread.setDaemon(true);
            return thread;
        });
        Consumer<Runnable> backgroundTasks = runnable -> {
            Thread thread = new Thread(runnable, "yabm-task");
            thread.setDaemon(true);
            thread.start();
        };

        YabmRuntime runtime = new YabmRuntime(serverRoot, configPath, configManager, transport,
                cloud, new ZipArchiver(), saveCoordinator, probe, notify,
                backupExecutor, backgroundTasks);
        runtimeRef.set(runtime);

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, selection) ->
                YabmCommands.register(dispatcher, runtime));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            serverRef.set(server);
            probe.attach(server);
            saveCoordinator.attach(server);
            runtime.onServerStarted();
            String hint = runtime.oneDriveStartupHint();
            if (hint != null) {
                LOGGER.warn("YABM: {}", hint);
            }
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            saveCoordinator.detach();
            probe.detach();
            serverRef.set(null);
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> runtime.tick());

        LOGGER.info("YABM initialized (config: {})", configPath);
    }
}
