package dev.yabm.server;

import dev.yabm.backup.SaveCoordinator;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Drives vanilla {@code /save-all flush} + {@code /save-off} before archiving
 * and {@code /save-on} afterwards. Called from the backup worker thread, so
 * each command is marshalled onto the server thread and awaited.
 */
public class MinecraftSaveCoordinator implements SaveCoordinator {

    private static final Logger LOGGER = LoggerFactory.getLogger("yabm");
    private static final long COMMAND_TIMEOUT_MINUTES = 10;

    private volatile MinecraftServer server;

    public void attach(MinecraftServer server) {
        this.server = server;
    }

    public void detach() {
        this.server = null;
    }

    @Override
    public void freezeWrites() {
        runAll("save-all flush", "save-off");
    }

    @Override
    public void resumeWrites() {
        runAll("save-on");
    }

    private void runAll(String... commands) {
        MinecraftServer s = server;
        if (s == null || !s.isRunning() || s.isStopped()) {
            return;
        }
        try {
            CompletableFuture<Void> done = new CompletableFuture<>();
            Runnable task = () -> {
                try {
                    for (String command : commands) {
                        s.getCommands().performPrefixedCommand(s.createCommandSourceStack(), command);
                    }
                    done.complete(null);
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            };
            if (s.isSameThread()) {
                task.run();
            } else {
                s.execute(task);
            }
            done.get(COMMAND_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        } catch (Exception e) {
            // Per design: command failure logs and continues (pre-flush fallback).
            LOGGER.warn("Server save command(s) {} failed: {}", String.join(", ", commands),
                    e.getMessage());
        }
    }
}
