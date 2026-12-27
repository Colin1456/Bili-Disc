package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.bili.BiliApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Shared chrome for the disc recording flow.
 *
 * <p>Every screen in this package draws the same dark rounded-ish panel with a title, an accent
 * rule under it, an optional footer hint and a single place for status and error lines. Widgets
 * are created by {@link #buildWidgets()} after the layout has been measured, so subclasses can
 * place buttons relative to {@link #panelLeft}/{@link #panelTop} and never overflow the screen:
 * the panel is always clamped into {@code width - 20} by {@code height - 20}.</p>
 */
public abstract class BiliScreen extends Screen {

    protected static final int COLOR_PANEL = 0xF0131626;
    protected static final int COLOR_BORDER = 0xFF3B4066;
    protected static final int COLOR_TITLE = 0xFFF3F4FA;
    protected static final int COLOR_TEXT = 0xFFD5D8E6;
    protected static final int COLOR_DIM = 0xFF9AA0BC;
    protected static final int COLOR_ACCENT = 0xFFFF8FB0;
    protected static final int COLOR_ERROR = 0xFFFF7676;
    protected static final int COLOR_OK = 0xFF86E39B;
    protected static final int COLOR_BACKDROP = 0x7A000000;
    protected static final int COLOR_SHADOW = 0x55000000;
    protected static final int BUTTON_HEIGHT = 20;
    protected static final int PADDING = 16;

    private final List<Button> actionButtons = new ArrayList<>();
    private Component statusText;
    private Component errorText;

    protected int panelLeft;
    protected int panelTop;
    protected int panelWidth;
    protected int panelHeight;

    protected BiliScreen(Component title) {
        super(title);
    }

    /** Preferred panel width in GUI units; clamped to the screen. */
    protected abstract int preferredPanelWidth();

    /** Preferred panel height in GUI units; clamped to the screen. */
    protected abstract int preferredPanelHeight();

    /** Creates the widgets for the current layout. Called from {@link #init()} after measuring. */
    protected abstract void buildWidgets();

    /** Draws panel content (labels and free text). Called before the widgets are rendered. */
    protected abstract void extractPanelContent(GuiGraphicsExtractor graphics);

    /** Footer hint, or {@code null} for no footer. */
    protected Component footerHint() {
        return Component.translatable("screen.bilidisc.esc_to_close");
    }

    @Override
    protected void init() {
        this.clearWidgets();
        this.actionButtons.clear();
        this.panelWidth = Math.min(this.preferredPanelWidth(), Math.max(180, this.width - 20));
        this.panelHeight = Math.min(this.preferredPanelHeight(), Math.max(110, this.height - 20));
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;
        this.buildWidgets();
    }

    protected int contentLeft() {
        return this.panelLeft + PADDING;
    }

    protected int contentWidth() {
        return this.panelWidth - PADDING * 2;
    }

    protected int panelBottom() {
        return this.panelTop + this.panelHeight;
    }

    protected Button addAction(Component label, int x, int y, int width, int height, Button.OnPress onPress) {
        Button button = Button.builder(label, onPress).bounds(x, y, width, height).build();
        this.addRenderableWidget(button);
        this.actionButtons.add(button);
        return button;
    }

    protected void setActionsEnabled(boolean enabled) {
        for (Button button : this.actionButtons) {
            button.active = enabled;
        }
    }

    protected void setStatus(Component status) {
        this.statusText = status;
    }

    protected void setError(Component error) {
        this.errorText = error;
    }

    protected boolean hasStatus() {
        return this.statusText != null;
    }

    protected boolean hasError() {
        return this.errorText != null;
    }

    /**
     * Draws the red error line followed by the accent status line, word wrapped to
     * {@code maxWidth}. Returns the y coordinate below the last drawn line.
     */
    protected int drawMessage(GuiGraphicsExtractor graphics, int x, int y, int maxWidth) {
        int cursor = y;
        if (this.errorText != null) {
            graphics.textWithWordWrap(this.font, this.errorText, x, cursor, maxWidth, COLOR_ERROR);
            cursor += this.font.wordWrapHeight(this.errorText, maxWidth) + 2;
        }
        if (this.statusText != null) {
            graphics.textWithWordWrap(this.font, this.statusText, x, cursor, maxWidth, COLOR_ACCENT);
            cursor += this.font.wordWrapHeight(this.statusText, maxWidth) + 2;
        }
        return cursor;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        this.extractChrome(graphics);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isInGameUi() {
        return this.minecraft != null && this.minecraft.level != null;
    }

    private void extractChrome(GuiGraphicsExtractor graphics) {
        graphics.fill(0, 0, this.width, this.height, COLOR_BACKDROP);
        int left = this.panelLeft;
        int top = this.panelTop;
        int right = left + this.panelWidth;
        int bottom = top + this.panelHeight;
        graphics.fill(left + 4, top + 5, right + 4, bottom + 5, COLOR_SHADOW);
        graphics.fill(left, top, right, bottom, COLOR_PANEL);
        graphics.fill(left + 1, top + 1, right - 1, top + 3, COLOR_ACCENT);
        graphics.outline(left, top, this.panelWidth, this.panelHeight, COLOR_BORDER);
        graphics.centeredText(this.font, this.getTitle(), left + this.panelWidth / 2, top + 11, COLOR_TITLE);
        this.extractPanelContent(graphics);
        Component footer = this.footerHint();
        if (footer != null) {
            graphics.centeredText(this.font, footer, left + this.panelWidth / 2, bottom - 13, COLOR_DIM);
        }
    }

    /** Truncates {@code text} with a trailing ellipsis so it fits {@code maxWidth}. */
    protected String clamp(String text, int maxWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        int budget = Math.max(0, maxWidth - this.font.width("..."));
        return this.font.plainSubstrByWidth(text, budget) + "...";
    }

    /** Formats seconds as {@code m:ss} or {@code h:mm:ss}. */
    protected static String formatDuration(long totalSeconds) {
        long seconds = Math.max(0L, totalSeconds);
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long secs = seconds % 60L;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, secs);
        }
        return String.format(Locale.ROOT, "%d:%02d", minutes, secs);
    }

    /** Turns a failure from the IO thread into a single English line for the user. */
    protected static String describeFailure(Throwable throwable) {
        Throwable cause = throwable;
        if (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof BiliApiException api) {
            String message = api.apiMessage();
            if (message != null && !message.isBlank()) {
                return message;
            }
            return Component.translatable("screen.bilidisc.error_api", api.apiCode()).getString();
        }
        if (cause == null) {
            return Component.translatable("screen.bilidisc.error_unknown").getString();
        }
        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            return cause.getClass().getSimpleName();
        }
        return message;
    }
}
