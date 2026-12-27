package com.colin101.bilidisc.server;

import com.colin101.bilidisc.BiliDisc;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Server-side policy loaded from {@code <world>/serverconfig/bilidisc-server.json}.
 *
 * <p>The file is created with defaults on first start. Changes require a server restart: the
 * config is deliberately not reloadable, so a running jukebox session can never change its
 * range, permission or duration policy halfway through.</p>
 */
public final class ServerConfig {

    public static final int DEFAULT_RANGE_BLOCKS = 64;
    public static final int MIN_RANGE_BLOCKS = 1;
    public static final int MAX_RANGE_BLOCKS = 128;
    public static final int DEFAULT_MAX_DURATION_SECONDS = 0;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "bilidisc-server.json";

    private static volatile ServerConfig current = new ServerConfig();

    private int playbackRangeBlocks = DEFAULT_RANGE_BLOCKS;
    private int maxDurationSeconds = DEFAULT_MAX_DURATION_SECONDS;
    private boolean requireOpToRecord;
    private boolean requireOpToClear;

    private ServerConfig() {
    }

    public static ServerConfig get() {
        return current;
    }

    /** Loads (or creates) the world config; called once when the server starts. */
    public static void load(MinecraftServer server) {
        ServerConfig config = new ServerConfig();
        Path file = server.getWorldPath(LevelResource.ROOT)
                .resolve("serverconfig")
                .resolve(FILE_NAME);
        try {
            if (Files.isRegularFile(file)) {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                if (parsed.isJsonObject()) {
                    config.read(parsed.getAsJsonObject());
                } else {
                    BiliDisc.LOGGER.warn("Server config {} is not a JSON object; using defaults", file);
                }
            } else {
                Files.createDirectories(file.getParent());
                Files.writeString(file, GSON.toJson(config.toJson()), StandardCharsets.UTF_8);
                BiliDisc.LOGGER.info("Created server config {}", file);
            }
        } catch (IOException | RuntimeException e) {
            BiliDisc.LOGGER.warn("Could not read server config {}; using defaults: {}", file, e.toString());
        }
        current = config;
        BiliDisc.LOGGER.info("BiliDisc server config: range={} blocks, maxDuration={}s, opRecord={}, opClear={}",
                config.playbackRangeBlocks, config.maxDurationSeconds,
                config.requireOpToRecord, config.requireOpToClear);
    }

    public static void reset() {
        current = new ServerConfig();
    }

    private void read(JsonObject json) {
        this.playbackRangeBlocks = clampInt(json, "playbackRangeBlocks", DEFAULT_RANGE_BLOCKS,
                MIN_RANGE_BLOCKS, MAX_RANGE_BLOCKS);
        this.maxDurationSeconds = clampInt(json, "maxDurationSeconds", DEFAULT_MAX_DURATION_SECONDS,
                0, 86_400);
        this.requireOpToRecord = readBoolean(json, "requireOpToRecord", false);
        this.requireOpToClear = readBoolean(json, "requireOpToClear", false);
    }

    private JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("playbackRangeBlocks", this.playbackRangeBlocks);
        json.addProperty("maxDurationSeconds", this.maxDurationSeconds);
        json.addProperty("requireOpToRecord", this.requireOpToRecord);
        json.addProperty("requireOpToClear", this.requireOpToClear);
        return json;
    }

    private static int clampInt(JsonObject json, String key, int fallback, int min, int max) {
        JsonElement element = json.get(key);
        if (element == null || !element.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return Math.max(min, Math.min(max, element.getAsInt()));
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static boolean readBoolean(JsonObject json, String key, boolean fallback) {
        JsonElement element = json.get(key);
        if (element == null || !element.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return element.getAsBoolean();
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public int playbackRangeBlocks() {
        return this.playbackRangeBlocks;
    }

    public int maxDurationSeconds() {
        return this.maxDurationSeconds;
    }

    public boolean requireOpToRecord() {
        return this.requireOpToRecord;
    }

    public boolean requireOpToClear() {
        return this.requireOpToClear;
    }
}
