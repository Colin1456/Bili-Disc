package com.colin101.bilidisc.network;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.BiliDisc;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * C2S: the client has selected a page and asks the server to record it.
 *
 * <p>{@code replace == false} consumes one blank disc in the selected hand.
 * {@code replace == true} rewrites the recorded disc already in that hand without consuming
 * anything. {@code offhand} identifies the hand that opened the screen.</p>
 */
public record RecordDiscRequestPayload(BiliAudio audio, boolean offhand, boolean replace)
        implements CustomPacketPayload {
    public static final Type<RecordDiscRequestPayload> TYPE = new Type<>(
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "record_disc_request"));

    public static final StreamCodec<ByteBuf, RecordDiscRequestPayload> STREAM_CODEC = StreamCodec.composite(
            BiliAudio.STREAM_CODEC, RecordDiscRequestPayload::audio,
            ByteBufCodecs.BOOL, RecordDiscRequestPayload::offhand,
            ByteBufCodecs.BOOL, RecordDiscRequestPayload::replace,
            RecordDiscRequestPayload::new);

    /** Compatibility constructor for callers that start from a blank disc. */
    public RecordDiscRequestPayload(BiliAudio audio) {
        this(audio, false, false);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}