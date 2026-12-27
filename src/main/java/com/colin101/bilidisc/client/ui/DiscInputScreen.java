package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.bili.BiliResource;
import com.colin101.bilidisc.bili.BiliView;
import com.colin101.bilidisc.client.ClientServices;
import com.colin101.bilidisc.network.ClearRecordedDiscPayload;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import org.lwjgl.glfw.GLFW;

/**
 * Entry point of the recording flow: type a Bilibili BV/AV number or URL, load the video info
 * on the IO pool, then continue to {@link PageSelectScreen}.
 *
 * <p>The screen keeps its own state ({@link #inputValue}, status and error text) because
 * Minecraft re-runs {@code init()} every time the screen is shown again, for example when the
 * user comes back from the cookie flow.</p>
 */
public class DiscInputScreen extends BiliScreen {

    private static final int PANEL_W = 320;
    private static final int PANEL_H = 196;

    private final InteractionHand hand;
    private final BiliAudio existing;
    private final boolean editing;

    private EditBox input;
    private Button loadButton;
    private String inputValue = "";
    private int pageHint;
    private boolean busy;
    private boolean cookieStored;
    private CompletableFuture<BiliView> pending;

    public DiscInputScreen() {
        this(InteractionHand.MAIN_HAND, null);
    }

    public DiscInputScreen(InteractionHand hand, BiliAudio existing) {
        super(Component.translatable(existing == null
                ? "screen.bilidisc.disc_input"
                : "screen.bilidisc.edit_disc"));
        this.hand = hand == null ? InteractionHand.MAIN_HAND : hand;
        this.existing = existing;
        this.editing = existing != null;
        if (existing != null) {
            this.inputValue = existing.bvid();
            this.pageHint = existing.page();
        }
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
        this.cookieStored = this.readCookieStored();

        int left = this.contentLeft();
        int width = this.contentWidth();
        int boxY = this.panelTop + 38;

        int boxWidth = Math.max(60, width - 56);
        this.input = new EditBox(this.font, left, boxY, boxWidth, BUTTON_HEIGHT,
                Component.translatable("screen.bilidisc.video"));
        this.input.setMaxLength(256);
        this.input.setHint(Component.translatable("screen.bilidisc.url_hint"));
        this.input.setValue(this.inputValue);
        this.input.setResponder(value -> this.inputValue = value);
        this.addRenderableWidget(this.input);
        this.input.setFocused(true);
        this.addAction(Component.translatable("screen.bilidisc.paste"),
                left + boxWidth + 4, boxY, width - boxWidth - 4, BUTTON_HEIGHT, button -> this.paste());

        // Clamped so the action rows stay inside the panel even on very small GUI heights.
        int loadY = Math.min(this.panelTop + 108, this.panelBottom() - 64);
        int loadWidth = Math.max(80, width - 56);
        this.loadButton = this.addAction(Component.translatable("screen.bilidisc.load"),
                left, loadY, loadWidth, BUTTON_HEIGHT, button -> this.load());
        this.addAction(Component.translatable("screen.bilidisc.settings"),
                left + loadWidth + 4, loadY, width - loadWidth - 4, BUTTON_HEIGHT,
                button -> this.openConfigScreen());

        if (this.editing) {
            int third = (width - 8) / 3;
            this.addAction(Component.translatable("screen.bilidisc.clear_disc"),
                    left, loadY + 24, third, BUTTON_HEIGHT, button -> this.clearRecorded());
            this.addAction(Component.translatable("screen.bilidisc.cookie"),
                    left + third + 4, loadY + 24, third, BUTTON_HEIGHT, button -> this.openCookieScreen());
            this.addAction(Component.translatable("screen.bilidisc.cancel"),
                    left + 2 * (third + 4), loadY + 24, width - 2 * (third + 4),
                    BUTTON_HEIGHT, button -> this.onClose());
        } else {
            int half = (width - 4) / 2;
            this.addAction(Component.translatable("screen.bilidisc.cookie"),
                    left, loadY + 24, half, BUTTON_HEIGHT, button -> this.openCookieScreen());
            this.addAction(Component.translatable("screen.bilidisc.cancel"),
                    left + half + 4, loadY + 24, width - half - 4, BUTTON_HEIGHT, button -> this.onClose());
        }

        this.applyBusyState();
    }

