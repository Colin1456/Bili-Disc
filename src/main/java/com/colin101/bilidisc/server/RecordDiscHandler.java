package com.colin101.bilidisc.server;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.ModDataComponents;
import com.colin101.bilidisc.ModItems;
import com.colin101.bilidisc.item.RecordedDiscItem;
import com.colin101.bilidisc.network.RecordDiscRequestPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/**
 * Turns a blank disc into a recorded disc, or rewrites an existing recorded disc in place.
 * The server validates the audio descriptor but never contacts Bilibili.
 */
public final class RecordDiscHandler {
    private RecordDiscHandler() {
    }

    public static void handle(RecordDiscRequestPayload payload, ServerPlayNetworking.Context context) {
        ServerPlayer player = context.player();
        BiliAudio audio = payload.audio();
        if (audio == null || !audio.isValid()) {
            player.sendOverlayMessage(Component.translatable("message.bilidisc.invalid_audio"));
            return;
        }
        ServerConfig config = ServerConfig.get();
        if (config.requireOpToRecord()
                && !player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            player.sendOverlayMessage(Component.translatable("message.bilidisc.no_permission_record"));
            return;
        }
        if (config.maxDurationSeconds() > 0
                && audio.durationMs() > config.maxDurationSeconds() * 1000L) {
            player.sendOverlayMessage(Component.translatable("message.bilidisc.too_long",
                    config.maxDurationSeconds()));
            return;
        }

        InteractionHand hand = payload.offhand() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        ItemStack held = player.getItemInHand(hand);
        if (payload.replace()) {
            if (!(held.getItem() instanceof RecordedDiscItem)) {
                player.sendOverlayMessage(Component.translatable("message.bilidisc.need_recorded_disc"));
                return;
            }
            ItemStack updated = new ItemStack(ModItems.RECORDED_DISC);
            updated.set(ModDataComponents.BILI_AUDIO, audio);
            player.setItemInHand(hand, updated);
            player.sendOverlayMessage(Component.translatable("message.bilidisc.updated", audio.displayTitle()));
            return;
        }

        if (!held.is(ModItems.BLANK_DISC)) {
            InteractionHand fallback = findBlankHand(player);
            if (fallback == null) {
                player.sendOverlayMessage(Component.translatable("message.bilidisc.need_blank_disc"));
                return;
            }
            hand = fallback;
            held = player.getItemInHand(hand);
        }

        ItemStack recorded = new ItemStack(ModItems.RECORDED_DISC);
        recorded.set(ModDataComponents.BILI_AUDIO, audio);

        if (held.getCount() == 1) {
            player.setItemInHand(hand, recorded);
        } else {
            held.shrink(1);
            if (!player.getInventory().add(recorded)) {
                player.drop(recorded, false);
            }
        }

        player.sendOverlayMessage(
                Component.translatable("message.bilidisc.recorded", audio.displayTitle()));
    }

    private static InteractionHand findBlankHand(ServerPlayer player) {
        if (player.getMainHandItem().is(ModItems.BLANK_DISC)) {
            return InteractionHand.MAIN_HAND;
        }
        if (player.getOffhandItem().is(ModItems.BLANK_DISC)) {
            return InteractionHand.OFF_HAND;
        }
        return null;
    }
}