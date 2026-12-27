package com.colin101.bilidisc.client;

import com.colin101.bilidisc.BiliDisc;
import com.colin101.bilidisc.ClientHooks;
import com.colin101.bilidisc.client.audio.ClientAudioManager;
import com.colin101.bilidisc.client.ui.DiscInputScreen;
import com.colin101.bilidisc.client.ui.PlaybackHud;
import com.colin101.bilidisc.network.ServerConfigPayload;
import com.colin101.bilidisc.network.StartPlaybackPayload;
import com.colin101.bilidisc.network.StopPlaybackPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/**
 * Client entrypoint: owns the screen opener, the two playback receivers, and teardown on
 * disconnect. The common entrypoint never references this class.
 */
public final class BiliDiscClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientServices.loadConfig();
        ClientHooks.setDiscScreenOpener((hand, existing) ->
                Minecraft.getInstance().gui.setScreen(new DiscInputScreen(hand, existing)));

        ClientPlayNetworking.registerGlobalReceiver(StartPlaybackPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientAudioManager.start(payload)));
        ClientPlayNetworking.registerGlobalReceiver(StopPlaybackPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientAudioManager.stop(payload.sessionId())));
        ClientPlayNetworking.registerGlobalReceiver(ServerConfigPayload.TYPE, (payload, context) ->
                context.client().execute(() -> ClientServerSettings.apply(payload)));

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientAudioManager.stopAll();
            ClientServerSettings.reset();
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "playback_hud"),
                new PlaybackHud());
    }
}
