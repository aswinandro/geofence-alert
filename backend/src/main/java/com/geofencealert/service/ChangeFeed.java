package com.geofencealert.service;

/**
 * A cursor over committed changes: each {@link #poll()} returns what was committed since the
 * previous poll, exactly once. Each instance runs one feed and fans it out to its own clients,
 * so a client connected to either instance sees changes written by both.
 */
public class ChangeFeed {

    private final LiveChangeReader reader;
    private String horizon;

    public ChangeFeed(LiveChangeReader reader) {
        this.reader = reader;
    }

    public synchronized LiveChangeReader.LiveChanges poll() {
        LiveChangeReader.LiveChanges changes = reader.read(horizon);
        horizon = changes.horizon();
        return changes;
    }
}
