package com.colin101.bilidisc;

import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;

/**
 * Dedicated creative-inventory tab for the mod's discs.
 *
 * <p>Keeping it separate avoids burying the discs at the end of the vanilla Tools &amp; Utilities
 * tab. The tab is registered during common initialisation, so it is present on both the client and
 * a dedicated server's registry.</p>
 */
public final class ModCreativeTab {
    private ModCreativeTab() {
    }

    public static final ResourceKey<CreativeModeTab> BILI_DISC_TAB_KEY = ResourceKey.create(
            Registries.CREATIVE_MODE_TAB,
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "discs"));

    public static final CreativeModeTab BILI_DISC_TAB = Registry.register(
            BuiltInRegistries.CREATIVE_MODE_TAB,
            BILI_DISC_TAB_KEY,
            FabricCreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.bilidisc"))
                    .icon(() -> new ItemStack(ModItems.BLANK_DISC))
                    .displayItems((parameters, output) -> {
                        output.accept(ModItems.BLANK_DISC);
                        output.accept(ModItems.RECORDED_DISC);
                    })
                    .build());

    /** Forces class initialisation and therefore tab registration. */
    public static void init() {
        // Intentionally empty.
    }
}
