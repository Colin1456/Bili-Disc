package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.bili.BiliView;
import com.colin101.bilidisc.client.audio.ClientAudioManager;
import com.colin101.bilidisc.network.RecordDiscRequestPayload;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;

/**
 * Page picker: shows the video title, its BVID and every page of the video, seven (or fewer on
 * small windows) per "page" of the list with Previous/Next paging.
 *
 * <p>Picking a page sends the server the blank-disc request and closes back to the game.</p>
 */
public class PageSelectScreen extends BiliScreen {

    private static final int PANEL_W = 360;
    private static final int ROW_HEIGHT = 22;
    private static final int MAX_ROWS = 7;
    private static final int NAV_HEIGHT = 20;
    private static final int CLOSE_TICKS = 12;

    private final DiscInputScreen parent;
    private final BiliView view;
    private final int pageHint;
    private final boolean offhand;
    private final boolean replace;
    private final List<Button> rowButtons = new ArrayList<>();
    private final List<Integer> rowPageNumbers = new ArrayList<>();

    private int pageIndex;
    private int perPage = MAX_ROWS;
    private int rowsY;
    private int closingTicks = -1;
    private Button prevButton;
    private Button nextButton;

    public PageSelectScreen(DiscInputScreen parent, BiliView view, int pageHint) {
        this(parent, view, pageHint, false, false);
    }

    public PageSelectScreen(DiscInputScreen parent, BiliView view, int pageHint,
            boolean offhand, boolean replace) {
        super(Component.translatable(replace
                ? "screen.bilidisc.edit_page"
                : "screen.bilidisc.choose_page"));
        this.parent = parent;
        this.view = view;
        this.pageHint = pageHint;
        this.offhand = offhand;
        this.replace = replace;
    }

    @Override
    protected int preferredPanelWidth() {
        return PANEL_W;
    }

    @Override
    protected int preferredPanelHeight() {
        return 56 + MAX_ROWS * ROW_HEIGHT + 68;
    }

    @Override
    protected void buildWidgets() {
        this.rowButtons.clear();
        this.rowPageNumbers.clear();

        int left = this.contentLeft();
        int width = this.contentWidth();
        int total = this.view.pages().size();
        this.perPage = Math.max(1, Math.min(MAX_ROWS, (this.panelHeight - 122) / ROW_HEIGHT));
        int groups = Math.max(1, (total + this.perPage - 1) / this.perPage);
        this.pageIndex = Math.max(0, Math.min(this.pageIndex, groups - 1));

        this.rowsY = this.panelTop + 54;
        int start = this.pageIndex * this.perPage;
        int end = Math.min(total, start + this.perPage);
        for (int i = start; i < end; i++) {
            BiliView.Page page = this.view.pages().get(i);
            int y = this.rowsY + (i - start) * ROW_HEIGHT;
            String label = this.pageLabel(page);
            Button button = Button.builder(Component.literal(this.clamp(label, width - 10)), b -> this.record(page))
                    .bounds(left, y, width, NAV_HEIGHT)
                    .tooltip(Tooltip.create(Component.literal(this.pageTooltip(page))))
                    .build();
            this.addRenderableWidget(button);
            this.rowButtons.add(button);
            this.rowPageNumbers.add(page.page());
        }

        int navY = this.rowsY + this.perPage * ROW_HEIGHT + 6;
        int navWidth = 64;
        this.prevButton = this.addAction(Component.translatable("screen.bilidisc.page_prev"),
                left, navY, navWidth, NAV_HEIGHT, button -> this.changePage(-1));
        this.nextButton = this.addAction(Component.translatable("screen.bilidisc.page_next"),
                left + width - navWidth, navY, navWidth, NAV_HEIGHT, button -> this.changePage(1));
        this.prevButton.visible = groups > 1;
        this.nextButton.visible = groups > 1;

        int bottomY = navY + NAV_HEIGHT + 6;
        int half = (width - 4) / 2;
        this.addAction(Component.translatable("screen.bilidisc.back"),
                left, bottomY, half, NAV_HEIGHT, button -> this.back());
        this.addAction(Component.translatable("screen.bilidisc.cancel"),
                left + half + 4, bottomY, width - half - 4, NAV_HEIGHT, button -> this.onClose());

        this.refreshNav();
    }

