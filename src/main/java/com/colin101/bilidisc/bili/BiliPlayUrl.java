package com.colin101.bilidisc.bili;

import java.util.List;
import java.util.Locale;

/**
 * 播放地址信息（来自 {@code /x/player/playurl?fnval=16}），只包含 DASH 音频流。
 *
 * <p>码率选择（30280 → 30232 → 30216）由调用方决定，可用 {@link #findById(int)} 取指定 id 的流，
 * 用 {@link AudioStream#isAacLc()} / {@link AudioStream#isHeAac()} 判断编码。</p>
 */
public record BiliPlayUrl(List<AudioStream> audioStreams) {

    public BiliPlayUrl {
        audioStreams = audioStreams == null ? List.of() : List.copyOf(audioStreams);
    }

    /** 没有任何可用音频流时为 true。 */
    public boolean isEmpty() {
        return audioStreams.isEmpty();
    }

    /**
     * 按音频流 id 查找（如 30280、30232、30216）；找不到返回 null。不会自动回退，回退策略由调用方决定。
     */
    public AudioStream findById(int id) {
        for (AudioStream s : audioStreams) {
            if (s.id() == id) {
                return s;
            }
        }
        return null;
    }

    /**
     * 一个 DASH 音频流。
     *
     * @param id        音频流 id：30280（192K）、30232（132K）、30216（64K）等
     * @param bandwidth 码率（bps）
     * @param codecs    编码，如 {@code mp4a.40.2}（AAC-LC）、{@code mp4a.40.5}（HE-AAC）
     * @param mimeType  如 {@code audio/mp4}
     * @param urls      可下载地址，baseUrl 在前，base_url/backupUrl/backup_url 去重后追加；可能为空
     */
    public record AudioStream(int id, long bandwidth, String codecs, String mimeType, List<String> urls) {

        public AudioStream {
            codecs = codecs == null ? "" : codecs;
            mimeType = mimeType == null ? "" : mimeType;
            urls = urls == null ? List.of() : List.copyOf(urls);
        }

        /** 第一个（主）地址；没有地址时返回 null。 */
        public String primaryUrl() {
            return urls.isEmpty() ? null : urls.get(0);
        }

        /** 是否为 AAC-LC（{@code mp4a.40.2}）。 */
        public boolean isAacLc() {
            return "mp4a.40.2".equalsIgnoreCase(codecs);
        }

        /** 是否为 HE-AAC：{@code mp4a.40.5}（HE-AAC / SBR）或 {@code mp4a.40.29}（HE-AACv2 / PS）。 */
        public boolean isHeAac() {
            String c = codecs.toLowerCase(Locale.ROOT);
            return "mp4a.40.5".equals(c) || "mp4a.40.29".equals(c);
        }

        /** 是否为任意 AAC 编码（{@code mp4a.40.x}）。 */
        public boolean isAac() {
            return codecs.toLowerCase(Locale.ROOT).startsWith("mp4a.40.");
        }
    }
}
