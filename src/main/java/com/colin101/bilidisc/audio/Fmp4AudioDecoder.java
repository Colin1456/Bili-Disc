package com.colin101.bilidisc.audio;

import net.sourceforge.jaad.aac.Decoder;
import net.sourceforge.jaad.aac.DecoderConfig;
import net.sourceforge.jaad.aac.Receiver;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java decoder for fragmented MP4 (fMP4) audio as served by Bilibili (ftyp/moov/moof/mdat,
 * raw AAC-LC or HE-AAC). Parsing walks boxes generically; it never relies on fixed offsets. AAC
 * frames are decoded one sample at a time with JAAD and the AudioSpecificConfig is always read
 * from the esds box.
 *
 * <p>All methods are stateless and thread-safe: each call opens its own file channel and decoder.</p>
 */
public final class Fmp4AudioDecoder {

    private static final int MAX_MOOV_BYTES = 32 << 20;
    private static final int MAX_MOOF_BYTES = 64 << 20;
    private static final int MAX_SAMPLE_BYTES = 16 << 20;
    private static final long MAX_SAMPLES_PER_TRUN = 1 << 20;

    private static final int[] AAC_SAMPLE_RATES = {
            96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    };

    private Fmp4AudioDecoder() {
    }

    // ------------------------------------------------------------------ public API

