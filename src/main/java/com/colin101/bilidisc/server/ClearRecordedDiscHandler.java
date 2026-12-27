package com.colin101.bilidisc.server;

import com.colin101.bilidisc.ModItems;
import com.colin101.bilidisc.item.RecordedDiscItem;
import com.colin101.bilidisc.network.ClearRecordedDiscPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;

/** Turns a recorded disc in the selected hand back into a blank disc. */
public final class ClearRecordedDiscHandler {
    private ClearRecordedDiscHandler() {
    }

    public static void handle(ClearRecordedDiscPayload payload, ServerPlayNetworking.Context context) {
        ServerPlayer player = context.player();
        if (ServerConfig.get().requireOpToClear()
                && !player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
            player.sendOverlayMessage(Component.translatable("message.bilidisc.no_permission_clear"));
            return;
        }
        InteractionHand hand = payload.offhand() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        ItemStack held = player.getItemInHand(hand);
        if (!(held.getItem() instanceof RecordedDiscItem)) {
            player.sendOverlayMessage(Component.translatable("message.bilidisc.need_recorded_disc"));
            return;
        }
        player.setItemInHand(hand, new ItemStack(ModItems.BLANK_DISC));
        player.sendOverlayMessage(Component.translatable("message.bilidisc.cleared"));
    }
}