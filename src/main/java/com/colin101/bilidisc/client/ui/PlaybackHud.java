package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.client.ClientServices;
import com.colin101.bilidisc.client.audio.ClientAudioManager;
import com.colin101.bilidisc.client.audio.PlaybackPhase;
import com.colin101.bilidisc.client.audio.PlaybackStatus;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * Bottom-left playback strip: shows the title, download percentage on a first play and the
 * current playback position. Only visible while at least one local session is active.
 */
public final class PlaybackHud implements HudElement {

    private static final int MAX_ROWS = 3;
    private static final int LINE_HEIGHT = 10;
    private static final int PANEL_COLOR = 0x88000000;
    private static final int TEXT_COLOR = 0xFFF3F4FA;
    private static final int DIM_COLOR = 0xFFB8BED6;

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
        if (!ClientServices.CONFIG.hudEnabled()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || minecraft.level == null) {
            return;
        }
        List<PlaybackStatus> statuses = ClientAudioManager.statuses();
        if (statuses.isEmpty()) {
            return;
        }

        int shown = Math.min(MAX_ROWS, statuses.size());
        int width = Math.min(320, Math.max(160, graphics.guiWidth() - 16));
        int height = shown * LINE_HEIGHT + 8;
        int x = 8;
        int y = graphics.guiHeight() - 54 - height;
        graphics.fill(x - 4, y - 4, x + width + 4, y + height - 2, PANEL_COLOR);

        Font font = minecraft.font;
        int lineY = y;
        for (int i = 0; i < shown; i++) {
            PlaybackStatus status = statuses.get(i);
            String title = trim(font, safe(status.title()), width - 16);
            Component line = lineFor(status, title);
            graphics.text(font, line, x, lineY, TEXT_COLOR, true);
            lineY += LINE_HEIGHT;
        }
        if (statuses.size() > shown) {
            String more = Component.translatable("hud.bilidisc.more", statuses.size() - shown).getString();
            graphics.text(font, Component.literal(more), x, lineY, DIM_COLOR, true);
        }
    }

    private static Component lineFor(PlaybackStatus status, String title) {
        if (status.phase() == PlaybackPhase.DOWNLOADING) {
            if (status.totalBytes() > 0L) {
                int percent = (int) Math.min(100L, Math.max(0L,
                        status.downloadedBytes() * 100L / status.totalBytes()));
                return Component.translatable("hud.bilidisc.downloading", percent, title);
            }
            return Component.translatable("hud.bilidisc.downloading_bytes",
                    formatBytes(status.downloadedBytes()), title);
        }
        if (status.phase() == PlaybackPhase.STARTING) {
            return Component.translatable("hud.bilidisc.starting", title);
        }
        String elapsed = formatTime(status.elapsedMs());
        String duration = status.durationMs() > 0L ? formatTime(status.durationMs()) : "?";
        return Component.translatable("hud.bilidisc.playing", elapsed, duration, title);
    }

    private static String trim(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int budget = Math.max(0, maxWidth - font.width("..."));
        return font.plainSubstrByWidth(text, budget) + "...";
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String formatBytes(long bytes) {
        if (bytes <= 0L) {
            return "0 MB";
        }
        double mb = bytes / (1024.0d * 1024.0d);
        return String.format(Locale.ROOT, "%.1f MB", mb);
    }

    private static String formatTime(long millis) {
        long seconds = Math.max(0L, millis) / 1000L;
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long secs = seconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, secs);
    }
}