    /**
     * Parses the stream metadata (mdhd/mp4a/esds/mvhd and, when the media duration is not in mdhd,
     * the fragment headers) and returns the PCM format the decoder produces.
     */
    public static AudioFormatInfo probe(Path file) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("file");
        }
        String name = file.toString();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            Init init = readInit(ch, fileSize, name);
            long durationMs = resolveDurationMs(ch, fileSize, init, name);
            return new AudioFormatInfo(init.sampleRate, init.channels, 16, false, durationMs);
        }
    }

    /**
     * Streams every AAC sample of {@code file} through JAAD and writes 16-bit little-endian signed
     * interleaved PCM to {@code sink}. The first {@code skipMs} milliseconds of PCM are dropped before
     * anything is written. PCM is never buffered as a whole: one AAC frame is decoded at a time.
     */
    public static void decode(Path file, long skipMs, PcmSink sink) throws IOException {
        if (file == null) {
            throw new IllegalArgumentException("file");
        }
        if (sink == null) {
            throw new IllegalArgumentException("sink");
        }
        String name = file.toString();
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            Init init = readInit(ch, fileSize, name);
            AudioFormatInfo format = new AudioFormatInfo(init.sampleRate, init.channels, 16, false, 0);

            Decoder decoder;
            try {
                decoder = Decoder.create(init.asc);
            } catch (Exception e) {
                throw new AudioDecodeException(
                        "Cannot create JAAD AAC decoder from AudioSpecificConfig " + hex(init.asc) + " in " + name, e);
            }
            DecoderConfig config = decoder.getConfig();
            if (config != null) {
                if (config.getOutputFrequency() != null && config.getOutputFrequency().getFrequency() > 0) {
                    format = new AudioFormatInfo(config.getOutputFrequency().getFrequency(), format.channels(),
                            16, false, 0);
                }
                if (config.getChannelCount() > 0) {
                    format = new AudioFormatInfo(format.sampleRate(), config.getChannelCount(), 16, false, 0);
                }
            }

            long skipBytes = skipMs <= 0 ? 0 : scaledSkipBytes(skipMs, format.bytesPerSecond());
            PcmReceiver receiver = new PcmReceiver(sink, format, skipBytes);
            long frameIndex = 0;
            long moofIndex = 0;

            long pos = 0;
            while (pos + 8 <= fileSize) {
                Box box = readBoxHeader(ch, pos, fileSize, name);
                if (box == null) {
                    break;
                }
                if ("moof".equals(box.type)) {
                    if (box.size > MAX_MOOF_BYTES) {
                        throw new AudioDecodeException(
                                "'moof' at " + box.offset + " is too large (" + box.size + " bytes) in " + name);
                    }
                    ByteBuffer moof = readAt(ch, box.offset + box.headerSize, (int) (box.size - box.headerSize));
                    List<Sample> samples = new ArrayList<>();
                    parseMoof(moof, box.offset, init, samples, null);

                    for (Sample sample : samples) {
                        frameIndex++;
                        long offset = sample.offset;
                        int size = sample.size;
                        if (offset < 0 || offset > fileSize - size) {
                            throw new AudioDecodeException(
                                    "AAC frame #" + frameIndex + " points outside the file (offset=" + offset
                                            + ", size=" + size + ", fileSize=" + fileSize + ") in " + name);
                        }
                        ByteBuffer frame = readAt(ch, offset, size);
                        frame = stripAdtsHeader(frame);
                        byte[] aacFrame = new byte[frame.remaining()];
                        frame.duplicate().get(aacFrame);

                        try {
                            decoder.decodeFrame(aacFrame, receiver);
                        } catch (DecodeFailure e) {
                            throw decodeFailure(e, frameIndex, moofIndex, offset, size, name);
                        } catch (RuntimeException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new AudioDecodeException(
                                    "Failed to decode AAC frame #" + frameIndex + " (moof #" + moofIndex
                                            + ", fileOffset=" + offset + ", size=" + size + ") in " + name + ": " + e, e);
                        }
                        if (receiver.failure() != null) {
                            throw decodeFailure(receiver.failure(), frameIndex, moofIndex, offset, size, name);
                        }
                    }
                    moofIndex++;
                }
                pos = box.end();
            }
        }
    }

    private static IOException decodeFailure(DecodeFailure failure, long frameIndex, long moofIndex,
            long offset, int size, String name) {
        Throwable cause = failure.getCause();
        if (cause instanceof IOException io) {
            return io;
        }
        return new AudioDecodeException(
                "Failed to decode AAC frame #" + frameIndex + " (moof #" + moofIndex
                        + ", fileOffset=" + offset + ", size=" + size + ") in " + name + ": " + cause, cause);
    }

    private static long scaledSkipBytes(long skipMs, long bytesPerSecond) {
        if (skipMs <= 0 || bytesPerSecond <= 0) {
            return 0;
        }
        if (skipMs > Long.MAX_VALUE / bytesPerSecond) {
            return Long.MAX_VALUE;
        }
        return skipMs * bytesPerSecond / 1000;
    }

    // ------------------------------------------------------------------ duration

    private static long resolveDurationMs(FileChannel ch, long fileSize, Init init, String name) throws IOException {
        if (init.mdhdDuration > 0 && init.timescale > 0) {
            return scaleToMs(init.mdhdDuration, init.timescale);
        }

        // Fragmented MP4: mdhd duration is often 0, so sum the fragment durations from the moof boxes.
        List<Fragment> fragments = new ArrayList<>();
        long pos = 0;
        while (pos + 8 <= fileSize) {
            Box box = readBoxHeader(ch, pos, fileSize, name);
            if (box == null) {
                break;
            }
            if ("moof".equals(box.type)) {
                if (box.size > MAX_MOOF_BYTES) {
                    throw new AudioDecodeException(
                            "'moof' at " + box.offset + " is too large (" + box.size + " bytes) in " + name);
                }
                ByteBuffer moof = readAt(ch, box.offset + box.headerSize, (int) (box.size - box.headerSize));
                parseMoof(moof, box.offset, init, null, fragments);
            }
            pos = box.end();
        }
        long endTime = fragmentEnd(fragments);
        if (endTime > 0 && init.timescale > 0) {
            return scaleToMs(endTime, init.timescale);
        }
        if (init.mehdDuration > 0 && init.movieTimescale > 0) {
            return scaleToMs(init.mehdDuration, init.movieTimescale);
        }
        if (init.tkhdDuration > 0 && init.movieTimescale > 0) {
            return scaleToMs(init.tkhdDuration, init.movieTimescale);
        }
        return 0;
    }

    private static long scaleToMs(long units, int timescale) {
        if (units <= 0 || timescale <= 0) {
            return 0;
        }
        double ms = units * 1000.0 / timescale;
        if (ms >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.round(ms);
    }

    /**
     * End time (in the media timescale) of the audio fragments. tfdt gives each fragment's start; a fragment
     * whose samples carry no usable duration borrows the gap up to the next tfdt. Without tfdt, fragments
     * are chained end to end.
     */
    private static long fragmentEnd(List<Fragment> fragments) {
        long maxEnd = 0;
        long previousEnd = 0;
        for (int i = 0; i < fragments.size(); i++) {
            Fragment fragment = fragments.get(i);
            long start = fragment.hasTfdt ? fragment.tfdt : previousEnd;
            long duration = fragment.durationSum;
            if (!fragment.allDurationsKnown) {
                for (int j = i + 1; j < fragments.size(); j++) {
                    Fragment next = fragments.get(j);
                    if (next.hasTfdt) {
                        if (next.tfdt > start) {
                            duration = next.tfdt - start;
                        }
                        break;
                    }
                }
            }
            long end = duration > Long.MAX_VALUE - start ? Long.MAX_VALUE : start + duration;
            if (end > maxEnd) {
                maxEnd = end;
            }
            previousEnd = end;
        }
        return maxEnd;
    }

    // ------------------------------------------------------------------ init (moov) parsing

    private static Init readInit(FileChannel ch, long fileSize, String name) throws IOException {
        long pos = 0;
        while (pos + 8 <= fileSize) {
            Box box = readBoxHeader(ch, pos, fileSize, name);
            if (box == null) {
                break;
            }
            if ("moov".equals(box.type)) {
                if (box.size > MAX_MOOV_BYTES) {
                    throw new AudioDecodeException(
                            "'moov' at " + box.offset + " is too large (" + box.size + " bytes) in " + name);
                }
                ByteBuffer moov = readAt(ch, box.offset + box.headerSize, (int) (box.size - box.headerSize));
                return parseMoov(moov, name);
            }
            pos = box.end();
        }
        throw new AudioDecodeException("No 'moov' box found in " + name + " (not an MP4/fMP4 file?)");
    }

    private static Init parseMoov(ByteBuffer moov, String name) throws IOException {
        Init init = new Init();
        List<Trak> traks = new ArrayList<>();
        for (MemBox box : memChildren(moov, 0, moov.limit(), "moov of " + name)) {
            switch (box.type) {
                case "mvhd" -> parseMvhd(moov, box, init);
                case "mvex" -> parseMvex(moov, box, init);
                case "trak" -> traks.add(parseTrak(moov, box, name));
                default -> {
                }
            }
        }

        Trak audio = null;
        for (Trak trak : traks) {
            if ("soun".equals(trak.handler) && trak.asc != null && trak.asc.length > 0) {
                audio = trak;
                break;
            }
        }
        if (audio == null) {
            throw new AudioDecodeException(
                    "No AAC audio track ('soun' handler with mp4a/esds AudioSpecificConfig) found in 'moov' of " + name);
        }
        if (audio.trackId < 0) {
            throw new AudioDecodeException("Audio track has no track_ID in 'tkhd' of " + name);
        }

        init.audioTrackId = audio.trackId;
        init.timescale = audio.timescale;
        init.mdhdDuration = audio.mdhdDuration;
        init.tkhdDuration = audio.tkhdDuration;
        init.sampleRate = audio.sampleRate;
        init.channels = audio.channels;
        init.asc = audio.asc;

        applyAsc(audio, name);

        if (init.sampleRate <= 0) {
            throw new AudioDecodeException("Audio sample rate is unknown (mp4a and AudioSpecificConfig both lack it) in " + name);
        }
        if (init.channels <= 0) {
            throw new AudioDecodeException("Audio channel count is unknown (mp4a and AudioSpecificConfig both lack it) in " + name);
        }
        if (init.timescale <= 0) {
            init.timescale = init.sampleRate;
        }
        return init;
    }

    private static void parseMvhd(ByteBuffer buf, MemBox box, Init init) throws IOException {
        int p = box.payload();
        need(buf, p, 4, "mvhd");
        int version = u8(buf, p);
        if (version == 1) {
            need(buf, p + 4, 28, "mvhd v1");
            init.movieTimescale = (int) u32(buf, p + 20);
        } else {
            need(buf, p + 4, 16, "mvhd v0");
            init.movieTimescale = (int) u32(buf, p + 12);
        }
    }

    private static void parseMvex(ByteBuffer buf, MemBox box, Init init) throws IOException {
        for (MemBox child : memChildren(buf, box.payload(), box.end(), "mvex")) {
            switch (child.type) {
                case "mehd" -> {
                    int p = child.payload();
                    need(buf, p, 8, "mehd");
                    int version = u8(buf, p);
                    if (version == 1) {
                        need(buf, p + 4, 8, "mehd v1");
                        init.mehdDuration = buf.getLong(p + 4);
                    } else {
                        init.mehdDuration = u32(buf, p + 4);
                    }
                }
                case "trex" -> {
                    int p = child.payload();
                    need(buf, p + 4, 20, "trex");
                    Trex trex = new Trex(
                            (int) u32(buf, p + 4),
                            u32(buf, p + 12),
                            u32(buf, p + 16));
                    init.trex.put(trex.trackId, trex);
                }
                default -> {
                }
            }
        }
    }

    private static Trak parseTrak(ByteBuffer buf, MemBox box, String name) throws IOException {
        Trak trak = new Trak();
        for (MemBox child : memChildren(buf, box.payload(), box.end(), "trak")) {
            switch (child.type) {
                case "tkhd" -> {
                    int p = child.payload();
                    need(buf, p, 4, "tkhd");
                    int version = u8(buf, p);
                    if (version == 1) {
                        need(buf, p + 4, 28, "tkhd v1");
                        trak.trackId = (int) u32(buf, p + 20);
                        trak.tkhdDuration = buf.getLong(p + 28);
                    } else {
                        need(buf, p + 4, 20, "tkhd v0");
                        trak.trackId = (int) u32(buf, p + 12);
                        trak.tkhdDuration = u32(buf, p + 20);
                    }
                }
                case "mdia" -> parseMdia(buf, child, trak, name);
                default -> {
                }
            }
        }
        return trak;
    }

    private static void parseMdia(ByteBuffer buf, MemBox box, Trak trak, String name) throws IOException {
        for (MemBox child : memChildren(buf, box.payload(), box.end(), "mdia")) {
            switch (child.type) {
                case "mdhd" -> {
                    int p = child.payload();
                    need(buf, p, 4, "mdhd");
                    int version = u8(buf, p);
                    if (version == 1) {
                        need(buf, p + 4, 28, "mdhd v1");
                        trak.timescale = (int) u32(buf, p + 20);
                        trak.mdhdDuration = buf.getLong(p + 24);
                    } else {
                        need(buf, p + 4, 16, "mdhd v0");
                        trak.timescale = (int) u32(buf, p + 12);
                        trak.mdhdDuration = u32(buf, p + 16);
                    }
                }
                case "hdlr" -> {
                    int p = child.payload();
                    need(buf, p, 12, "hdlr");
                    trak.handler = fourcc(buf, p + 8);
                }
                case "minf" -> parseMinf(buf, child, trak, name);
                default -> {
                }
            }
        }
    }

    private static void parseMinf(ByteBuffer buf, MemBox box, Trak trak, String name) throws IOException {
        for (MemBox child : memChildren(buf, box.payload(), box.end(), "minf")) {
            if ("stbl".equals(child.type)) {
                for (MemBox stblChild : memChildren(buf, child.payload(), child.end(), "stbl")) {
                    if ("stsd".equals(stblChild.type)) {
                        parseStsd(buf, stblChild, trak, name);
                    }
                }
            }
        }
    }

    private static void parseStsd(ByteBuffer buf, MemBox box, Trak trak, String name) throws IOException {
        int p = box.payload();
        need(buf, p, 8, "stsd");
        for (MemBox entry : memChildren(buf, p + 8, box.end(), "stsd entries of " + name)) {
            if ("mp4a".equals(entry.type)) {
                parseMp4a(buf, entry, trak, name);
                return;
            }
        }
    }

    private static void parseMp4a(ByteBuffer buf, MemBox box, Trak trak, String name) throws IOException {
        int p = box.payload();
        need(buf, p, 28, "mp4a sample entry of " + name);
        trak.channels = u16(buf, p + 16);
        long rate = u32(buf, p + 24) >>> 16;
        if (rate > 0) {
            trak.sampleRate = (int) rate;
        }
        for (MemBox child : memChildren(buf, p + 28, box.end(), "mp4a of " + name)) {
            if ("esds".equals(child.type)) {
                trak.asc = findAsc(buf, child, name);
            } else if ("wave".equals(child.type)) {
                for (MemBox waveChild : memChildren(buf, child.payload(), child.end(), "wave of " + name)) {
                    if ("esds".equals(waveChild.type)) {
                        trak.asc = findAsc(buf, waveChild, name);
                    }
                }
            }
        }
    }

    /** Reads the AudioSpecificConfig (DecoderSpecificInfo, tag 0x05) out of an esds box. */
    private static byte[] findAsc(ByteBuffer buf, MemBox esds, String name) throws IOException {
        int start = esds.payload() + 4; // FullBox version/flags
        if (start > esds.end()) {
            throw new AudioDecodeException("esds box too small in " + name);
        }
        return findAscInDescriptors(buf, start, esds.end(), name);
    }

    private static byte[] findAscInDescriptors(ByteBuffer buf, int start, int end, String name) throws IOException {
        int p = start;
        while (p + 2 <= end) {
            int tag = u8(buf, p++);
            int length = 0;
            for (int i = 0; ; i++) {
                if (i == 4 || p >= end) {
                    throw new AudioDecodeException("Malformed esds descriptor length (tag 0x" + Integer.toHexString(tag) + ") in " + name);
                }
                int b = u8(buf, p++);
                length = (length << 7) | (b & 0x7f);
                if ((b & 0x80) == 0) {
                    break;
                }
            }
            int bodyStart = p;
            int bodyEnd = bodyStart + length;
            if (bodyEnd > end) {
                throw new AudioDecodeException("esds descriptor 0x" + Integer.toHexString(tag) + " overruns the box (length="
                        + length + ") in " + name);
            }
            switch (tag) {
                case 0x03 -> { // ES_Descriptor
                    int q = bodyStart + 2; // ES_ID
                    if (q >= bodyEnd) {
                        throw new AudioDecodeException("Truncated ES_Descriptor in esds of " + name);
                    }
                    int flags = u8(buf, q++);
                    if ((flags & 0x80) != 0) {
                        q += 2; // dependsOn_ES_ID
                    }
                    if ((flags & 0x40) != 0) {
                        if (q >= bodyEnd) {
                            throw new AudioDecodeException("Truncated ES_Descriptor URL in esds of " + name);
                        }
                        int urlLength = u8(buf, q++);
                        q += urlLength;
                    }
                    if ((flags & 0x20) != 0) {
                        q += 2; // OCR_ES_Id
                    }
                    if (q <= bodyEnd) {
                        byte[] asc = findAscInDescriptors(buf, q, bodyEnd, name);
                        if (asc != null) {
                            return asc;
                        }
                    }
                }
                case 0x04 -> { // DecoderConfigDescriptor
                    int q = bodyStart + 13; // objectType, streamType, bufferSizeDB(3), max/avg bitrate(8)
                    if (q <= bodyEnd) {
                        byte[] asc = findAscInDescriptors(buf, q, bodyEnd, name);
                        if (asc != null) {
                            return asc;
                        }
                    }
                }
                case 0x05 -> { // DecoderSpecificInfo: the AudioSpecificConfig itself
                    byte[] asc = new byte[length];
                    for (int i = 0; i < length; i++) {
                        asc[i] = buf.get(bodyStart + i);
                    }
                    return asc;
                }
                default -> {
                }
            }
            p = bodyEnd;
        }
        return null;
    }

    /** Derives the output rate/channel count from the AudioSpecificConfig, overriding the mp4a defaults. */
    private static void applyAsc(Trak trak, String name) throws IOException {
        try {
            DecoderConfig config = Decoder.create(trak.asc).getConfig();
            if (config != null && config.getOutputFrequency() != null
                    && config.getOutputFrequency().getFrequency() > 0 && config.getChannelCount() > 0) {
                trak.sampleRate = config.getOutputFrequency().getFrequency();
                trak.channels = config.getChannelCount();
                return;
            }
        } catch (Exception e) {
            // Fall through to the manual parser for metadata when JAAD rejects the config.
        }
        BitReader bits = new BitReader(trak.asc);
        int aot = bits.read(5);
        if (aot == 31) {
            aot = 32 + bits.read(6);
        }
        int rate = sampleRateForIndex(bits.read(4), bits);
        int channelConfig = bits.read(4);
        if (aot == 5 || aot == 29) {
            // Explicit SBR (or PS): the extension sampling frequency is the decoder output rate.
            int extensionRate = sampleRateForIndex(bits.read(4), bits);
            if (extensionRate > 0) {
                rate = extensionRate;
            }
            int coreAot = bits.read(5);
            if (coreAot == 31) {
                bits.read(6);
            }
        }
        if (rate > 0) {
            trak.sampleRate = rate;
        }
        int channels = switch (channelConfig) {
            case 1 -> 1;
            case 2 -> 2;
            case 3 -> 3;
            case 4 -> 4;
            case 5 -> 5;
            case 6 -> 6;
            case 7 -> 8;
            default -> 0; // 0 = channel layout lives in a ProgramConfigElement; fall back to mp4a
        };
        if (channels > 0) {
            trak.channels = channels;
        }
    }

    private static int sampleRateForIndex(int index, BitReader bits) throws IOException {
        if (index == 15) {
            return bits.read(24);
        }
        return index >= 0 && index < AAC_SAMPLE_RATES.length ? AAC_SAMPLE_RATES[index] : 0;
    }

    // ------------------------------------------------------------------ fragment (moof) parsing

    /**
     * Parses one moof box (buffer starts at the moof header). Samples for the selected audio track are
     * appended to {@code samplesOut} (if non-null); one {@link Fragment} per audio traf is appended to
     * {@code fragmentsOut} (if non-null). Non-audio trafs are walked as well so that the implicit
     * base-data-offset of a following traf stays correct.
     */
    private static void parseMoof(ByteBuffer moof, long moofOffset, Init init,
                                  List<Sample> samplesOut, List<Fragment> fragmentsOut) throws IOException {
        List<MemBox> moofChildren = memChildren(moof, 0, moof.limit(), "moof@" + moofOffset);
        long previousTrafDataEnd = -1;
        boolean firstTraf = true;

        for (MemBox traf : moofChildren) {
            if (!"traf".equals(traf.type)) {
                continue;
            }
            int trackId = -1;
            long trafBase = moofOffset;
            long trafDataCursor = moofOffset;
            long defaultDuration = 0;
            long defaultSize = 0;
            boolean tfhdSeen = false;
            boolean hasTfdt = false;
            long tfdt = 0;
            long fragmentDuration = 0;
            boolean allDurationsKnown = true;
            long sampleIndex = 0;

            for (MemBox child : memChildren(moof, traf.payload(), traf.end(), "traf@" + traf.offset)) {
                switch (child.type) {
                    case "tfhd" -> {
                        int p = child.payload();
                        need(moof, p, 8, "tfhd");
                        long flags = u32(moof, p) & 0xffffffL;
                        trackId = (int) u32(moof, p + 4);
                        p += 8;

                        boolean baseExplicit = false;
                        long explicitBase = -1;
                        if ((flags & 0x000001L) != 0) {
                            need(moof, p, 8, "tfhd base-data-offset");
                            explicitBase = moof.getLong(p);
                            baseExplicit = true;
                            p += 8;
                        }
                        if ((flags & 0x000002L) != 0) {
                            need(moof, p, 4, "tfhd sample-description-index");
                            p += 4;
                        }
                        Trex trex = init.trex.get(trackId);
                        defaultDuration = trex != null ? trex.defaultDuration : 0;
                        defaultSize = trex != null ? trex.defaultSize : 0;
                        if ((flags & 0x000008L) != 0) {
                            need(moof, p, 4, "tfhd default-sample-duration");
                            defaultDuration = u32(moof, p);
                            p += 4;
                        }
                        if ((flags & 0x000010L) != 0) {
                            need(moof, p, 4, "tfhd default-sample-size");
                            defaultSize = u32(moof, p);
                            p += 4;
                        }
                        if ((flags & 0x000020L) != 0) {
                            need(moof, p, 4, "tfhd default-sample-flags");
                            p += 4;
                        }
                        boolean defaultBaseIsMoof = (flags & 0x020000L) != 0;
                        if (baseExplicit) {
                            trafBase = explicitBase;
                        } else if (defaultBaseIsMoof || firstTraf || previousTrafDataEnd < 0) {
                            trafBase = moofOffset;
                        } else {
                            trafBase = previousTrafDataEnd;
                        }
                        trafDataCursor = trafBase;
                        tfhdSeen = true;
                    }
                    case "tfdt" -> {
                        int p = child.payload();
                        need(moof, p, 8, "tfdt");
                        int version = u8(moof, p);
                        if (version == 1) {
                            need(moof, p + 4, 8, "tfdt v1");
                            tfdt = moof.getLong(p + 4);
                        } else {
                            tfdt = u32(moof, p + 4);
                        }
                        hasTfdt = true;
                    }
                    case "trun" -> {
                        if (!tfhdSeen) {
                            throw new AudioDecodeException("'trun' before 'tfhd' in traf@" + traf.offset + " of moof@" + moofOffset);
                        }
                        int p = child.payload();
                        need(moof, p, 8, "trun");
                        long flags = u32(moof, p) & 0xffffffL;
                        p += 4;
                        long count = u32(moof, p);
                        p += 4;
                        if (count > MAX_SAMPLES_PER_TRUN) {
                            throw new AudioDecodeException("trun sample count " + count + " is unreasonable at moof@" + moofOffset);
                        }
                        boolean hasDataOffset = (flags & 0x000001L) != 0;
                        long dataOffset = 0;
                        if (hasDataOffset) {
                            need(moof, p, 4, "trun data-offset");
                            dataOffset = moof.getInt(p);
                            p += 4;
                        }
                        if ((flags & 0x000004L) != 0) {
                            need(moof, p, 4, "trun first-sample-flags");
                            p += 4;
                        }
                        boolean hasDuration = (flags & 0x000100L) != 0;
                        boolean hasSize = (flags & 0x000200L) != 0;
                        boolean hasSampleFlags = (flags & 0x000400L) != 0;
                        boolean hasCompositionOffset = (flags & 0x000800L) != 0;
                        int entrySize = (hasDuration ? 4 : 0) + (hasSize ? 4 : 0)
                                + (hasSampleFlags ? 4 : 0) + (hasCompositionOffset ? 4 : 0);
                        if (count > 0 && count * entrySize > (long) child.end() - p) {
                            throw new AudioDecodeException("trun entries exceed the box (count=" + count + ", entrySize="
                                    + entrySize + ", available=" + (child.end() - p) + ") at moof@" + moofOffset);
                        }
                        long cursor = hasDataOffset ? trafBase + dataOffset : trafDataCursor;
                        boolean audio = trackId == init.audioTrackId;
                        for (long i = 0; i < count; i++) {
                            long duration = defaultDuration;
                            long size = defaultSize;
                            if (hasDuration) {
                                duration = u32(moof, p);
                                p += 4;
                            }
                            if (hasSize) {
                                size = u32(moof, p);
                                p += 4;
                            }
                            if (hasSampleFlags) {
                                p += 4;
                            }
                            if (hasCompositionOffset) {
                                p += 4;
                            }
                            if (audio) {
                                if (size <= 0 || size > MAX_SAMPLE_BYTES) {
                                    throw new AudioDecodeException("Invalid AAC sample size " + size + " for sample "
                                            + sampleIndex + " of moof@" + moofOffset + " (track " + trackId + ")");
                                }
                                if (samplesOut != null) {
                                    samplesOut.add(new Sample(cursor, (int) size));
                                }
                            }
                            cursor += size;
                            fragmentDuration += duration;
                            if (duration <= 0) {
                                allDurationsKnown = false;
                            }
                            sampleIndex++;
                        }
                        trafDataCursor = cursor;
                    }
                    default -> {
                    }
                }
            }
            if (!tfhdSeen) {
                throw new AudioDecodeException("'traf' without 'tfhd' at moof@" + moofOffset);
            }
            if (trackId == init.audioTrackId && fragmentsOut != null) {
                fragmentsOut.add(new Fragment(hasTfdt, tfdt, fragmentDuration, allDurationsKnown));
            }
            previousTrafDataEnd = trafDataCursor;
            firstTraf = false;
        }
    }

    // ------------------------------------------------------------------ low level helpers

    private static boolean hasAdtsHeader(ByteBuffer frame) {
        if (frame.remaining() < 7) {
            return false;
        }
        int p = frame.position();
        int b0 = u8(frame, p);
        int b1 = u8(frame, p + 1);
        if (b0 != 0xff || (b1 & 0xf0) != 0xf0) {
            return false;
        }
        int frameLength = ((b1 & 0x03) << 11) | (u8(frame, p + 2) << 3) | (u8(frame, p + 3) >>> 5);
        return frameLength == frame.remaining();
    }

    /** Strips a single ADTS header (7 or 9 bytes) when the sample is one complete ADTS frame. */
    private static ByteBuffer stripAdtsHeader(ByteBuffer frame) {
        if (!hasAdtsHeader(frame)) {
            return frame;
        }
        int p = frame.position();
        boolean protectionAbsent = (u8(frame, p + 1) & 0x01) != 0;
        int headerLength = protectionAbsent ? 7 : 9;
        int remaining = frame.remaining();
        if (remaining <= headerLength) {
            return frame;
        }
        ByteBuffer slice = frame.slice(p + headerLength, remaining - headerLength);
        return slice;
    }

    private static Box readBoxHeader(FileChannel ch, long pos, long fileSize, String name) throws IOException {
        if (fileSize - pos < 8) {
            return null;
        }
        ByteBuffer header = readAt(ch, pos, 8);
        long size = u32(header, 0);
        String type = fourcc(header, 4);
        int headerSize = 8;
        if (size == 1) {
            if (fileSize - pos < 16) {
                throw new AudioDecodeException("Truncated 64-bit box header for '" + type + "' at " + pos + " in " + name);
            }
            ByteBuffer large = readAt(ch, pos + 8, 8);
            size = large.getLong(0);
            headerSize = 16;
        } else if (size == 0) {
            size = fileSize - pos;
        }
        if (size < headerSize || size > fileSize - pos) {
            throw new AudioDecodeException("Invalid size " + size + " for top-level box '" + type + "' at " + pos
                    + " (file size " + fileSize + ") in " + name);
        }
        return new Box(pos, size, headerSize, type);
    }

    private static ByteBuffer readAt(FileChannel ch, long pos, int length) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(length);
        long p = pos;
        while (buf.hasRemaining()) {
            int n = ch.read(buf, p);
            if (n < 0) {
                throw new AudioDecodeException("Unexpected end of file at " + p + " while reading " + length
                        + " bytes from offset " + pos);
            }
            p += n;
        }
        buf.flip();
        return buf;
    }

    private static List<MemBox> memChildren(ByteBuffer buf, int start, int end, String context) throws IOException {
        List<MemBox> boxes = new ArrayList<>();
        int p = start;
        while (end - p >= 8) {
            long size = u32(buf, p);
            String type = fourcc(buf, p + 4);
            int headerSize = 8;
            if (size == 1) {
                if (end - p < 16) {
                    throw new AudioDecodeException("Truncated 64-bit box header for '" + type + "' at " + p + " in " + context);
                }
                size = buf.getLong(p + 8);
                headerSize = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < headerSize || size > end - p) {
                throw new AudioDecodeException("Invalid size " + size + " for box '" + type + "' at " + p + " in " + context);
            }
            boxes.add(new MemBox(p, (int) size, headerSize, type));
            p += (int) size;
        }
        if (p != end) {
            for (int i = p; i < end; i++) {
                if (buf.get(i) != 0) {
                    throw new AudioDecodeException("Trailing " + (end - p) + " non-zero bytes after child boxes in " + context);
                }
            }
        }
        return boxes;
    }

    private static void need(ByteBuffer buf, int offset, int length, String what) throws IOException {
        if (offset < 0 || length < 0 || offset > buf.limit() - length) {
            throw new AudioDecodeException("Truncated '" + what + "' (need " + length + " bytes at " + offset
                    + ", buffer has " + buf.limit() + " bytes)");
        }
    }

    private static int u8(ByteBuffer buf, int offset) {
        return buf.get(offset) & 0xff;
    }

    private static int u16(ByteBuffer buf, int offset) {
        return buf.getShort(offset) & 0xffff;
    }

    private static long u32(ByteBuffer buf, int offset) {
        return buf.getInt(offset) & 0xffffffffL;
    }

    private static String fourcc(ByteBuffer buf, int offset) {
        char[] chars = new char[4];
        for (int i = 0; i < 4; i++) {
            chars[i] = (char) (buf.get(offset + i) & 0xff);
        }
        return new String(chars);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >>> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    private static String describe(AudioFormatInfo format) {
        return format.sampleRate() + "Hz/" + format.channels() + "ch/" + format.bitsPerSample()
                + "bit/" + (format.bigEndian() ? "BE" : "LE");
    }

    // ------------------------------------------------------------------ internal data

    private record Box(long offset, long size, int headerSize, String type) {
        long end() {
            return offset + size;
        }
    }

    private record MemBox(int offset, int size, int headerSize, String type) {
        int payload() {
            return offset + headerSize;
        }

        int end() {
            return offset + size;
        }
    }

    private static final class Sample {
        final long offset;
        final int size;

        Sample(long offset, int size) {
            this.offset = offset;
            this.size = size;
        }
    }

    private static final class Fragment {
        final boolean hasTfdt;
        final long tfdt;
        final long durationSum;
        final boolean allDurationsKnown;

        Fragment(boolean hasTfdt, long tfdt, long durationSum, boolean allDurationsKnown) {
            this.hasTfdt = hasTfdt;
            this.tfdt = tfdt;
            this.durationSum = durationSum;
            this.allDurationsKnown = allDurationsKnown;
        }
    }

    private static final class Trex {
        final int trackId;
        final long defaultDuration;
        final long defaultSize;

        Trex(int trackId, long defaultDuration, long defaultSize) {
            this.trackId = trackId;
            this.defaultDuration = defaultDuration;
            this.defaultSize = defaultSize;
        }
    }

    private static final class Trak {
        int trackId = -1;
        long tkhdDuration;
        int timescale;
        long mdhdDuration;
        String handler = "";
        int sampleRate;
        int channels;
        byte[] asc;
    }

    private static final class Init {
        int movieTimescale;
        long mehdDuration;
        int audioTrackId = -1;
        int timescale;
        long mdhdDuration;
        long tkhdDuration;
        int sampleRate;
        int channels;
        byte[] asc;
        final Map<Integer, Trex> trex = new HashMap<>();
    }

    private static final class PcmReceiver implements Receiver {
        private final PcmSink sink;
        private final AudioFormatInfo format;
        private long remainingSkip;
        private DecodeFailure failure;

        PcmReceiver(PcmSink sink, AudioFormatInfo format, long skipBytes) {
            this.sink = sink;
            this.format = format;
            this.remainingSkip = skipBytes;
        }

        @Override
        public void accept(List<float[]> channels, int sampleLength, int sampleRate) {
            if (failure != null) {
                throw failure;
            }
            try {
                if (sampleRate != format.sampleRate() || channels.size() != format.channels()) {
                    throw new AudioDecodeException("AAC decoder produced " + sampleRate + "Hz/" + channels.size()
                            + "ch but the stream metadata says " + format.sampleRate() + "Hz/" + format.channels() + "ch");
                }
                if (sampleLength <= 0) {
                    return;
                }
                int channelCount = channels.size();
                byte[] pcm = new byte[sampleLength * channelCount * 2];
                int p = 0;
                for (int i = 0; i < sampleLength; i++) {
                    for (float[] channel : channels) {
                        float value = i < channel.length ? channel[i] : 0.0f;
                        // JAAD's Receiver contract is already 16-bit PCM in float form (see
                        // net.sourceforge.jaad.SampleBuffer.accept: Math.round(s), no scaling).
                        int sample = Math.round(value);
                        if (sample > Short.MAX_VALUE) {
                            sample = Short.MAX_VALUE;
                        } else if (sample < Short.MIN_VALUE) {
                            sample = Short.MIN_VALUE;
                        }
                        pcm[p++] = (byte) sample;
                        pcm[p++] = (byte) (sample >> 8);
                    }
                }
                int drop = remainingSkip > 0 ? (int) Math.min(remainingSkip, (long) pcm.length) : 0;
                remainingSkip -= drop;
                int toWrite = pcm.length - drop;
                if (toWrite > 0) {
                    sink.write(pcm, drop, toWrite);
                }
            } catch (IOException e) {
                failure = new DecodeFailure(e);
                throw failure;
            }
        }

        DecodeFailure failure() {
            return failure;
        }
    }

    private static final class DecodeFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        DecodeFailure(Throwable cause) {
            super(cause);
        }
    }

    private static final class BitReader {
        private final byte[] data;
        private int bitPosition;

        BitReader(byte[] data) {
            this.data = data;
        }

        int read(int bits) throws IOException {
            int value = 0;
            for (int i = 0; i < bits; i++) {
                int byteIndex = bitPosition >>> 3;
                if (byteIndex >= data.length) {
                    throw new AudioDecodeException("AudioSpecificConfig " + hex(data) + " is too short (wanted " + bits
                            + " bits at bit " + (bitPosition - i) + ")");
                }
                int bit = (data[byteIndex] >>> (7 - (bitPosition & 7))) & 1;
                value = (value << 1) | bit;
                bitPosition++;
            }
            return value;
        }
    }
}
