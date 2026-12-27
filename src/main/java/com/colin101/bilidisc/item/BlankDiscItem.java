package com.colin101.bilidisc.item;

import com.colin101.bilidisc.ClientHooks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

/**
 * Right-clicking air with a blank disc opens the recording screen on the client.
 * The screen sends a {@code RecordDiscRequestPayload} when a page has been selected.
 */
public class BlankDiscItem extends Item {
    public BlankDiscItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (level.isClientSide()) {
            ClientHooks.openDiscScreen(hand, null);
        }
        return InteractionResult.SUCCESS;
    }
}
