package com.colin101.bilidisc.client.audio;

/** Public, render-thread-safe phase of one local playback. */
public enum PlaybackPhase {
    /** Fetching or writing the audio file; {@code downloadedBytes} advances. */
    DOWNLOADING,
    /** The file is present and the decoder/audio line is being prepared. */
    STARTING,
    /** Audio is being written to the sound device. */
    PLAYING
}
