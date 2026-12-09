package dev.yabm.backup;

import java.nio.file.Path;
import java.util.List;

/**
 * Remote destination for finished archives. Implementations must be
 * side-effect-free for the caller: {@code upload} returns true only after the
 * file is confirmed stored remotely.
 */
public interface CloudTarget {

    /**
     * Uploads a local archive.
     *
     * @return true iff the archive is confirmed stored remotely
     */
    boolean upload(Path localFile, String remoteName);

    void deleteRemote(String remoteName);

    List<String> listRemoteNames();
}
