package com.colin101.bilidisc.client.audio;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.BiliDisc;
import com.colin101.bilidisc.audio.AudioDecodeException;
import com.colin101.bilidisc.audio.AudioFormatInfo;
import com.colin101.bilidisc.audio.FfmpegAudioDecoder;
import com.colin101.bilidisc.audio.Fmp4AudioDecoder;
import com.colin101.bilidisc.audio.PcmSink;
import com.colin101.bilidisc.bili.AudioCache;
import com.colin101.bilidisc.bili.BiliApiException;
import com.colin101.bilidisc.bili.BiliPlayUrl;
import com.colin101.bilidisc.client.ClientServices;
import com.colin101.bilidisc.network.StartPlaybackPayload;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;

/**
 * One server-sent jukebox session: download → cache → decode → play on its own daemon thread.
 *
 * <p>Lifecycle: {@link #start()} spawns the worker, {@link #stop(String)} is the only way to abort it
 * (it is idempotent and safe from any thread). The worker walks a small state machine:</p>
 *
 * <pre>
 * NEW ──start()──▶ RESOLVING (cache / download / probe) ──▶ DECODING ──▶ DONE
 *                       │                                     │
 *                       └────────── stop() ───────────────────┴──▶ STOPPED
 * </pre>
 *
 * <p>Stop is signalled by {@link #stopped} <em>and</em> by closing the {@link SourceDataLine}: a
 * blocked {@code line.write(...)} cannot be interrupted, so the line is closed underneath it and the
 * resulting {@link IllegalStateException} is turned back into a {@link PlaybackStoppedException}
 * inside the sink. Every failure path ends in {@code finally}, which closes the line and unregisters
 * the session from {@link ClientAudioManager}.</p>
 */
final class Playback implements Runnable {

    private static final byte[] NO_BYTES = new byte[0];

    /** Signed media URLs must never reach the log; see {@link #describeError(Throwable)}. */
    private static final Pattern URL_PATTERN = Pattern.compile("https?://\\S+");

    private static final int MAX_ERROR_CHARS = 300;

    private final UUID sessionId;
    private final BiliAudio audio;
    private final BlockPos pos;
    private final long offsetMs;

    /** Jukebox centre in world coordinates; gain is measured from here. */
    private final double centerX;
    private final double centerY;
    private final double centerZ;

    /** Server-configured audible radius for this session. */
    private final double rangeBlocks;

    private volatile String cacheKey;
    private final AtomicBoolean stopped = new AtomicBoolean();

    private volatile SourceDataLine line;
    private volatile Thread thread;
    private volatile boolean running;

    private volatile PlaybackPhase phase = PlaybackPhase.DOWNLOADING;
    private volatile long downloadedBytes;
    private volatile long totalBytes = -1L;
    private volatile long durationMs;
    private volatile long playStartedNanos;
    private volatile int streamId;

    Playback(StartPlaybackPayload payload) {
        this.sessionId = payload.sessionId();
        this.audio = payload.audio();
        this.pos = payload.pos();
        this.offsetMs = Math.max(0L, payload.offsetMs());
        this.centerX = pos.getX() + 0.5d;
        this.centerY = pos.getY() + 0.5d;
        this.centerZ = pos.getZ() + 0.5d;
        int configuredRange = payload.rangeBlocks() <= 0
                ? StartPlaybackPayload.DEFAULT_RANGE_BLOCKS
                : payload.rangeBlocks();
        this.rangeBlocks = Math.max(1, Math.min(128, configuredRange));
        this.cacheKey = payload.audio() == null ? "" : AudioSelector.cacheKey(payload.audio(), 0);
        this.durationMs = payload.audio() == null ? 0L : payload.audio().durationMs();
    }

    // ------------------------------------------------------------------ lifecycle

    void start() {
        running = true;
        Thread worker = new Thread(this, ClientAudioManager.nextThreadName());
        worker.setDaemon(true);
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        thread = worker;
        worker.start();
    }

    /** Idempotent: only the first caller does any work, and it never blocks on decoding. */
    void stop(String reason) {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        BiliDisc.LOGGER.debug("Stopping playback of session {} ({}): {}", sessionId, describe(), reason);
        ClientAudioManager.closeLine(line, false);
        line = null;
        Thread worker = thread;
        if (worker != null) {
            worker.interrupt();
        }
    }

