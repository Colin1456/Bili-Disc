package com.colin101.bilidisc.client;

import com.colin101.bilidisc.client.ui.ConfigScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Optional Mod Menu bridge. The class is only loaded through the {@code modmenu} entrypoint, so
 * the mod still starts normally when Mod Menu is not installed.
 */
public final class ModMenuIntegration implements ModMenuApi {

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return ConfigScreen::new;
    }
}
