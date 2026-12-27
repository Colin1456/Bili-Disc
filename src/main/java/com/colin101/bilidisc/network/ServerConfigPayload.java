package com.colin101.bilidisc.network;

import com.colin101.bilidisc.BiliDisc;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C: the server's BiliDisc policy, sent when a player joins.
 *
 * <p>The client keeps this for display/diagnostics; playback itself also receives the range in
 * {@link StartPlaybackPayload}, so a missed config packet can never desynchronise the audible
 * radius.</p>
 */
public record ServerConfigPayload(int playbackRangeBlocks, int maxDurationSeconds,
                                 boolean requireOpToRecord, boolean requireOpToClear)
        implements CustomPacketPayload {

    public static final Type<ServerConfigPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "server_config"));

    public static final StreamCodec<ByteBuf, ServerConfigPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ServerConfigPayload::playbackRangeBlocks,
            ByteBufCodecs.VAR_INT, ServerConfigPayload::maxDurationSeconds,
            ByteBufCodecs.BOOL, ServerConfigPayload::requireOpToRecord,
            ByteBufCodecs.BOOL, ServerConfigPayload::requireOpToClear,
            ServerConfigPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
