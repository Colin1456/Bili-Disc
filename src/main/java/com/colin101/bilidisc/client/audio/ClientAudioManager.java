package com.colin101.bilidisc.client.audio;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.BiliDisc;
import com.colin101.bilidisc.audio.AudioFormatInfo;
import com.colin101.bilidisc.audio.FfmpegAudioDecoder;
import com.colin101.bilidisc.bili.AudioCache;
import com.colin101.bilidisc.bili.BiliPlayUrl;
import com.colin101.bilidisc.client.ClientConfig;
import com.colin101.bilidisc.client.ClientServices;
import com.colin101.bilidisc.network.StartPlaybackPayload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;

/**
 * Client-side owner of every Bilibili jukebox stream that is currently audible.
 *
 * <p>The server tells us what to play ({@link StartPlaybackPayload}) and when to stop; everything
 * between — downloading, caching, decoding, mixing the per-frame gain and writing to the sound card —
 * happens on a per-session {@link Playback} worker thread. {@link #start(StartPlaybackPayload)} only
 * registers the session and spawns that thread, so it is safe to call from the network thread and it
 * never blocks on the network, the disk or the audio device.</p>
 *
 * <p>Public surface is deliberately tiny because {@code BiliDiscClient} is the only caller:
 * {@link #start(StartPlaybackPayload)}, {@link #stop(UUID)} and {@link #stopAll()}.</p>
 */
public final class ClientAudioManager {

    /** Audible range of a jukebox, in blocks; matches the server's broadcast radius. */
    static final double RANGE_BLOCKS = 64.0d;

    static final double RANGE_SQ = RANGE_BLOCKS * RANGE_BLOCKS;

    /** Hard cap handed to the downloader; longer tracks are refused rather than filling the disk. */
    static final long MAX_DOWNLOAD_BYTES = 192L * 1024L * 1024L;

    static final String FFMPEG = "ffmpeg";

    private static final Map<UUID, Playback> PLAYBACKS = new ConcurrentHashMap<>();

    /**
     * Cache key → "is this an AAC-LC stream". Populated from the DASH metadata when we download and by
     * decoding a single frame when we inherit a cache file from an earlier process.
     */
    private static final Map<String, Boolean> KNOWN_AAC_LC = new ConcurrentHashMap<>();

    private static final AtomicInteger THREAD_SEQUENCE = new AtomicInteger();

    /** Serialises start/stop bookkeeping only; never held while decoding. */
    private static final Object START_LOCK = new Object();

    /** Memoised {@code ffmpeg -version} probe: null = not checked yet. */
    private static volatile Boolean ffmpegAvailable;

    private ClientAudioManager() {
    }

    // ------------------------------------------------------------------ public API

    /**
     * Starts (or restarts) the playback of {@code payload}. Returns immediately; a duplicate start for a
     * session that is already playing the same track at the same offset is ignored, and a start that
     * differs in track, offset or position replaces the running playback cleanly.
     */
    public static void start(StartPlaybackPayload payload) {
        if (payload == null || payload.sessionId() == null || payload.audio() == null || payload.pos() == null) {
            BiliDisc.LOGGER.warn("Ignoring start_playback with no session, audio or position payload");
            return;
        }
        UUID sessionId = payload.sessionId();
        Playback playback = new Playback(payload);
        synchronized (START_LOCK) {
            Playback previous = PLAYBACKS.get(sessionId);
            if (previous != null && previous.isRunning()) {
                if (previous.matches(payload)) {
                    BiliDisc.LOGGER.debug("Session {} is already playing {} at offset {}ms; ignoring duplicate start",
                            sessionId, payload.audio().bvid(), Math.max(0L, payload.offsetMs()));
                    return;
                }
                previous.stop("restarted");
            }
            PLAYBACKS.put(sessionId, playback);
        }
        BiliDisc.LOGGER.info("Starting audio for session {} ({} cid {}) at offset {}ms",
                sessionId, payload.audio().bvid(), payload.audio().cid(), Math.max(0L, payload.offsetMs()));
        playback.start();
    }

