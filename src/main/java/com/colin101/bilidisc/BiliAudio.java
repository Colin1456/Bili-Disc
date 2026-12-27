package com.colin101.bilidisc;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Small, self-contained description of one Bilibili video page.
 *
 * <p>The component is stored on the recorded disc, so the server never has to contact Bilibili.
 * All strings are sanitised and bounded in the compact constructor; {@link #isValid()} is the
 * server-side acceptance check for data received from a client.</p>
 */
public record BiliAudio(String bvid, long cid, int page, String pageTitle, String title, long durationMs) {
    public static final int MAX_TEXT_LENGTH = 200;
    public static final long MAX_DURATION_MS = 86_400_000L;

    public BiliAudio {
        bvid = clean(bvid, 32);
        pageTitle = clean(pageTitle, MAX_TEXT_LENGTH);
        title = clean(title, MAX_TEXT_LENGTH);
        if (page < 1) {
            page = 1;
        }
        if (durationMs < 0) {
            durationMs = 0;
        }
        if (durationMs > MAX_DURATION_MS) {
            durationMs = MAX_DURATION_MS;
        }
    }

    private static String clean(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String stripped = value.strip();
        return stripped.length() > maxLength ? stripped.substring(0, maxLength) : stripped;
    }

    public boolean isValid() {
        return bvid.matches("^BV[0-9A-Za-z]{10}$") && cid > 0 && page >= 1;
    }

    public String displayTitle() {
        return title.isEmpty() ? bvid : title;
    }

    public static final Codec<BiliAudio> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("bvid").forGetter(BiliAudio::bvid),
            Codec.LONG.fieldOf("cid").forGetter(BiliAudio::cid),
            Codec.INT.optionalFieldOf("page", 1).forGetter(BiliAudio::page),
            Codec.STRING.optionalFieldOf("page_title", "").forGetter(BiliAudio::pageTitle),
            Codec.STRING.optionalFieldOf("title", "").forGetter(BiliAudio::title),
            Codec.LONG.optionalFieldOf("duration_ms", 0L).forGetter(BiliAudio::durationMs)
    ).apply(instance, BiliAudio::new));

    public static final StreamCodec<ByteBuf, BiliAudio> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, BiliAudio::bvid,
            ByteBufCodecs.VAR_LONG, BiliAudio::cid,
            ByteBufCodecs.VAR_INT, BiliAudio::page,
            ByteBufCodecs.STRING_UTF8, BiliAudio::pageTitle,
            ByteBufCodecs.STRING_UTF8, BiliAudio::title,
            ByteBufCodecs.VAR_LONG, BiliAudio::durationMs,
            BiliAudio::new);
}
