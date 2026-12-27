package com.colin101.bilidisc.network;

import com.colin101.bilidisc.network.ClearRecordedDiscPayload;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;

public final class ModPayloads {
    private ModPayloads() {
    }

    /**
     * The payload records own the canonical {@code Type} instances. Aliasing them here keeps
     * the registration, the server receiver and each payload's {@link
     * net.minecraft.network.protocol.common.custom.CustomPacketPayload#type()} on the exact
     * same object instead of creating a second Type with an identical identifier.
     */
    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<RecordDiscRequestPayload>
            RECORD_DISC_REQUEST = RecordDiscRequestPayload.TYPE;
    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<ClearRecordedDiscPayload>
            CLEAR_RECORDED_DISC = ClearRecordedDiscPayload.TYPE;
    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<StartPlaybackPayload>
            START_PLAYBACK = StartPlaybackPayload.TYPE;
    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<StopPlaybackPayload>
            STOP_PLAYBACK = StopPlaybackPayload.TYPE;
    public static final net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type<ServerConfigPayload>
            SERVER_CONFIG = ServerConfigPayload.TYPE;

    public static void register() {
        PayloadTypeRegistry.serverboundPlay().register(RECORD_DISC_REQUEST, RecordDiscRequestPayload.STREAM_CODEC);
        PayloadTypeRegistry.serverboundPlay().register(CLEAR_RECORDED_DISC, ClearRecordedDiscPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(START_PLAYBACK, StartPlaybackPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(STOP_PLAYBACK, StopPlaybackPayload.STREAM_CODEC);
        PayloadTypeRegistry.clientboundPlay().register(SERVER_CONFIG, ServerConfigPayload.STREAM_CODEC);
    }
}