    /** Stops one session; a no-op when it is not playing. Safe from any thread. */
    public static void stop(UUID sessionId) {
        if (sessionId == null) {
            return;
        }
        Playback playback = PLAYBACKS.remove(sessionId);
        if (playback != null) {
            BiliDisc.LOGGER.debug("Stopping audio for session {}", sessionId);
            playback.stop("stop requested");
        }
    }

    /** Stops everything, e.g. on disconnect. Safe from any thread. */
    public static void stopAll() {
        List<UUID> sessionIds = new ArrayList<>(PLAYBACKS.keySet());
        if (sessionIds.isEmpty()) {
            return;
        }
        BiliDisc.LOGGER.debug("Stopping {} audio session(s)", sessionIds.size());
        for (UUID sessionId : sessionIds) {
            Playback playback = PLAYBACKS.remove(sessionId);
            if (playback != null) {
                playback.stop("stop all");
            }
        }
    }

    /** Immutable snapshots for the HUD; ordered by title so the rows do not jump around. */
    public static List<PlaybackStatus> statuses() {
        List<PlaybackStatus> result = new ArrayList<>();
        for (Playback playback : PLAYBACKS.values()) {
            if (playback.isRunning()) {
                result.add(playback.status());
            }
        }
        result.sort(Comparator.comparing(PlaybackStatus::title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(status -> status.sessionId().toString()));
        return result;
    }

    // ------------------------------------------------------------------ prefetch

    private static final Set<String> PREFETCHING = ConcurrentHashMap.newKeySet();

    /**
     * Downloads a page's selected stream in the background right after the server accepts the
     * recording request. Does nothing when prefetch is disabled or the file is already cached.
     */
    public static void prefetch(BiliAudio audio) {
        if (audio == null || !audio.isValid() || !ClientServices.CONFIG.prefetchEnabled()) {
            return;
        }
        ClientConfig.AudioQuality quality = ClientServices.CONFIG.audioQuality();
        String jobKey = audio.bvid() + "-" + audio.cid() + "-" + quality.id();
        if (!PREFETCHING.add(jobKey)) {
            return;
        }
        ClientServices.io().execute(() -> {
            try {
                AudioCache cache = ClientServices.cache();
                for (String key : AudioSelector.cacheKeys(audio, quality)) {
                    if (cache.getExisting(key) != null) {
                        return;
                    }
                }
                BiliPlayUrl playUrl = ClientServices.BILI.fetchPlayUrl(
                        audio.bvid(), audio.cid(), ClientServices.sessdata());
                AudioSelector.Selection selection = AudioSelector.select(playUrl, audio, quality);
                if (cache.getExisting(selection.cacheKey()) != null) {
                    return;
                }
                Path temp = cache.tempFile(selection.cacheKey());
                try {
                    ClientServices.BILI.downloadAudio(selection.stream(), temp, MAX_DOWNLOAD_BYTES);
                    Path committed = cache.commit(temp, selection.cacheKey());
                    cache.enforceLimit(committed);
                    BiliDisc.LOGGER.info("Prefetched audio {} ({} bytes, stream {})",
                            selection.cacheKey(), safeSize(committed), selection.stream().id());
                } finally {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                        // Best-effort cleanup; a committed file was moved away already.
                    }
                }
            } catch (Exception e) {
                // Prefetch is best-effort and must never surface an error to the player.
                BiliDisc.LOGGER.debug("Prefetch for {} cid {} failed: {}",
                        audio.bvid(), audio.cid(), e.getClass().getSimpleName());
            } finally {
                PREFETCHING.remove(jobKey);
            }
        });
    }

