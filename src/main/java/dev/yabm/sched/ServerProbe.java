package dev.yabm.sched;

/**
 * Abstraction over the live server used by the scheduler, so scheduling logic
 * is unit-testable without a running Minecraft server.
 */
public interface ServerProbe {

    boolean isServerRunning();

    int playerCount();

    long epochMillis();
}