    boolean isRunning() {
        return running && !stopped.get();
    }

    /** True when {@code payload} asks for exactly what this playback is already doing. */
    boolean matches(StartPlaybackPayload payload) {
        return payload != null
                && offsetMs == Math.max(0L, payload.offsetMs())
                && pos.equals(payload.pos())
                && audio != null
                && audio.equals(payload.audio());
    }

    /** Snapshot for the HUD; safe from the render thread while the worker is running. */
    PlaybackStatus status() {
        long elapsed = 0L;
        if (this.phase == PlaybackPhase.PLAYING && this.playStartedNanos > 0L) {
            elapsed = this.offsetMs + Math.max(0L, (System.nanoTime() - this.playStartedNanos) / 1_000_000L);
        }
        return new PlaybackStatus(
                this.sessionId,
                this.audio == null ? "" : this.audio.title(),
                this.audio == null ? "" : this.audio.pageTitle(),
                this.phase,
                this.downloadedBytes,
                this.totalBytes,
                elapsed,
                this.durationMs,
                this.streamId);
    }

    // ------------------------------------------------------------------ worker

    @Override
    public void run() {
        try {
            if (audio == null || !audio.isValid()) {
                BiliDisc.LOGGER.warn("Ignoring playback for session {}: invalid audio descriptor", sessionId);
                return;
            }
            if (audio.durationMs() > 0L && offsetMs >= audio.durationMs()) {
                BiliDisc.LOGGER.debug("Session {} ({}): offset {}ms is past the end of the {}ms track; nothing to play",
                        sessionId, describe(), offsetMs, audio.durationMs());
                return;
            }
            Path file = ensureCachedFile();
            AudioFormatInfo info = probeOrFail(file);
            if (info.durationMs() > 0L) {
                this.durationMs = info.durationMs();
            }
            if (info.durationMs() > 0L && offsetMs >= info.durationMs()) {
                BiliDisc.LOGGER.info("Session {} ({}): offset {}ms is past the end of {}ms of cached audio; skipping",
                        sessionId, describe(), offsetMs, info.durationMs());
                return;
            }
            play(file, info);
        } catch (PlaybackStoppedException e) {
            if (stopped.get()) {
                BiliDisc.LOGGER.debug("Playback for session {} ({}) stopped early: {}", sessionId, describe(), e.getMessage());
            } else {
                BiliDisc.LOGGER.info("Playback for session {} ({}) ended: {}", sessionId, describe(), e.getMessage());
            }
        } catch (LineUnavailableException e) {
            BiliDisc.LOGGER.error("No usable audio output device for session {} ({}): {}", sessionId, describe(), e.getMessage());
            ClientAudioManager.notifyPlayer("No audio output device available");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            BiliDisc.LOGGER.debug("Playback for session {} ({}) interrupted", sessionId, describe());
        } catch (IOException | RuntimeException e) {
            if (!stopped.get()) {
                BiliDisc.LOGGER.warn("Playback for session {} ({}) failed: {}", sessionId, describe(), describeError(e));
            }
        } finally {
            running = false;
            SourceDataLine open = line;
            line = null;
            ClientAudioManager.closeLine(open, false);
            ClientAudioManager.finished(sessionId, this);
        }
    }

    // ------------------------------------------------------------------ cache / download

