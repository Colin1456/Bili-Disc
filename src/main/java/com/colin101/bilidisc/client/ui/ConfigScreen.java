package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.client.ClientConfig;
import com.colin101.bilidisc.client.ClientServices;
import java.io.IOException;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Client-only settings for the local cache, playback volume, audio quality and prefetching.
 *
 * <p>Nothing here is sent to the server and nothing touches the cookie store. Values are edited
 * in memory and only written when the user presses Save; closing with Esc or Cancel discards the
 * edits.</p>
 */
public class ConfigScreen extends BiliScreen {

    private static final int PANEL_W = 340;
    private static final int PANEL_H = 336;

    private final Screen parent;
    private int cacheMb;
    private int volumePercent;
    private ClientConfig.AudioQuality quality;
    private boolean prefetchEnabled;
    private boolean hudEnabled;

    private int cacheY;
    private int volumeY;
    private int qualityY;
    private int prefetchY;
    private int hudY;
    private int usedY;
    private int messageY;
    private int bottomY;

    private Button qualityButton;
    private Button prefetchButton;
    private Button hudButton;

    public ConfigScreen(Screen parent) {
        super(Component.translatable("screen.bilidisc.config"));
        this.parent = parent;
        this.cacheMb = ClientServices.CONFIG.cacheLimitMb();
        this.volumePercent = ClientServices.CONFIG.volumePercent();
        this.quality = ClientServices.CONFIG.audioQuality();
        this.prefetchEnabled = ClientServices.CONFIG.prefetchEnabled();
        this.hudEnabled = ClientServices.CONFIG.hudEnabled();
    }

    @Override
    protected int preferredPanelWidth() {
        return PANEL_W;
    }

    @Override
    protected int preferredPanelHeight() {
        return PANEL_H;
    }

    @Override
    protected void buildWidgets() {
        int left = this.contentLeft();
        int width = this.contentWidth();

        this.cacheY = this.panelTop + 28;
        this.volumeY = this.cacheY + 36;
        this.qualityY = this.volumeY + 36;
        this.prefetchY = this.qualityY + 36;
        this.hudY = this.prefetchY + 36;
        this.usedY = this.hudY + 36;
        this.messageY = this.usedY + 40;
        this.bottomY = Math.min(this.panelBottom() - 28, this.messageY + 26);

        int cacheControlY = this.cacheY + 13;
        this.addAction(Component.literal("-" + ClientConfig.CACHE_STEP_MB),
                left, cacheControlY, 52, BUTTON_HEIGHT, button -> this.bumpCache(-ClientConfig.CACHE_STEP_MB));
        this.addAction(Component.literal("+" + ClientConfig.CACHE_STEP_MB),
                left + 56, cacheControlY, 52, BUTTON_HEIGHT, button -> this.bumpCache(ClientConfig.CACHE_STEP_MB));

        int volumeControlY = this.volumeY + 13;
        this.addAction(Component.literal("-" + ClientConfig.VOLUME_STEP_PERCENT + "%"),
                left, volumeControlY, 52, BUTTON_HEIGHT, button -> this.bumpVolume(-ClientConfig.VOLUME_STEP_PERCENT));
        this.addAction(Component.literal("+" + ClientConfig.VOLUME_STEP_PERCENT + "%"),
                left + 56, volumeControlY, 52, BUTTON_HEIGHT, button -> this.bumpVolume(ClientConfig.VOLUME_STEP_PERCENT));

        this.qualityButton = this.addAction(Component.empty(),
                left, this.qualityY + 13, width, BUTTON_HEIGHT, button -> this.cycleQuality());
        this.prefetchButton = this.addAction(Component.empty(),
                left, this.prefetchY + 13, width, BUTTON_HEIGHT, button -> this.togglePrefetch());
        this.hudButton = this.addAction(Component.empty(),
                left, this.hudY + 13, width, BUTTON_HEIGHT, button -> this.toggleHud());
        this.updateQualityButton();
        this.updatePrefetchButton();
        this.updateHudButton();

        this.addAction(Component.translatable("screen.bilidisc.config_clear"),
                left, this.usedY + 16, width, BUTTON_HEIGHT, button -> this.clearCache());

        int half = (width - 4) / 2;
        this.addAction(Component.translatable("screen.bilidisc.save"),
                left, this.bottomY, half, BUTTON_HEIGHT, button -> this.save());
        this.addAction(Component.translatable("screen.bilidisc.cancel"),
                left + half + 4, this.bottomY, width - half - 4, BUTTON_HEIGHT, button -> this.onClose());
    }

