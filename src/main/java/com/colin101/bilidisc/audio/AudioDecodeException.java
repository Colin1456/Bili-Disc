package com.colin101.bilidisc.audio;

import java.io.IOException;

/** Thrown when an audio stream cannot be parsed or a frame cannot be decoded. Carries diagnostic detail. */
public class AudioDecodeException extends IOException {

    private static final long serialVersionUID = 1L;

    public AudioDecodeException(String message) {
        super(message);
    }

    public AudioDecodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
