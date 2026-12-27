package com.colin101.bilidisc;

import com.colin101.bilidisc.item.BlankDiscItem;
import com.colin101.bilidisc.item.RecordedDiscItem;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.JukeboxSong;

public final class ModItems {
    private ModItems() {
    }

    public static final ResourceKey<JukeboxSong> SILENT_SONG_KEY = ResourceKey.create(
            Registries.JUKEBOX_SONG,
            Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, "silent"));

    public static final ResourceKey<Item> BLANK_DISC_KEY = key("blank_disc");
    public static final ResourceKey<Item> RECORDED_DISC_KEY = key("recorded_disc");

    public static final BlankDiscItem BLANK_DISC = Registry.register(
            BuiltInRegistries.ITEM,
            BLANK_DISC_KEY,
            new BlankDiscItem(new Item.Properties()
                    .setId(BLANK_DISC_KEY)
                    .stacksTo(16)));

    /**
     * The vanilla jukebox uses this long silent song as a clock and as the authoritative
     * "is this jukebox playing" state. The actual Bilibili audio is played by our own client
     * session, not by the vanilla sound event.
     */
    public static final RecordedDiscItem RECORDED_DISC = Registry.register(
            BuiltInRegistries.ITEM,
            RECORDED_DISC_KEY,
            new RecordedDiscItem(new Item.Properties()
                    .setId(RECORDED_DISC_KEY)
                    .stacksTo(1)
                    .jukeboxPlayable(SILENT_SONG_KEY)));

    private static ResourceKey<Item> key(String path) {
        return ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath(BiliDisc.MOD_ID, path));
    }

    /** Forces class initialisation and therefore item registration. */
    public static void init() {
        // Intentionally empty.
    }
}
