package com.colin101.bilidisc.client.audio;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.bili.BiliPlayUrl;
import com.colin101.bilidisc.client.ClientConfig;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Chooses one DASH audio stream for a requested quality and derives the cache key from the
 * <em>actual</em> stream id, not from the requested preference. This keeps 192K/132K/64K entries
 * from overwriting each other and makes a prefetched file reusable by playback.
 */
public final class AudioSelector {

    /** Normal AAC-LC ids in the usual descending bitrate order. */
    private static final int[] AUTO_ORDER = {30280, 30232, 30216};

    private static final int[] HIGH_ORDER = {30280, 30232, 30216};

    private static final int[] MEDIUM_ORDER = {30232, 30216, 30280};

    private static final int[] LOW_ORDER = {30216, 30232, 30280};

    private AudioSelector() {
    }

    /** A selected stream plus the cache key that belongs to that exact stream. */
    public record Selection(BiliPlayUrl.AudioStream stream, String cacheKey) {
    }

    /**
     * Selects a stream for {@code quality}, falling back to any AAC-LC/AAC stream and finally to
     * the highest-bandwidth stream when the requested id is not offered.
     */
    public static Selection select(BiliPlayUrl playUrl, BiliAudio audio,
            ClientConfig.AudioQuality quality) throws IOException {
        if (playUrl == null || playUrl.isEmpty()) {
            throw new IOException("Bilibili returned no DASH audio stream");
        }
        List<BiliPlayUrl.AudioStream> usable = new ArrayList<>();
        for (BiliPlayUrl.AudioStream candidate : playUrl.audioStreams()) {
            if (candidate != null && !candidate.urls().isEmpty()) {
                usable.add(candidate);
            }
        }
        if (usable.isEmpty()) {
            throw new IOException("Bilibili returned no downloadable audio URL");
        }

        int[] order = order(quality);
        for (int id : order) {
            BiliPlayUrl.AudioStream exact = find(usable, id, true);
            if (exact != null) {
                return selection(audio, exact);
            }
        }
        for (int id : order) {
            BiliPlayUrl.AudioStream exact = find(usable, id, false);
            if (exact != null) {
                return selection(audio, exact);
            }
        }
        for (BiliPlayUrl.AudioStream candidate : usable) {
            if (candidate.isAacLc()) {
                return selection(audio, candidate);
            }
        }
        for (BiliPlayUrl.AudioStream candidate : usable) {
            if (candidate.isAac()) {
                return selection(audio, candidate);
            }
        }
        BiliPlayUrl.AudioStream best = usable.get(0);
        for (BiliPlayUrl.AudioStream candidate : usable) {
            if (candidate.bandwidth() > best.bandwidth()) {
                best = candidate;
            }
        }
        return selection(audio, best);
    }

    /**
     * Cache keys to probe before touching the network, in preference order. The legacy
     * {@code bvid-cid} key is included last so files downloaded by the first version remain usable.
     */
    public static List<String> cacheKeys(BiliAudio audio, ClientConfig.AudioQuality quality) {
        List<String> keys = new ArrayList<>();
        for (int id : order(quality)) {
            addKey(keys, cacheKey(audio, id));
        }
        addKey(keys, cacheKey(audio, 0));
        return keys;
    }

    /** Cache key for one concrete stream id; id 0 is the legacy key without a stream suffix. */
    public static String cacheKey(BiliAudio audio, int streamId) {
        if (audio == null) {
            throw new IllegalArgumentException("audio must not be null");
        }
        String base = audio.bvid() + "-" + audio.cid();
        return streamId > 0 ? base + "-" + streamId : base;
    }

    private static Selection selection(BiliAudio audio, BiliPlayUrl.AudioStream stream) {
        return new Selection(stream, cacheKey(audio, stream.id()));
    }

    private static BiliPlayUrl.AudioStream find(
            List<BiliPlayUrl.AudioStream> streams, int id, boolean aacLcOnly) {
        for (BiliPlayUrl.AudioStream stream : streams) {
            if (stream.id() == id && (!aacLcOnly || stream.isAacLc())) {
                return stream;
            }
        }
        return null;
    }

    private static int[] order(ClientConfig.AudioQuality quality) {
        if (quality == null) {
            return AUTO_ORDER;
        }
        return switch (quality) {
            case HIGH -> HIGH_ORDER;
            case MEDIUM -> MEDIUM_ORDER;
            case LOW -> LOW_ORDER;
            case AUTO -> AUTO_ORDER;
        };
    }

    private static void addKey(List<String> keys, String key) {
        if (!keys.contains(key)) {
            keys.add(key);
        }
    }
}
