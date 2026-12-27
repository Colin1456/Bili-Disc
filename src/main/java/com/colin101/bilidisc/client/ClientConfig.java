package com.colin101.bilidisc.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/**
 * Client-only preferences shared by the recording screen and audio playback.
 *
 * <p>The file lives at {@code <gameDir>/config/bilidisc-client.json} and deliberately contains
 * no cookie or account data. Invalid or unreadable values fall back to the defaults, so a broken
 * file never prevents the client from starting.</p>
 */
public final class ClientConfig {

    public static final int DEFAULT_CACHE_MB = 512;
    public static final int MIN_CACHE_MB = 64;
    public static final int MAX_CACHE_MB = 8192;
    public static final int CACHE_STEP_MB = 64;

    public static final int DEFAULT_VOLUME_PERCENT = 100;
    public static final int MIN_VOLUME_PERCENT = 0;
    public static final int MAX_VOLUME_PERCENT = 200;
    public static final int VOLUME_STEP_PERCENT = 10;

    private static final String FILE_NAME = "bilidisc-client.json";

    /** Playback quality preference. All values fall back to whatever Bilibili actually offers. */
    public enum AudioQuality {
        AUTO("auto", "screen.bilidisc.config_quality_auto"),
        HIGH("high", "screen.bilidisc.config_quality_high"),
        MEDIUM("medium", "screen.bilidisc.config_quality_medium"),
        LOW("low", "screen.bilidisc.config_quality_low");

        private final String id;
        private final String translationKey;

        AudioQuality(String id, String translationKey) {
            this.id = id;
            this.translationKey = translationKey;
        }

        public String id() {
            return this.id;
        }

        public String translationKey() {
            return this.translationKey;
        }

        public AudioQuality next() {
            AudioQuality[] values = values();
            return values[(ordinal() + 1) % values.length];
        }

        public static AudioQuality fromId(String value) {
            if (value != null) {
                String normalized = value.trim().toLowerCase(Locale.ROOT);
                for (AudioQuality quality : values()) {
                    if (quality.id.equals(normalized)) {
                        return quality;
                    }
                }
            }
            return AUTO;
        }
    }

    private int cacheLimitMb = DEFAULT_CACHE_MB;
    private int volumePercent = DEFAULT_VOLUME_PERCENT;
    private AudioQuality audioQuality = AudioQuality.AUTO;
    private boolean prefetchEnabled = true;
    private boolean hudEnabled = false;
    private Path file;

    /** Loads from {@code file}; missing/corrupt files leave the defaults in place. */
    public synchronized void load(Path file) {
        this.file = file == null ? null : file.toAbsolutePath().normalize();
        this.cacheLimitMb = DEFAULT_CACHE_MB;
        this.volumePercent = DEFAULT_VOLUME_PERCENT;
        this.audioQuality = AudioQuality.AUTO;
        this.prefetchEnabled = true;
        this.hudEnabled = false;
        if (this.file == null || !Files.isRegularFile(this.file)) {
            return;
        }
        try {
            String json = Files.readString(this.file, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (root == null || !root.isJsonObject()) {
                return;
            }
            JsonObject object = root.getAsJsonObject();
            this.cacheLimitMb = clampCache(readInt(object, "cacheLimitMb", DEFAULT_CACHE_MB));
            this.volumePercent = clampVolume(readInt(object, "volumePercent", DEFAULT_VOLUME_PERCENT));
            this.audioQuality = AudioQuality.fromId(readString(object, "audioQuality", "auto"));
            this.prefetchEnabled = readBoolean(object, "prefetchEnabled", true);
            this.hudEnabled = readBoolean(object, "hudEnabled", false);
        } catch (RuntimeException | IOException e) {
            // A malformed config must not stop the client; defaults are already set.
            this.cacheLimitMb = DEFAULT_CACHE_MB;
            this.volumePercent = DEFAULT_VOLUME_PERCENT;
            this.audioQuality = AudioQuality.AUTO;
            this.prefetchEnabled = true;
            this.hudEnabled = false;
        }
    }

    /** Persists the current values, creating the parent directory when needed. */
    public synchronized void save() throws IOException {
        if (this.file == null) {
            throw new IOException("config file path is not set");
        }
        Path parent = this.file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        JsonObject object = new JsonObject();
        object.addProperty("cacheLimitMb", this.cacheLimitMb);
        object.addProperty("volumePercent", this.volumePercent);
        object.addProperty("audioQuality", this.audioQuality.id());
        object.addProperty("prefetchEnabled", this.prefetchEnabled);
        object.addProperty("hudEnabled", this.hudEnabled);

        Path temp = Files.createTempFile(parent, FILE_NAME + ".", ".tmp");
        try {
            Files.writeString(temp, object.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(temp, this.file, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, this.file, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // Best-effort cleanup; the original failure is more useful.
                }
            }
        }
    }

    public synchronized int cacheLimitMb() {
        return this.cacheLimitMb;
    }

    public synchronized void setCacheLimitMb(int value) {
        this.cacheLimitMb = clampCache(value);
    }

    public synchronized long cacheLimitBytes() {
        return (long) this.cacheLimitMb * 1024L * 1024L;
    }

    public synchronized int volumePercent() {
        return this.volumePercent;
    }

    public synchronized void setVolumePercent(int value) {
        this.volumePercent = clampVolume(value);
    }

    public synchronized float volumeMultiplier() {
        return this.volumePercent / 100.0f;
    }

    public synchronized AudioQuality audioQuality() {
        return this.audioQuality;
    }

    public synchronized void setAudioQuality(AudioQuality value) {
        this.audioQuality = value == null ? AudioQuality.AUTO : value;
    }

    public synchronized boolean prefetchEnabled() {
        return this.prefetchEnabled;
    }

    public synchronized void setPrefetchEnabled(boolean value) {
        this.prefetchEnabled = value;
    }

    public synchronized boolean hudEnabled() {
        return this.hudEnabled;
    }

    public synchronized void setHudEnabled(boolean value) {
        this.hudEnabled = value;
    }

    /** Config file path, or {@code null} before {@link #load(Path)}. */
    public synchronized Path file() {
        return this.file;
    }

    private static int clampCache(int value) {
        return Math.max(MIN_CACHE_MB, Math.min(MAX_CACHE_MB, value));
    }

    private static int clampVolume(int value) {
        return Math.max(MIN_VOLUME_PERCENT, Math.min(MAX_VOLUME_PERCENT, value));
    }

    private static int readInt(JsonObject object, String key, int fallback) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        try {
            return element.getAsInt();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static String readString(JsonObject object, String key, String fallback) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isString()) {
            return fallback;
        }
        return element.getAsString();
    }

    private static boolean readBoolean(JsonObject object, String key, boolean fallback) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive()
                || !element.getAsJsonPrimitive().isBoolean()) {
            return fallback;
        }
        return element.getAsBoolean();
    }
}
