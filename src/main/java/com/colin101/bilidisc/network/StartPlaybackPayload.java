package com.colin101.bilidisc.network;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.BiliDisc;
import io.netty.buffer.ByteBuf;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C: a jukebox session is playing for this client. The client fetches/decodes the audio
 * itself and starts at {@code offsetMs}; the server is the source of truth for the clock.
 */
public record StartPlaybackPayload(UUID sessionId, BlockPos pos, BiliAudio audio, long offsetMs,
                                   int rangeBlocks) implements CustomPacketPayload {

    /** Default used by older callers and by tests; the server normally sends its configured range. */
    public static final int DEFAULT_RANGE_BLOCKS = 64;
    public static final Type<StartPlaybackPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "start_playback"));

    public static final StreamCodec<ByteBuf, StartPlaybackPayload> STREAM_CODEC = StreamCodec.composite(
            UUIDUtil.STREAM_CODEC, StartPlaybackPayload::sessionId,
            BlockPos.STREAM_CODEC, StartPlaybackPayload::pos,
            BiliAudio.STREAM_CODEC, StartPlaybackPayload::audio,
            ByteBufCodecs.VAR_LONG, StartPlaybackPayload::offsetMs,
            ByteBufCodecs.VAR_INT, StartPlaybackPayload::rangeBlocks,
            StartPlaybackPayload::new);

    /** Compatibility constructor for callers/tests that predate the configurable range. */
    public StartPlaybackPayload(UUID sessionId, BlockPos pos, BiliAudio audio, long offsetMs) {
        this(sessionId, pos, audio, offsetMs, DEFAULT_RANGE_BLOCKS);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
