package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.bili.BiliNav;
import com.colin101.bilidisc.bili.CookieStore;
import com.colin101.bilidisc.client.ClientServices;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Cookie entry: paste SESSDATA, validate it against the account endpoint, then hand over to
 * {@link AccountConfirmScreen}, which is the only place that writes the value to disk.
 */
public class CookieScreen extends BiliScreen {

    private static final int PANEL_W = 340;
    private static final int PANEL_H = 238;

    private final DiscInputScreen parent;

    private EditBox field;
    private String value = "";
    private String pendingValue = "";
    private boolean busy;
    private CompletableFuture<BiliNav> pending;

    private int helpY;
    private int labelY;
    private int boxY;
    private int pathY;
    private int messageY;

    public CookieScreen(DiscInputScreen parent) {
        super(Component.translatable("screen.bilidisc.cookie"));
        this.parent = parent;
        this.value = this.readStoredValue();
    }

    @Override
    protected int preferredPanelWidth() {
        return PANEL_W;
    }

    @Override
    protected int preferredPanelHeight() {
        return PANEL_H;
    }

    /** The screen that opened this one; the cookie flow returns there when it is done. */
    public DiscInputScreen discParent() {
        return this.parent;
    }

    @Override
    protected void buildWidgets() {
        int left = this.contentLeft();
        int width = this.contentWidth();

        this.helpY = this.panelTop + 24;
        int helpHeight = this.font.wordWrapHeight(
                Component.translatable("screen.bilidisc.cookie_help"), width);
        this.labelY = this.helpY + helpHeight + 6;
        this.boxY = this.labelY + 11;
        this.pathY = this.boxY + 24;
        this.messageY = this.pathY + 14;
        // Clamped so the two action rows stay inside the panel even on very small GUI heights.
        int validateY = Math.min(this.messageY + 36, this.panelBottom() - 64);

        this.field = new EditBox(this.font, left, this.boxY, width, BUTTON_HEIGHT,
                Component.translatable("screen.bilidisc.cookie_field"));
        this.field.setMaxLength(512);
        this.field.setValue(this.value);
        this.field.setResponder(value -> this.value = value);
        this.addRenderableWidget(this.field);
        this.field.setFocused(true);

        int validateWidth = width - 56;
        this.addAction(Component.translatable("screen.bilidisc.cookie_validate"),
                left, validateY, validateWidth, BUTTON_HEIGHT, button -> this.validate());
        this.addAction(Component.translatable("screen.bilidisc.paste"),
                left + validateWidth + 4, validateY, 52, BUTTON_HEIGHT, button -> this.paste());

        int half = (width - 4) / 2;
        int bottomY = validateY + 24;
        this.addAction(Component.translatable("screen.bilidisc.clear"),
                left, bottomY, half, BUTTON_HEIGHT, button -> this.clear());
        this.addAction(Component.translatable("screen.bilidisc.back"),
                left + half + 4, bottomY, width - half - 4, BUTTON_HEIGHT, button -> this.back());

        this.applyBusyState();
    }

    @Override
    protected void extractPanelContent(GuiGraphicsExtractor graphics) {
        int left = this.contentLeft();
        int width = this.contentWidth();

        graphics.textWithWordWrap(this.font, Component.translatable("screen.bilidisc.cookie_help"),
                left, this.helpY, width, COLOR_DIM);
        graphics.text(this.font, Component.translatable("screen.bilidisc.cookie_field"),
                left, this.labelY, COLOR_DIM);
        graphics.text(this.font, Component.literal(this.clamp(this.describeFile(), width)),
                left, this.pathY, COLOR_DIM);
        this.drawMessage(graphics, left, this.messageY, width);
    }

    @Override
    public void tick() {
        super.tick();
        CompletableFuture<BiliNav> future = this.pending;
        if (future == null || !future.isDone()) {
            return;
        }
        this.pending = null;
        this.busy = false;
        this.applyBusyState();

        BiliNav nav;
        try {
            nav = future.get();
        } catch (ExecutionException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.cookie_error",
                    describeFailure(e.getCause())));
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.cookie_error",
                    Component.translatable("screen.bilidisc.error_unknown").getString()));
            return;
        } catch (CancellationException e) {
            this.setStatus(null);
            return;
        }

        if (nav.isLoggedIn()) {
            this.setStatus(null);
            this.setError(null);
            if (this.minecraft != null) {
                this.minecraft.gui.setScreen(new AccountConfirmScreen(this, nav, this.pendingValue));
            }
            return;
        }
        this.setStatus(null);
        this.setError(Component.translatable("screen.bilidisc.cookie_invalid"));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) && !this.busy) {
            this.validate();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        this.back();
    }

    private void back() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private void validate() {
        if (this.busy) {
            return;
        }
        String candidate = this.field == null ? this.value : this.field.getValue();
        candidate = candidate == null ? "" : candidate.strip();
        candidate = CookieStore.extractSessdata(candidate);
        this.value = candidate == null ? "" : candidate;
        if (candidate == null || candidate.isEmpty()) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.cookie_empty"));
            return;
        }

        this.setError(null);
        this.setStatus(Component.translatable("screen.bilidisc.validating"));
        this.busy = true;
        this.applyBusyState();
        this.pendingValue = candidate;

        String sessdata = candidate;
        this.pending = CompletableFuture.supplyAsync(() -> {
            try {
                return ClientServices.BILI.fetchNav(sessdata);
            } catch (Exception e) {
                throw new CompletionException(e);
            }
        }, ClientServices.io());
    }

    private void paste() {
        if (this.busy) {
            return;
        }
        String extracted = CookieStore.extractSessdata(ClipboardSupport.read());
        if (extracted == null || extracted.isEmpty()) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.paste_empty"));
            return;
        }
        this.value = extracted;
        if (this.field != null) {
            this.field.setValue(extracted);
            this.field.setFocused(true);
        }
        this.setError(null);
        this.setStatus(null);
    }

    private void clear() {
        if (this.busy) {
            return;
        }
        try {
            ClientServices.COOKIES.clear();
        } catch (RuntimeException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.cookie_error", describeFailure(e)));
            return;
        }
        this.value = "";
        if (this.field != null) {
            this.field.setValue("");
        }
        this.setError(null);
        this.setStatus(Component.translatable("screen.bilidisc.cookie_cleared"));
    }

    private void applyBusyState() {
        this.setActionsEnabled(!this.busy);
        if (this.field != null) {
            this.field.setEditable(!this.busy);
        }
    }

    private String describeFile() {
        try {
            Path path = ClientServices.COOKIES.file();
            return Component.translatable("screen.bilidisc.cookie_file", path == null ? "?" : path.toString())
                    .getString();
        } catch (RuntimeException e) {
            return Component.translatable("screen.bilidisc.cookie_file", "?").getString();
        }
    }

    private String readStoredValue() {
        try {
            String sessdata = ClientServices.COOKIES.loadSessdata();
            return sessdata == null ? "" : sessdata;
        } catch (RuntimeException e) {
            return "";
        }
    }
}