    private static long safeSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1L;
        }
    }

    // ------------------------------------------------------------------ registry

    static String nextThreadName() {
        return "bilidisc-audio-" + THREAD_SEQUENCE.incrementAndGet();
    }

    /** Called from a worker's {@code finally}; removes the session only if it is still this playback. */
    static void finished(UUID sessionId, Playback playback) {
        PLAYBACKS.remove(sessionId, playback);
    }

    // ------------------------------------------------------------------ codec bookkeeping

    static Boolean knownCodec(String cacheKey) {
        return cacheKey == null ? null : KNOWN_AAC_LC.get(cacheKey);
    }

    static void rememberCodec(String cacheKey, boolean aacLc) {
        if (cacheKey != null && !cacheKey.isEmpty()) {
            KNOWN_AAC_LC.put(cacheKey, aacLc);
        }
    }

    /** {@code ffmpeg -version} is launched once per process; failure means "no ffmpeg fallback". */
    static boolean isFfmpegAvailable() {
        Boolean cached = ffmpegAvailable;
        if (cached != null) {
            return cached;
        }
        boolean available;
        try {
            available = FfmpegAudioDecoder.isAvailable(FFMPEG);
        } catch (RuntimeException e) {
            available = false;
        }
        if (!available) {
            BiliDisc.LOGGER.warn("ffmpeg was not found on PATH; HE-AAC streams cannot be decoded");
        }
        ffmpegAvailable = available;
        return available;
    }

    // ------------------------------------------------------------------ audio device

    /**
     * Opens a {@link SourceDataLine} for the probed format with roughly 100ms of buffering, which keeps
     * playback smooth without making {@link #stop(UUID)} feel laggy.
     */
    static SourceDataLine openLine(AudioFormatInfo info) throws LineUnavailableException {
        AudioFormat format = new AudioFormat(info.sampleRate(), info.bitsPerSample(), info.channels(), true,
                info.bigEndian());
        int bufferBytes = (int) Math.min(Integer.MAX_VALUE, Math.max(4096L, info.bytesPerSecond() / 10L));
        DataLine.Info lineInfo = new DataLine.Info(SourceDataLine.class, format);
        if (!AudioSystem.isLineSupported(lineInfo)) {
            throw new LineUnavailableException("no audio output line supports " + format);
        }
        SourceDataLine line;
        try {
            line = (SourceDataLine) AudioSystem.getLine(lineInfo);
        } catch (IllegalArgumentException e) {
            throw new LineUnavailableException("no audio output device: " + e.getMessage());
        }
        try {
            line.open(format, bufferBytes);
        } catch (IllegalArgumentException e) {
            /* Some devices reject the requested buffer size outright; that is still "no usable line". */
            closeLine(line, false);
            throw new LineUnavailableException("audio device rejected " + format + " with a " + bufferBytes
                    + "-byte buffer: " + e.getMessage());
        }
        return line;
    }

    /** Drains (optionally), then stops, flushes and closes; every step tolerates an already dead line. */
    static void closeLine(SourceDataLine line, boolean drain) {
        if (line == null) {
            return;
        }
        if (drain) {
            try {
                line.drain();
            } catch (RuntimeException ignored) {
                // the device disappeared mid-track
            }
        }
        try {
            line.stop();
        } catch (RuntimeException ignored) {
            // already closed, or the device disappeared
        }
        try {
            line.flush();
        } catch (RuntimeException ignored) {
            // already closed, or the device disappeared
        }
        try {
            line.close();
        } catch (RuntimeException ignored) {
            // already closed, or the device disappeared
        }
    }

    // ------------------------------------------------------------------ game access

    /** Current RECORDS slider value times the mod volume multiplier, clamped to 0..1. */
    static float recordVolume() {
        try {
            float vanilla = Minecraft.getInstance().options.getFinalSoundSourceVolume(SoundSource.RECORDS);
            float multiplier = ClientServices.CONFIG.volumeMultiplier();
            return Math.max(0.0f, Math.min(1.0f, vanilla * multiplier));
        } catch (RuntimeException e) {
            return 1.0f;
        }
    }

    /**
     * Shows a short message above the hotbar. Must run on the client thread, so the message is handed to
     * the game loop; nothing happens when the player is already gone.
     */
    static void notifyPlayer(String message) {
        Minecraft minecraft;
        try {
            minecraft = Minecraft.getInstance();
        } catch (RuntimeException e) {
            return;
        }
        try {
            minecraft.execute(() -> {
                LocalPlayer player = minecraft.player;
                if (player != null) {
                    player.sendOverlayMessage(Component.literal(message));
                }
            });
        } catch (RuntimeException e) {
            BiliDisc.LOGGER.debug("Could not show '{}' to the player: {}", message, e.toString());
        }
    }
}