    /**
     * Returns a decodable cache file, downloading it when missing. A corrupt cache entry is deleted and
     * fetched again once; if the fresh download is still not a readable fMP4/AAC stream we give up.
     */
    private Path ensureCachedFile() throws IOException, InterruptedException {
        AudioCache cache = ClientServices.cache();
        for (String key : AudioSelector.cacheKeys(audio, ClientServices.CONFIG.audioQuality())) {
            Path existing = cache.getExisting(key);
            if (existing == null) {
                continue;
            }
            if (probeQuietly(existing)) {
                this.cacheKey = key;
                this.phase = PlaybackPhase.STARTING;
                markCached(existing);
                return existing;
            }
            BiliDisc.LOGGER.warn("Cached audio {} for session {} ({}) is unreadable; deleting and re-downloading",
                    existing.getFileName(), sessionId, describe());
            deleteQuietly(existing);
        }
        download(cache);
        Path downloaded = cache.getExisting(cacheKey);
        if (downloaded == null) {
            throw new AudioDecodeException("Download for " + describe() + " produced no cache entry");
        }
        if (!probeQuietly(downloaded)) {
            deleteQuietly(downloaded);
            throw new AudioDecodeException("Downloaded audio for " + describe() + " is not a readable fMP4/AAC stream");
        }
        this.phase = PlaybackPhase.STARTING;
        markCached(downloaded);
        return downloaded;
    }

    private void markCached(Path file) {
        long size = sizeOf(file);
        this.downloadedBytes = Math.max(0L, size);
        this.totalBytes = Math.max(0L, size);
    }

