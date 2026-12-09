package dev.yabm.server;

import dev.yabm.sched.ServerProbe;
import net.minecraft.server.MinecraftServer;

/**
 * Live {@link ServerProbe} backed by the running Minecraft server.
 */
public class MinecraftServerProbe implements ServerProbe {

    private volatile MinecraftServer server;

    public void attach(MinecraftServer server) {
        this.server = server;
    }

    public void detach() {
        this.server = null;
    }

    @Override
    public boolean isServerRunning() {
        MinecraftServer s = server;
        return s != null && s.isRunning() && !s.isStopped();
    }

    @Override
    public int playerCount() {
        MinecraftServer s = server;
        return s == null ? 0 : s.getPlayerCount();
    }

    @Override
    public long epochMillis() {
        return System.currentTimeMillis();
    }
}
