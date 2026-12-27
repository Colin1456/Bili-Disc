package com.colin101.bilidisc.network;

import com.colin101.bilidisc.BiliDisc;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * C2S: clear the recorded disc in one hand and turn it back into a blank disc.
 */
public record ClearRecordedDiscPayload(boolean offhand) implements CustomPacketPayload {
    public static final Type<ClearRecordedDiscPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "clear_recorded_disc"));

    public static final StreamCodec<ByteBuf, ClearRecordedDiscPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, ClearRecordedDiscPayload::offhand,
            ClearRecordedDiscPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}