    @Override
    protected void extractPanelContent(GuiGraphicsExtractor graphics) {
        int left = this.contentLeft();
        int width = this.contentWidth();

        graphics.text(this.font, Component.translatable("screen.bilidisc.config_cache", this.cacheMb),
                left, this.cacheY, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.config_volume", this.volumePercent),
                left, this.volumeY, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.config_quality_label"),
                left, this.qualityY, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.config_prefetch_label"),
                left, this.prefetchY, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.config_hud_label"),
                left, this.hudY, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.config_used",
                        formatMb(this.currentCacheBytes())),
                left, this.usedY, COLOR_DIM);
        this.drawMessage(graphics, left, this.messageY, width);
    }

    @Override
    protected Component footerHint() {
        return Component.translatable("screen.bilidisc.esc_to_back");
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private void bumpCache(int delta) {
        this.cacheMb = Math.max(ClientConfig.MIN_CACHE_MB,
                Math.min(ClientConfig.MAX_CACHE_MB, this.cacheMb + delta));
        this.setStatus(null);
        this.setError(null);
    }

    private void bumpVolume(int delta) {
        this.volumePercent = Math.max(ClientConfig.MIN_VOLUME_PERCENT,
                Math.min(ClientConfig.MAX_VOLUME_PERCENT, this.volumePercent + delta));
        this.setStatus(null);
        this.setError(null);
    }

    private void cycleQuality() {
        this.quality = this.quality.next();
        this.updateQualityButton();
        this.setStatus(null);
        this.setError(null);
    }

    private void togglePrefetch() {
        this.prefetchEnabled = !this.prefetchEnabled;
        this.updatePrefetchButton();
        this.setStatus(null);
        this.setError(null);
    }

    private void toggleHud() {
        this.hudEnabled = !this.hudEnabled;
        this.updateHudButton();
        this.setStatus(null);
        this.setError(null);
    }

    private void updateQualityButton() {
        if (this.qualityButton != null) {
            this.qualityButton.setMessage(Component.translatable(this.quality.translationKey()));
        }
    }

    private void updatePrefetchButton() {
        if (this.prefetchButton != null) {
            this.prefetchButton.setMessage(Component.translatable(this.prefetchEnabled
                    ? "screen.bilidisc.config_prefetch_on"
                    : "screen.bilidisc.config_prefetch_off"));
        }
    }

    private void updateHudButton() {
        if (this.hudButton != null) {
            this.hudButton.setMessage(Component.translatable(this.hudEnabled
                    ? "screen.bilidisc.config_hud_on"
                    : "screen.bilidisc.config_hud_off"));
        }
    }

    private void clearCache() {
        try {
            long freed = ClientServices.cache().clear();
            this.setError(null);
            this.setStatus(Component.translatable("screen.bilidisc.config_cleared", formatMb(freed)));
        } catch (RuntimeException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.config_clear_failed",
                    describeFailure(e)));
        }
    }

    private void save() {
        ClientServices.CONFIG.setCacheLimitMb(this.cacheMb);
        ClientServices.CONFIG.setVolumePercent(this.volumePercent);
        ClientServices.CONFIG.setAudioQuality(this.quality);
        ClientServices.CONFIG.setPrefetchEnabled(this.prefetchEnabled);
        ClientServices.CONFIG.setHudEnabled(this.hudEnabled);
        try {
            ClientServices.CONFIG.save();
        } catch (IOException | RuntimeException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.config_save_failed",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
            return;
        }
        ClientServices.reloadCache();
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private long currentCacheBytes() {
        try {
            return ClientServices.cache().totalBytes();
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static String formatMb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
