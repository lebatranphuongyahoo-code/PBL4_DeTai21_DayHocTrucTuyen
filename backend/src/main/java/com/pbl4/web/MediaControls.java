package com.pbl4.web;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Per-room media permissions. Grants belong to a connection; blocks belong to an account for the whole meeting.
 *
 * <p>Not thread-safe on its own: callers must hold {@code synchronized(instance)}, which is the per-room lock
 * used by the relay so permission checks stay consistent with presenter changes.
 */
final class MediaControls {
    boolean microphonesLocked;
    String presenter = "";
    final Set<String> microphoneBlocks = new HashSet<>();
    final Set<String> microphoneGrants = new HashSet<>();
    final Set<String> screenRequests = new LinkedHashSet<>();
    final Set<String> microphoneRequests = new LinkedHashSet<>();

    boolean microphoneAllowed(String peer, String username, boolean owner) {
        return owner || (!microphoneBlocks.contains(username) && (!microphonesLocked || microphoneGrants.contains(peer)));
    }

    /** Forgets everything tied to a disconnected peer. */
    void remove(String peer) {
        microphoneGrants.remove(peer);
        screenRequests.remove(peer);
        microphoneRequests.remove(peer);
        if (presenter.equals(peer)) {
            presenter = "";
        }
    }
}
