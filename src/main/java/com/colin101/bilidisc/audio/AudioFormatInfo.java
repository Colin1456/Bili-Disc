package com.colin101.bilidisc.audio;

/**
 * Describes the PCM layout produced by the decoders in this package.
 *
 * @param sampleRate    samples per second, per channel
 * @param channels      interleaved channel count
 * @param bitsPerSample bits per sample of one channel
 * @param bigEndian     byte order of each sample
 * @param durationMs    approximate duration of the source stream in milliseconds
 */
public record AudioFormatInfo(int sampleRate, int channels, int bitsPerSample, boolean bigEndian, long durationMs) {

    /** Bytes of one sample-frame (all channels). */
    public int bytesPerFrame() {
        return channels * (bitsPerSample / 8);
    }

    /** Bytes of PCM per second of audio. */
    public long bytesPerSecond() {
        return (long) sampleRate * bytesPerFrame();
    }
}
