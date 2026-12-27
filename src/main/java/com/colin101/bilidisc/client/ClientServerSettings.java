package com.colin101.bilidisc.client;

import com.colin101.bilidisc.network.ServerConfigPayload;

/**
 * Latest policy received from the current server. Purely informational: the actual audible
 * radius travels with every {@code StartPlaybackPayload}, so a lost config update cannot change
 * what the player hears.
 */
public final class ClientServerSettings {

    private static volatile int playbackRangeBlocks = 64;
    private static volatile int maxDurationSeconds;
    private static volatile boolean requireOpToRecord;
    private static volatile boolean requireOpToClear;

    private ClientServerSettings() {
    }

    public static void apply(ServerConfigPayload payload) {
        if (payload == null) {
            return;
        }
        playbackRangeBlocks = Math.max(1, Math.min(128, payload.playbackRangeBlocks()));
        maxDurationSeconds = Math.max(0, payload.maxDurationSeconds());
        requireOpToRecord = payload.requireOpToRecord();
        requireOpToClear = payload.requireOpToClear();
    }

    public static void reset() {
        playbackRangeBlocks = 64;
        maxDurationSeconds = 0;
        requireOpToRecord = false;
        requireOpToClear = false;
    }

    public static int playbackRangeBlocks() {
        return playbackRangeBlocks;
    }

    public static int maxDurationSeconds() {
        return maxDurationSeconds;
    }

    public static boolean requireOpToRecord() {
        return requireOpToRecord;
    }

    public static boolean requireOpToClear() {
        return requireOpToClear;
    }
}
