package com.colin101.bilidisc;

import com.colin101.bilidisc.BiliAudio;
import net.minecraft.world.InteractionHand;

/**
 * Server-safe indirection: the common item code never links against client-only classes.
 * The client entrypoint installs the real screen opener.
 */
public final class ClientHooks {
    @FunctionalInterface
    public interface DiscScreenOpener {
        void open(InteractionHand hand, BiliAudio existing);
    }

    private static volatile DiscScreenOpener opener = (hand, existing) -> {
    };

    private ClientHooks() {
    }

    public static void setDiscScreenOpener(DiscScreenOpener newOpener) {
        opener = newOpener == null ? (hand, existing) -> {
        } : newOpener;
    }

    /** Opens a fresh recording screen for the hand that used a blank disc. */
    public static void openDiscScreen() {
        openDiscScreen(InteractionHand.MAIN_HAND, null);
    }

    /** Opens the recording screen; a non-null {@code existing} switches it to edit mode. */
    public static void openDiscScreen(InteractionHand hand, BiliAudio existing) {
        opener.open(hand == null ? InteractionHand.MAIN_HAND : hand, existing);
    }
}