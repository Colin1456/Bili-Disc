package com.colin101.bilidisc.audio;

import java.io.IOException;

/**
 * Receives PCM chunks as the decoder produces them. Chunks are not retained by the decoder;
 * implementations must copy the bytes they need. The array is only valid for the duration of the call.
 */
@FunctionalInterface
public interface PcmSink {

    /**
     * @param data   PCM bytes (16-bit little-endian signed, interleaved) in a buffer owned by the decoder
     * @param offset start offset in {@code data}
     * @param length number of valid bytes
     */
    void write(byte[] data, int offset, int length) throws IOException;
}
