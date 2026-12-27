package com.colin101.bilidisc.audio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Fallback audio decoder that pipes a local file through an external ffmpeg executable and forwards the
 * decoded 16-bit little-endian PCM. No network URL or cookie is ever passed to ffmpeg.
 *
 * <p>The PCM format is whatever ffmpeg decodes natively: the command line contains no {@code -ar}/{@code -ac}/
 * {@code -acodec pcm_*} conversion options other than the sample format, so for an fMP4/AAC stream it matches
 * {@link Fmp4AudioDecoder#probe(Path)} (48000 Hz, 2 channels, 16-bit LE for the Bilibili 30280 stream).</p>
 */
public final class FfmpegAudioDecoder {

    private static final int STDERR_LIMIT = 64 * 1024;
    private static final int READ_BUFFER = 64 * 1024;

    private FfmpegAudioDecoder() {
    }

    /**
     * Decodes {@code file} with ffmpeg and writes 16-bit LE PCM to {@code sink}, dropping the first
     * {@code skipMs} milliseconds. The skip is done in Java (byte-exact, using the format from
     * {@link Fmp4AudioDecoder#probe(Path)}) when the file is an fMP4 stream; otherwise ffmpeg's own
     * output-side {@code -ss} is used so the method still works for other containers.
     */
    public static void decode(Path file, long skipMs, PcmSink sink, String ffmpegExecutable) throws IOException {
        AudioFormatInfo format = null;
        if (skipMs > 0) {
            try {
                format = Fmp4AudioDecoder.probe(file);
            } catch (IOException | RuntimeException e) {
                format = null; // not an fMP4 stream: let ffmpeg seek by time instead
            }
        }
        decode(file, skipMs, sink, ffmpegExecutable, format);
    }

    /**
     * Same as {@link #decode(Path, long, PcmSink, String)} but the caller supplies the PCM format so the skip
     * is always dropped in Java (no {@code -ss}); pass {@code null} to let ffmpeg seek by time.
     */
    public static void decode(Path file, long skipMs, PcmSink sink, String ffmpegExecutable, AudioFormatInfo format)
            throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("file");
        }
        if (sink == null) {
            throw new IllegalArgumentException("sink");
        }
        if (ffmpegExecutable == null || ffmpegExecutable.isBlank()) {
            throw new IllegalArgumentException("ffmpegExecutable");
        }
        if (!Files.isRegularFile(file)) {
            throw new AudioDecodeException("Not a readable local file: " + file);
        }

        long skipBytes = 0;
        boolean timeSeek = false;
        if (skipMs > 0) {
            if (format != null && format.bytesPerSecond() > 0) {
                long bytesPerSecond = format.bytesPerSecond();
                skipBytes = skipMs > Long.MAX_VALUE / bytesPerSecond
                        ? Long.MAX_VALUE
                        : skipMs * bytesPerSecond / 1000;
            } else {
                timeSeek = true;
            }
        }

        List<String> command = new ArrayList<>();
        command.add(ffmpegExecutable);
        command.add("-v");
        command.add("error");
        command.add("-nostdin");
        command.add("-i");
        command.add(file.toAbsolutePath().toString());
        if (timeSeek) {
            // Output-side -ss: ffmpeg decodes from the start and discards until this timestamp, which is the
            // time-based equivalent of dropping the first skipMs of PCM. No -ar/-ac/-sample_fmt conversion is
            // requested, so the sample layout stays the one probe() reports.
            command.add("-ss");
            command.add(String.format(Locale.ROOT, "%.3f", skipMs / 1000.0));
        }
        command.add("-vn");
        command.add("-f");
        command.add("s16le");
        command.add("-acodec");
        command.add("pcm_s16le");
        command.add("-");

        Process process = new ProcessBuilder(command).start();
        StderrDrain stderr = new StderrDrain(process.getErrorStream());
        Thread stderrThread = new Thread(stderr, "ffmpeg-stderr-drain");
        stderrThread.setDaemon(true);
        stderrThread.start();

        InputStream stdout = process.getInputStream();
        boolean completed = false;
        try {
            closeQuietly(process.getOutputStream()); // ffmpeg must not wait for stdin
            long remainingSkip = skipBytes;
            byte[] buffer = new byte[READ_BUFFER];
            while (true) {
                int n = stdout.read(buffer);
                if (n < 0) {
                    break;
                }
                if (n == 0) {
                    continue;
                }
                int offset = 0;
                int length = n;
                if (remainingSkip > 0) {
                    int drop = (int) Math.min(remainingSkip, (long) length);
                    remainingSkip -= drop;
                    offset = drop;
                    length -= drop;
                }
                if (length > 0) {
                    sink.write(buffer, offset, length);
                }
            }

            int exitCode = process.waitFor();
            joinQuietly(stderrThread);
            if (exitCode != 0) {
                String error = stderr.text().trim();
                throw new AudioDecodeException("ffmpeg exited with code " + exitCode + " while decoding " + file
                        + (error.isEmpty() ? " (no stderr output)" : ": " + error));
            }
            completed = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AudioDecodeException("Interrupted while waiting for ffmpeg decoding " + file, e);
        } finally {
            // Kill the process BEFORE closing stdout: closing a Process pipe drains it to EOF, which would
            // block for as long as ffmpeg keeps running (e.g. after the sink threw).
            if (!completed) {
                terminate(process);
            }
            closeQuietly(stdout);
        }
    }

    /** Returns true when {@code ffmpegExecutable -version} starts and exits with code 0. */
    public static boolean isAvailable(String ffmpegExecutable) {
        if (ffmpegExecutable == null || ffmpegExecutable.isBlank()) {
            return false;
        }
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(ffmpegExecutable, "-version");
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            process = builder.start();
            closeQuietly(process.getOutputStream());
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                return false;
            }
            return process.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static void terminate(Process process) {
        closeQuietly(process.getOutputStream());
        // On Windows a .cmd/.bat launcher (used by tests, and by some ffmpeg shims) is a shell whose child
        // would survive killing only the shell; take the descendants down as well.
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            process.descendants().forEach(descendants::add);
        } catch (RuntimeException ignored) {
            // best effort
        }
        process.destroy();
        for (ProcessHandle descendant : descendants) {
            descendant.destroyForcibly();
        }
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        closeQuietly(process.getInputStream());
        closeQuietly(process.getErrorStream());
    }

    private static void joinQuietly(Thread thread) {
        try {
            thread.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // nothing useful to do
            }
        }
    }

    /** Drains stderr on its own thread (so ffmpeg cannot block on a full pipe) and keeps a bounded copy. */
    private static final class StderrDrain implements Runnable {
        private final InputStream stream;
        private final ByteArrayOutputStream captured = new ByteArrayOutputStream();

        StderrDrain(InputStream stream) {
            this.stream = stream;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[4096];
            try (InputStream in = stream) {
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    synchronized (this) {
                        int room = STDERR_LIMIT - captured.size();
                        if (room > 0) {
                            captured.write(buffer, 0, Math.min(n, room));
                        }
                    }
                }
            } catch (IOException ignored) {
                // process went away; whatever was captured so far is still useful
            }
        }

        synchronized String text() {
            return captured.toString(StandardCharsets.UTF_8);
        }
    }
}
