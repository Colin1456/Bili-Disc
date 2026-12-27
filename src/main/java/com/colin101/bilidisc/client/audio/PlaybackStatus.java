package com.colin101.bilidisc.client.audio;

import java.util.UUID;

/**
 * Immutable snapshot for the HUD. Bytes are byte counts, times are milliseconds; a negative
 * total or duration means "unknown".
 */
public record PlaybackStatus(
        UUID sessionId,
        String title,
        String pageTitle,
        PlaybackPhase phase,
        long downloadedBytes,
        long totalBytes,
        long elapsedMs,
        long durationMs,
        int streamId) {
}
