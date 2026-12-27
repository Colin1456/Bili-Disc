package com.colin101.bilidisc.network;

import com.colin101.bilidisc.BiliDisc;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** S2C: stop the client playback identified by {@code sessionId}. */
public record StopPlaybackPayload(UUID sessionId) implements CustomPacketPayload {
    public static final Type<StopPlaybackPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "stop_playback"));

    public static final StreamCodec<ByteBuf, StopPlaybackPayload> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, StopPlaybackPayload::sessionId,
            StopPlaybackPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
