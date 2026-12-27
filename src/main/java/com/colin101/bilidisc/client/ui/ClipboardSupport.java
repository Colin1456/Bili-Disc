package com.colin101.bilidisc.client.ui;

import net.minecraft.client.Minecraft;

/** Reads the system clipboard through the 26.2 keyboard handler without touching GLFW directly. */
public final class ClipboardSupport {
    private ClipboardSupport() {
    }

    public static String read() {
        try {
            String value = Minecraft.getInstance().keyboardHandler.getClipboard();
            return value == null ? "" : value.strip();
        } catch (RuntimeException e) {
            return "";
        }
    }
}