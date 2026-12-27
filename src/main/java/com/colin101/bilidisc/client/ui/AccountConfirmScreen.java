package com.colin101.bilidisc.client.ui;

import com.colin101.bilidisc.bili.BiliNav;
import com.colin101.bilidisc.client.ClientServices;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * Confirmation step of the cookie flow: shows who the pasted SESSDATA belongs to (name, UID and -
 * when it can be downloaded and decoded - the avatar) before anything is written to disk.
 *
 * <p>The avatar is strictly best effort: the download and the PNG decode happen on the IO pool,
 * the texture is created and registered on the render thread, and any failure simply leaves the
 * coloured placeholder in place.</p>
 */
public class AccountConfirmScreen extends BiliScreen {

    private static final int PANEL_W = 340;
    private static final int PANEL_H = 176;
    private static final int AVATAR_SIZE = 48;
    private static final AtomicInteger TEXTURE_IDS = new AtomicInteger();

    private final CookieScreen parent;
    private final BiliNav nav;
    private final String sessdata;

    private CompletableFuture<NativeImage> avatarFuture;
    private Identifier avatarTexture;
    private boolean avatarStarted;

    private int avatarX;
    private int avatarY;
    private int textX;
    private int messageY;

    public AccountConfirmScreen(CookieScreen parent, BiliNav nav, String sessdata) {
        super(Component.translatable("screen.bilidisc.account_confirm"));
        this.parent = parent;
        this.nav = nav;
        this.sessdata = sessdata;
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

        this.avatarX = left;
        this.avatarY = this.panelTop + 26;
        this.textX = left + AVATAR_SIZE + 12;
        this.messageY = this.panelTop + 84;

        int buttonY = this.panelTop + 112;
        int half = (width - 4) / 2;
        this.addAction(Component.translatable("screen.bilidisc.confirm"),
                left, buttonY, half, BUTTON_HEIGHT, button -> this.confirm());
        this.addAction(Component.translatable("screen.bilidisc.cancel"),
                left + half + 4, buttonY, width - half - 4, BUTTON_HEIGHT, button -> this.back());

        this.startAvatarLoad();
    }

    @Override
    protected void extractPanelContent(GuiGraphicsExtractor graphics) {
        this.extractAvatar(graphics);

        int maxTextWidth = this.contentLeft() + this.contentWidth() - this.textX;
        graphics.text(this.font, Component.translatable("screen.bilidisc.name",
                this.clamp(this.displayName(), maxTextWidth)), this.textX, this.panelTop + 30, COLOR_TITLE);
        graphics.text(this.font, Component.translatable("screen.bilidisc.uid",
                Long.toString(this.nav.uid())), this.textX, this.panelTop + 42, COLOR_TEXT);
        graphics.text(this.font, Component.translatable("screen.bilidisc.account_signed_in"),
                this.textX, this.panelTop + 54, COLOR_OK);

        this.drawMessage(graphics, this.contentLeft(), this.messageY, this.contentWidth());
    }

    @Override
    public void tick() {
        super.tick();
        CompletableFuture<NativeImage> future = this.avatarFuture;
        if (future == null || !future.isDone()) {
            return;
        }
        this.avatarFuture = null;

        NativeImage image;
        try {
            image = future.get();
        } catch (Exception e) {
            image = null;
        }
        if (image == null) {
            return;
        }
        try {
            DynamicTexture texture = new DynamicTexture(() -> "bilidisc-avatar", image);
            Identifier id = Identifier.fromNamespaceAndPath("bilidisc",
                    "avatar_" + TEXTURE_IDS.incrementAndGet());
            Minecraft.getInstance().getTextureManager().register(id, texture);
            this.avatarTexture = id;
        } catch (Throwable failure) {
            closeQuietly(image);
        }
    }

    @Override
    public void removed() {
        super.removed();
        if (this.avatarTexture != null) {
            try {
                Minecraft.getInstance().getTextureManager().release(this.avatarTexture);
            } catch (Throwable ignored) {
                // The texture manager is torn down with the client; nothing useful to do here.
            }
            this.avatarTexture = null;
        }
    }

    @Override
    public void onClose() {
        this.back();
    }

    private void extractAvatar(GuiGraphicsExtractor graphics) {
        int right = this.avatarX + AVATAR_SIZE;
        int bottom = this.avatarY + AVATAR_SIZE;
        if (this.avatarTexture != null) {
            graphics.blit(this.avatarTexture, this.avatarX, this.avatarY, right, bottom,
                    0.0F, 1.0F, 0.0F, 1.0F);
        } else {
            graphics.fill(this.avatarX, this.avatarY, right, bottom, 0xFF272C46);
            graphics.centeredText(this.font, Component.literal(this.initial()),
                    this.avatarX + AVATAR_SIZE / 2, this.avatarY + AVATAR_SIZE / 2 - 4, COLOR_ACCENT);
        }
        graphics.outline(this.avatarX, this.avatarY, AVATAR_SIZE, AVATAR_SIZE, COLOR_BORDER);
    }

    private void startAvatarLoad() {
        if (this.avatarStarted) {
            return;
        }
        this.avatarStarted = true;
        String faceUrl = this.nav.faceUrl();
        if (faceUrl == null || faceUrl.isBlank()) {
            return;
        }
        this.avatarFuture = CompletableFuture.supplyAsync(() -> {
            try {
                byte[] bytes = ClientServices.BILI.downloadAvatar(faceUrl);
                if (bytes == null || bytes.length == 0) {
                    return null;
                }
                return NativeImage.read(toPng(bytes));
            } catch (Throwable failure) {
                return null;
            }
        }, ClientServices.io());
    }

    private void confirm() {
        try {
            ClientServices.COOKIES.saveSessdata(this.sessdata);
        } catch (RuntimeException e) {
            this.setStatus(null);
            this.setError(Component.translatable("screen.bilidisc.error_save_failed",
                    describeFailure(e)));
            return;
        }
        if (this.minecraft == null) {
            return;
        }
        DiscInputScreen root = this.parent == null ? null : this.parent.discParent();
        this.minecraft.gui.setScreen(root != null ? root : this.parent);
    }

    private void back() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }

    private String displayName() {
        String name = this.nav.uname();
        return name == null || name.isBlank() ? Component.translatable("screen.bilidisc.account")
                .getString() : name;
    }

    private String initial() {
        String name = this.nav.uname();
        if (name == null || name.isBlank()) {
            return "?";
        }
        return name.substring(0, 1).toUpperCase();
    }

    /**
     * Bilibili returns JPEG (and occasionally WebP) avatars; {@code NativeImage.read} only
     * accepts PNG. Decode with ImageIO and re-encode as PNG on the IO worker thread.
     */
    private static byte[] toPng(byte[] bytes) throws IOException {
        try (ByteArrayInputStream input = new ByteArrayInputStream(bytes)) {
            BufferedImage image = ImageIO.read(input);
            if (image == null) {
                return bytes;
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output)) {
                return bytes;
            }
            return output.toByteArray();
        }
    }

    private static void closeQuietly(NativeImage image) {
        try {
            image.close();
        } catch (Throwable ignored) {
            // Closing a partly initialised image is not fatal.
        }
    }
}