    private void download(AudioCache cache) throws IOException, InterruptedException {
        throwIfStopped();
        BiliPlayUrl playUrl;
        try {
            /* sessdata() is null when nobody logged in; the API then simply offers lower-quality streams. */
            playUrl = ClientServices.BILI.fetchPlayUrl(audio.bvid(), audio.cid(), ClientServices.sessdata());
        } catch (BiliApiException e) {
            /* The code (e.g. -101 not logged in, -404 gone) is safe to surface; the raw message is not always. */
            BiliDisc.LOGGER.warn("Bilibili rejected the playurl request for session {} ({}): {}",
                    sessionId, describe(), describeError(e));
            ClientAudioManager.notifyPlayer("Bilibili refused the audio request (code " + e.apiCode() + ")");
            throw new IOException("playurl request for " + describe() + " rejected: " + e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new IOException("playurl request for " + describe() + " rejected locally: " + e.getMessage(), e);
        }
        throwIfStopped();

        AudioSelector.Selection selection = AudioSelector.select(playUrl, audio,
                ClientServices.CONFIG.audioQuality());
        BiliPlayUrl.AudioStream stream = selection.stream();
        this.cacheKey = selection.cacheKey();
        this.streamId = stream.id();
        Path alreadyCached = cache.getExisting(this.cacheKey);
        if (alreadyCached != null && probeQuietly(alreadyCached)) {
            BiliDisc.LOGGER.debug("Session {} ({}) found stream {} in the cache after resolving playurl",
                    sessionId, describe(), stream.id());
            this.phase = PlaybackPhase.STARTING;
            markCached(alreadyCached);
            return;
        }
        BiliDisc.LOGGER.info("Downloading audio for session {} ({}): stream id={} codecs={} bandwidth={}",
                sessionId, describe(), stream.id(), stream.codecs(), stream.bandwidth());

        this.phase = PlaybackPhase.DOWNLOADING;
        this.downloadedBytes = 0L;
        this.totalBytes = -1L;
        Path temp = cache.tempFile(this.cacheKey);
        Path committed = null;
        try {
            ClientServices.BILI.downloadAudio(stream, temp, ClientAudioManager.MAX_DOWNLOAD_BYTES,
                    (downloaded, total) -> {
                        this.downloadedBytes = downloaded;
                        this.totalBytes = total;
                    });
            committed = cache.commit(temp, this.cacheKey);
            ClientAudioManager.rememberCodec(this.cacheKey, stream.isAacLc());
            markCached(committed);
            cache.enforceLimit(committed);
        } finally {
            deleteQuietly(temp);
        }
        if (committed != null) {
            BiliDisc.LOGGER.info("Cached audio for session {} ({}) as {} ({} bytes, aacLc={})",
                    sessionId, describe(), committed.getFileName(), sizeOf(committed), stream.isAacLc());
        }
    }

    private static AudioFormatInfo probeOrFail(Path file) throws IOException {
        try {
            return Fmp4AudioDecoder.probe(file);
        } catch (IOException | RuntimeException e) {
            throw new AudioDecodeException("Cannot probe " + file.getFileName() + ": " + e.getMessage(), e);
        }
    }

    private static boolean probeQuietly(Path file) {
        try {
            Fmp4AudioDecoder.probe(file);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ decode / play

    private void play(Path file, AudioFormatInfo info) throws IOException, InterruptedException, LineUnavailableException {
        boolean jcodec = useJCodec(file);
        if (!jcodec && !ClientAudioManager.isFfmpegAvailable()) {
            BiliDisc.LOGGER.error("Cannot play session {} ({}): the stream is not AAC-LC and ffmpeg was not found on PATH",
                    sessionId, describe());
            ClientAudioManager.notifyPlayer("Cannot play this audio: ffmpeg is required for this stream");
            return;
        }
        throwIfStopped();

        this.phase = PlaybackPhase.STARTING;
        SourceDataLine opened = ClientAudioManager.openLine(info);
        line = opened;
        try {
            if (stopped.get()) {
                throw new PlaybackStoppedException("stopped before the audio line started");
            }
            BiliDisc.LOGGER.debug("Playing session {} ({}) at offset {}ms ({}Hz {}ch {}bit bigEndian={} via {})",
                    sessionId, describe(), offsetMs, info.sampleRate(), info.channels(), info.bitsPerSample(),
                    info.bigEndian(), jcodec ? "jcodec" : "ffmpeg");
            opened.start();
            this.playStartedNanos = System.nanoTime();
            this.phase = PlaybackPhase.PLAYING;
            PcmSink sink = new GainSink(opened);
            if (jcodec) {
                Fmp4AudioDecoder.decode(file, offsetMs, sink);
            } else {
                FfmpegAudioDecoder.decode(file, offsetMs, sink, ClientAudioManager.FFMPEG, info);
            }
            if (!stopped.get()) {
                BiliDisc.LOGGER.debug("Session {} ({}) finished playing", sessionId, describe());
            }
        } finally {
            line = null;
            ClientAudioManager.closeLine(opened, !stopped.get());
        }
    }

    /**
     * JCodec handles AAC-LC only. Downloaded streams tell us which codec they are; a file that was
     * already in the cache from an earlier process does not, so decode one frame to find out.
     */
    private boolean useJCodec(Path file) {
        Boolean known = ClientAudioManager.knownCodec(cacheKey);
        if (known != null) {
            return known;
        }
        boolean aacLc = sniffAacLc(file);
        ClientAudioManager.rememberCodec(cacheKey, aacLc);
        return aacLc;
    }

    private static boolean sniffAacLc(Path file) {
        FirstFrameSink sink = new FirstFrameSink();
        try {
            Fmp4AudioDecoder.decode(file, 0L, sink);
            return sink.sawFrame();
        } catch (FirstFrameSink.Stop stop) {
            return true;
        } catch (IOException | RuntimeException e) {
            BiliDisc.LOGGER.info("JCodec cannot decode {} ({}); falling back to ffmpeg", file.getFileName(), describeError(e));
            return false;
        }
    }

    // ------------------------------------------------------------------ helpers

    private String describe() {
        return audio == null ? "<no audio>" : audio.bvid() + " cid " + audio.cid();
    }

    private void throwIfStopped() throws PlaybackStoppedException {
        if (stopped.get()) {
            throw new PlaybackStoppedException("stopped");
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return -1L;
        }
    }

    /**
     * Error text safe to log: Bilibili's media URLs are signed, so any URL in a message is replaced and
     * the whole thing is length-capped. Never called with cookies — those are not part of any exception
     * message on this path.
     */
    private static String describeError(Throwable error) {
        String message = error.getMessage();
        String text = (message == null || message.isBlank())
                ? error.getClass().getSimpleName()
                : error.getClass().getSimpleName() + ": " + message;
        text = URL_PATTERN.matcher(text).replaceAll("<url>");
        return text.length() <= MAX_ERROR_CHARS ? text : text.substring(0, MAX_ERROR_CHARS) + "…";
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            BiliDisc.LOGGER.debug("Could not delete {}: {}", file.getFileName(), e.toString());
        }
    }

    // ------------------------------------------------------------------ sinks

    /**
     * Thrown from inside the decode sink to unwind {@code Fmp4AudioDecoder.decode} /
     * {@code FfmpegAudioDecoder.decode} promptly. It is an {@link IOException} on purpose: both decoders
     * already propagate sink IOExceptions unchanged.
     */
    private static final class PlaybackStoppedException extends IOException {

        private static final long serialVersionUID = 1L;

        PlaybackStoppedException(String message) {
            super(message);
        }

        PlaybackStoppedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Applies the live volume envelope (sound-source volume × 64-block squared falloff) and pushes the
     * PCM to the line. Gain is recomputed for every chunk so a moving player, a volume slider change or
     * walking out of range all take effect mid-track.
     */
    private final class GainSink implements PcmSink {

        private final SourceDataLine target;
        private byte[] buffer = NO_BYTES;

        GainSink(SourceDataLine target) {
            this.target = target;
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            if (length <= 0) {
                return;
            }
            throwIfStopped();
            /* 16-bit samples: never hand a dangling odd byte to the line. */
            int usable = length & ~1;
            if (usable <= 0) {
                return;
            }
            float gain = currentGain();
            if (gain >= 1.0f) {
                writeFully(data, offset, usable);
                return;
            }
            if (buffer.length < usable) {
                buffer = new byte[usable];
            }
            applyGain(data, offset, buffer, usable, gain);
            writeFully(buffer, 0, usable);
        }

        /** Linear falloff squared, then the RECORDS sound slider, clamped to 0..1. Silence stays silent. */
        private float currentGain() throws PlaybackStoppedException {
            Minecraft minecraft = Minecraft.getInstance();
            LocalPlayer player = minecraft.player;
            if (player == null || minecraft.level == null) {
                throw new PlaybackStoppedException("the client left the world");
            }
            double dx = player.getX() - centerX;
            double dy = player.getY() - centerY;
            double dz = player.getZ() - centerZ;
            double distanceSq = dx * dx + dy * dy + dz * dz;
            double attenuation = 0.0d;
            if (distanceSq < Playback.this.rangeBlocks * Playback.this.rangeBlocks) {
                double falloff = 1.0d - Math.sqrt(distanceSq) / Playback.this.rangeBlocks;
                attenuation = falloff * falloff;
            }
            double gain = attenuation * ClientAudioManager.recordVolume();
            if (gain <= 0.0d) {
                return 0.0f;
            }
            return gain >= 1.0d ? 1.0f : (float) gain;
        }

        private void writeFully(byte[] data, int offset, int length) throws IOException {
            int written = 0;
            while (written < length) {
                throwIfStopped();
                int chunk;
                try {
                    chunk = target.write(data, offset + written, length - written);
                } catch (IllegalStateException e) {
                    /* stop() closed the line underneath a blocking write. */
                    throw new PlaybackStoppedException("audio line closed", e);
                }
                if (chunk <= 0) {
                    if (stopped.get()) {
                        throw new PlaybackStoppedException("stopped");
                    }
                    throw new IOException("audio output line accepted no data");
                }
                written += chunk;
            }
        }
    }

    /** Scales signed 16-bit little-endian samples in place into {@code out}. */
    private static void applyGain(byte[] in, int inOffset, byte[] out, int length, float gain) {
        for (int i = 0; i < length; i += 2) {
            int low = in[inOffset + i] & 0xff;
            int high = in[inOffset + i + 1];
            int sample = (high << 8) | low;
            int scaled = (int) (sample * gain);
            if (scaled > Short.MAX_VALUE) {
                scaled = Short.MAX_VALUE;
            } else if (scaled < Short.MIN_VALUE) {
                scaled = Short.MIN_VALUE;
            }
            out[i] = (byte) scaled;
            out[i + 1] = (byte) (scaled >> 8);
        }
    }

    /** Aborts a probe decode as soon as the first PCM chunk arrives. */
    private static final class FirstFrameSink implements PcmSink {

        private static final class Stop extends RuntimeException {

            private static final long serialVersionUID = 1L;

            Stop() {
                super("first frame decoded", null, false, false);
            }
        }

        private boolean frame;

        @Override
        public void write(byte[] data, int offset, int length) {
            if (length > 0) {
                frame = true;
                throw new Stop();
            }
        }

        boolean sawFrame() {
            return frame;
        }
    }
}
