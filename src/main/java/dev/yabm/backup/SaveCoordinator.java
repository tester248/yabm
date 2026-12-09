package dev.yabm.backup;

/**
 * Coordinates Minecraft's world save lifecycle around archiving.
 * The production implementation executes the vanilla {@code /save-all} and
 * {@code /save-off} commands before archiving and {@code /save-on} after.
 */
public interface SaveCoordinator {

    /** Flush then freeze disk writes (vanilla /save-all + /save-off). */
    void freezeWrites();

    /** Resume normal saving (vanilla /save-on). */
    void resumeWrites();
}