    @Override
    protected void extractPanelContent(GuiGraphicsExtractor graphics) {
        int left = this.contentLeft();
        int width = this.contentWidth();

        graphics.text(this.font, Component.translatable("screen.bilidisc.video"), left, this.panelTop + 26,
                COLOR_DIM);
        graphics.text(this.font, this.cookieSummary(), left, this.panelTop + 64, COLOR_DIM);
        this.drawMessage(graphics, left, this.panelTop + 80, width);
    }

    @Override
    public void tick() {
        super.tick();
        CompletableFuture<BiliView> future = this.pending;
        if (future == null || !future.isDone()) {
            return;
        }
        this.pending = null;
        this.busy = false;
        this.applyBusyState();

        BiliView view;
        try {
            view = future.get();
        } catch (ExecutionException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.error_load_failed",
                    describeFailure(e.getCause())));
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.error_load_failed",
                    Component.translatable("screen.bilidisc.error_unknown").getString()));
            return;
        } catch (CancellationException e) {
            this.setStatus(null);
            this.setError(null);
            return;
        }

        if (view.pages().isEmpty()) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.no_pages"));
            return;
        }

        this.setStatus(null);
        this.setError(null);
        int hint = this.pageHint;
        if (this.editing && this.existing != null && this.existing.bvid().equals(view.bvid())) {
            hint = this.existing.page();
        }
        this.openPageSelect(view, hint);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) && !this.busy) {
            this.load();
            return true;
        }
        return super.keyPressed(event);
    }

    /** Parses the field and starts the async metadata fetch. Public so Enter and the button share it. */
    private void load() {
        if (this.busy) {
            return;
        }
        String raw = this.input == null ? this.inputValue : this.input.getValue();
        raw = raw == null ? "" : raw.strip();
        this.inputValue = raw;

        BiliResource resource = null;
        try {
            resource = BiliResource.parse(raw);
        } catch (IllegalArgumentException e) {
            if (!looksLikeShortLink(raw)) {
                this.setStatus(null);
                this.setError(Component.translatable("screen.bilidisc.error_invalid_input"));
                return;
            }
        }

        this.pageHint = resource == null ? 0 : resource.pageHint();
        this.setError(null);
        this.setStatus(Component.translatable("screen.bilidisc.loading"));
        this.busy = true;
        this.applyBusyState();

        String identifier = raw;
        this.pending = CompletableFuture.supplyAsync(() -> {
            try {
                return ClientServices.BILI.fetchView(identifier);
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, ClientServices.io());
    }

    private void paste() {
        if (this.busy) {
            return;
        }
        String value = ClipboardSupport.read();
        if (value.isEmpty()) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.paste_empty"));
            return;
        }
        this.setError(null);
        this.setStatus(null);
        this.inputValue = value;
        if (this.input != null) {
            this.input.setValue(value);
            this.input.setFocused(true);
        }
    }

    private void clearRecorded() {
        if (this.busy || !this.editing) {
            return;
        }
        ClientPlayNetworking.send(new ClearRecordedDiscPayload(this.hand == InteractionHand.OFF_HAND));
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(null);
        }
    }

    private static boolean looksLikeShortLink(String raw) {
        return raw != null && raw.toLowerCase(Locale.ROOT).contains("b23.tv");
    }

    private void openPageSelect(BiliView view, int hint) {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(new PageSelectScreen(
                    this, view, hint, this.hand == InteractionHand.OFF_HAND, this.editing));
        }
    }

    private void openCookieScreen() {
        if (this.input != null) {
            this.inputValue = this.input.getValue();
        }
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(new CookieScreen(this));
        }
    }

    private void openConfigScreen() {
        if (this.input != null) {
            this.inputValue = this.input.getValue();
        }
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(new ConfigScreen(this));
        }
    }

    private void applyBusyState() {
        this.setActionsEnabled(!this.busy);
        if (this.input != null) {
            this.input.setEditable(!this.busy);
        }
        if (this.loadButton != null) {
            this.loadButton.setMessage(Component.translatable(
                    this.busy ? "screen.bilidisc.loading" : "screen.bilidisc.load"));
        }
    }

    private Component cookieSummary() {
        return Component.translatable(this.cookieStored
                ? "screen.bilidisc.cookie_stored"
                : "screen.bilidisc.cookie_missing");
    }

    private boolean readCookieStored() {
        try {
            String sessdata = ClientServices.COOKIES.loadSessdata();
            return sessdata != null && !sessdata.isBlank();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
