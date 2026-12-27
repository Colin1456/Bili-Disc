package com.colin101.bilidisc;

import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

public final class ModDataComponents {
    private ModDataComponents() {
    }

    public static final DataComponentType<BiliAudio> BILI_AUDIO = Registry.register(
            BuiltInRegistries.DATA_COMPONENT_TYPE,
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "bili_audio"),
            new DataComponentType.Builder<BiliAudio>()
                    .persistent(BiliAudio.CODEC)
                    .networkSynchronized(BiliAudio.STREAM_CODEC)
                    .cacheEncoding()
                    .build());

    /** Forces class initialisation and therefore component registration. */
    public static void init() {
        // Intentionally empty.
    }
}
