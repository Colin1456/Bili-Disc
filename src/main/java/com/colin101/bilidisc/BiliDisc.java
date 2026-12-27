package com.colin101.bilidisc;

import com.colin101.bilidisc.network.ModPayloads;
import com.colin101.bilidisc.network.ServerConfigPayload;
import com.colin101.bilidisc.server.ClearRecordedDiscHandler;
import com.colin101.bilidisc.server.RecordDiscHandler;
import com.colin101.bilidisc.server.ServerConfig;
import com.colin101.bilidisc.server.ServerPlaybackManager;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class BiliDisc implements ModInitializer {
    public static final String MOD_ID = "bilidisc";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        ModDataComponents.init();
        ModItems.init();
        ModCreativeTab.init();
        ModPayloads.register();
        ServerPlaybackManager.register();
        ServerPlayNetworking.registerGlobalReceiver(ModPayloads.RECORD_DISC_REQUEST, RecordDiscHandler::handle);
        ServerPlayNetworking.registerGlobalReceiver(ModPayloads.CLEAR_RECORDED_DISC, ClearRecordedDiscHandler::handle);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!ServerPlayNetworking.canSend(handler.getPlayer(), ModPayloads.SERVER_CONFIG)) {
                return;
            }
            ServerConfig config = ServerConfig.get();
            ServerPlayNetworking.send(handler.getPlayer(), new ServerConfigPayload(
                    config.playbackRangeBlocks(), config.maxDurationSeconds(),
                    config.requireOpToRecord(), config.requireOpToClear()));
        });
        LOGGER.info("bilidisc initialized");
    }
}
