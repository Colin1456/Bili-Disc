package com.colin101.bilidisc.item;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.ClientHooks;
import com.colin101.bilidisc.ModDataComponents;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.Level;

/**
 * A disc that carries a recorded Bilibili page. The audio itself is not stored here; only the
 * small identifier is, and the client fetches/caches the actual audio when the disc is played.
 */
public class RecordedDiscItem extends Item {
    public RecordedDiscItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide()) {
            BiliAudio audio = player.getItemInHand(hand).get(ModDataComponents.BILI_AUDIO);
            if (audio != null) {
                ClientHooks.openDiscScreen(hand, audio);
            }
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, TooltipDisplay display,
            Consumer<Component> tooltip, TooltipFlag flag) {
        BiliAudio audio = stack.get(ModDataComponents.BILI_AUDIO);
        if (audio == null) {
            tooltip.accept(Component.translatable("tooltip.bilidisc.empty_recording").withStyle(ChatFormatting.GRAY));
        } else {
            tooltip.accept(Component.literal(audio.displayTitle()).withStyle(ChatFormatting.WHITE));
            if (audio.pageTitle().isEmpty()) {
                tooltip.accept(Component.translatable("tooltip.bilidisc.page", audio.page())
                        .withStyle(ChatFormatting.GRAY));
            } else {
                tooltip.accept(Component.literal("P" + audio.page() + " · " + audio.pageTitle())
                        .withStyle(ChatFormatting.GRAY));
            }
            long seconds = Math.max(0L, audio.durationMs() / 1000L);
            tooltip.accept(Component.literal(String.format("%d:%02d", seconds / 60L, seconds % 60L))
                    .withStyle(ChatFormatting.DARK_GRAY));
            tooltip.accept(Component.translatable("tooltip.bilidisc.bvid", audio.bvid())
                    .withStyle(ChatFormatting.DARK_GRAY));
            tooltip.accept(Component.translatable("tooltip.bilidisc.edit_hint")
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
        super.appendHoverText(stack, context, display, tooltip, flag);
    }
}