    @Override
    protected void extractPanelContent(GuiGraphicsExtractor graphics) {
        int left = this.contentLeft();
        int width = this.contentWidth();
        int total = this.view.pages().size();

        graphics.text(this.font, Component.literal(this.clamp(this.view.title(), width)),
                left, this.panelTop + 26, COLOR_TITLE);
        String owner = this.view.ownerName().isBlank()
                ? Component.translatable("screen.bilidisc.unknown_author").getString()
                : this.view.ownerName();
        String bvid = this.view.bvid();
        String totalText = Integer.toString(total);
        // Reserve the BVID/page part first so a very long author name is truncated instead
        // of pushing the identifiers out of the panel.
        String baseMeta = Component.translatable("screen.bilidisc.video_meta", "", bvid, totalText)
                .getString();
        int ownerBudget = Math.max(0, width - this.font.width(baseMeta));
        String ownerText = this.clamp(owner, ownerBudget);
        String meta = Component.translatable("screen.bilidisc.video_meta", ownerText, bvid, totalText)
                .getString();
        graphics.text(this.font, Component.literal(this.clamp(meta, width)),
                left, this.panelTop + 38, COLOR_DIM);

        for (int i = 0; i < this.rowButtons.size(); i++) {
            if (this.rowPageNumbers.get(i) == this.pageHint) {
                Button button = this.rowButtons.get(i);
                graphics.outline(button.getX() - 1, button.getY() - 1,
                        button.getWidth() + 2, button.getHeight() + 2, COLOR_ACCENT);
            }
        }

        int groups = Math.max(1, (total + this.perPage - 1) / this.perPage);
        if (groups > 1) {
            int navY = this.rowsY + this.perPage * ROW_HEIGHT + 6;
            int first = this.pageIndex * this.perPage + 1;
            int last = Math.min(total, (this.pageIndex + 1) * this.perPage);
            String label = Component.translatable("screen.bilidisc.page_range",
                    Integer.toString(first), Integer.toString(last), Integer.toString(total)).getString();
            graphics.centeredText(this.font, Component.literal(label),
                    left + width / 2, navY + 6, COLOR_DIM);
        }

        if (this.hasStatus()) {
            graphics.centeredText(this.font, Component.translatable("screen.bilidisc.recording"),
                    left + width / 2, this.panelBottom() - 13, COLOR_ACCENT);
        }
    }

    @Override
    protected Component footerHint() {
        return this.hasStatus() ? null : Component.translatable("screen.bilidisc.esc_to_back");
    }

    @Override
    public void tick() {
        super.tick();
        if (this.closingTicks > 0) {
            this.closingTicks--;
            if (this.closingTicks == 0 && this.minecraft != null) {
                this.closingTicks = -1;
                this.minecraft.gui.setScreen(null);
            }
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (this.closingTicks > 0) {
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

    private void changePage(int delta) {
        int total = this.view.pages().size();
        int groups = Math.max(1, (total + this.perPage - 1) / this.perPage);
        int next = this.pageIndex + delta;
        if (next < 0 || next >= groups) {
            return;
        }
        this.pageIndex = next;
        this.init();
    }

    private void refreshNav() {
        int total = this.view.pages().size();
        int groups = Math.max(1, (total + this.perPage - 1) / this.perPage);
        boolean busy = this.closingTicks >= 0;
        if (this.prevButton != null) {
            this.prevButton.active = !busy && this.pageIndex > 0;
        }
        if (this.nextButton != null) {
            this.nextButton.active = !busy && this.pageIndex < groups - 1;
        }
    }

    private void record(BiliView.Page page) {
        if (this.closingTicks >= 0) {
            return;
        }
        BiliAudio audio = new BiliAudio(
                this.view.bvid(),
                page.cid(),
                page.page(),
                page.part(),
                this.view.title(),
                page.durationSeconds() * 1000L);
        ClientPlayNetworking.send(new RecordDiscRequestPayload(audio, this.offhand, this.replace));
        ClientAudioManager.prefetch(audio);
        this.setError(null);
        this.setStatus(Component.translatable(this.replace
                ? "screen.bilidisc.updating"
                : "screen.bilidisc.recording"));
        this.closingTicks = CLOSE_TICKS;
        this.setActionsEnabled(false);
        for (Button button : this.rowButtons) {
            button.active = false;
        }
    }

    private String pageLabel(BiliView.Page page) {
        String part = page.part() == null ? "" : page.part().strip();
        String duration = formatDuration(page.durationSeconds());
        if (part.isEmpty()) {
            return Component.translatable("screen.bilidisc.page_button_short",
                    Integer.toString(page.page()), duration).getString();
        }
        return Component.translatable("screen.bilidisc.page_button",
                Integer.toString(page.page()), part, duration).getString();
    }

    private String pageTooltip(BiliView.Page page) {
        String part = page.part() == null ? "" : page.part().strip();
        String duration = formatDuration(page.durationSeconds());
        String head = Component.translatable("screen.bilidisc.page_tooltip",
                Integer.toString(page.page()), duration).getString();
        return part.isEmpty() ? head : head + " - " + part;
    }
}
