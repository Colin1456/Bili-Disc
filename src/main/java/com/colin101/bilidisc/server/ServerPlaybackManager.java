package com.colin101.bilidisc.server;

import com.colin101.bilidisc.BiliAudio;
import com.colin101.bilidisc.ModDataComponents;
import com.colin101.bilidisc.network.ModPayloads;
import com.colin101.bilidisc.network.StartPlaybackPayload;
import com.colin101.bilidisc.network.StopPlaybackPayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.JukeboxSongPlayer;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;

/**
 * Tracks loaded jukeboxes and broadcasts playback sessions to players within 64 blocks.
 *
 * <p>The vanilla jukebox song player is used as the server-side clock: its tick counter is
 * saved by vanilla, so a chunk unload/reload resumes at the right position. The vanilla song
 * is a long silent placeholder; the real audio (Bilibili AAC) is decoded and played by the
 * client that receives the start payload.</p>
 */
public final class ServerPlaybackManager {
    private static final Set<JukeboxBlockEntity> LOADED = new HashSet<>();
    private static final Map<JukeboxBlockEntity, Session> SESSIONS = new HashMap<>();

    private ServerPlaybackManager() {
    }

    public static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(ServerConfig::load);
        ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.register((blockEntity, level) -> {
            if (blockEntity instanceof JukeboxBlockEntity jukebox) {
                LOADED.add(jukebox);
            }
        });

        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((blockEntity, level) -> {
            if (blockEntity instanceof JukeboxBlockEntity jukebox) {
                LOADED.remove(jukebox);
                // Do not stop the vanilla song player here: vanilla saves the ticks and
                // resumes on chunk reload. Only the client sessions end.
                stopSession(jukebox, level.getServer(), false, true);
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(ServerPlaybackManager::tick);

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            LOADED.clear();
            SESSIONS.clear();
            ServerConfig.reset();
        });
    }

    private static void tick(MinecraftServer server) {
        for (JukeboxBlockEntity jukebox : new ArrayList<>(LOADED)) {
            if (jukebox.isRemoved() || jukebox.getLevel() == null) {
                LOADED.remove(jukebox);
                stopSession(jukebox, server, false, true);
                continue;
            }
            tickJukebox(server, jukebox);
        }
    }

    private static void tickJukebox(MinecraftServer server, JukeboxBlockEntity jukebox) {
        ItemStack stack = jukebox.getTheItem();
        BiliAudio audio = stack.get(ModDataComponents.BILI_AUDIO);
        JukeboxSongPlayer songPlayer = jukebox.getSongPlayer();

        if (audio == null || !audio.isValid() || !songPlayer.isPlaying()) {
            stopSession(jukebox, server, false, true);
            return;
        }

        long ticks = Math.max(0L, songPlayer.getTicksSinceSongStarted());
        long offsetMs = ticks * 50L;
        Session session = SESSIONS.get(jukebox);

        // A new disc or a rewind means the old client session is no longer valid.
        if (session != null && (!session.audio.equals(audio) || ticks < session.lastTicks)) {
            stopSession(jukebox, server, false, true);
            session = null;
        }

        if (audio.durationMs() > 0L && offsetMs >= audio.durationMs()) {
            // Stop the vanilla placeholder as well, and tell every listener to stop.
            stopSession(jukebox, server, true, true);
            return;
        }

        if (session == null) {
            session = new Session(UUID.randomUUID(), audio);
            session.lastTicks = ticks;
            SESSIONS.put(jukebox, session);
        } else {
            session.lastTicks = ticks;
        }

        updateListeners(server, jukebox, session, offsetMs);
    }

    private static void updateListeners(MinecraftServer server, JukeboxBlockEntity jukebox,
                                        Session session, long offsetMs) {
        // Forget listeners that disconnected.
        Iterator<UUID> iterator = session.listeners.iterator();
        while (iterator.hasNext()) {
            if (server.getPlayerList().getPlayer(iterator.next()) == null) {
                iterator.remove();
            }
        }

        BlockPos pos = jukebox.getBlockPos();
        double centerX = pos.getX() + 0.5;
        double centerY = pos.getY() + 0.5;
        double centerZ = pos.getZ() + 0.5;
        int rangeBlocks = ServerConfig.get().playbackRangeBlocks();
        double rangeSqr = (double) rangeBlocks * (double) rangeBlocks;

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            boolean eligible = player.level() == jukebox.getLevel()
                    && player.distanceToSqr(centerX, centerY, centerZ) <= rangeSqr;

            if (eligible) {
                if (!session.listeners.contains(id)
                        && ServerPlayNetworking.canSend(player, ModPayloads.START_PLAYBACK)) {
                    ServerPlayNetworking.send(player,
                            new StartPlaybackPayload(session.id, pos, session.audio, offsetMs, rangeBlocks));
                    session.listeners.add(id);
                }
            } else if (session.listeners.remove(id)
                    && ServerPlayNetworking.canSend(player, ModPayloads.STOP_PLAYBACK)) {
                ServerPlayNetworking.send(player, new StopPlaybackPayload(session.id));
            }
        }
    }

    private static void stopSession(JukeboxBlockEntity jukebox, MinecraftServer server,
                                    boolean stopVanilla, boolean sendStop) {
        Session session = SESSIONS.remove(jukebox);
        if (sendStop && server != null && session != null) {
            for (UUID id : session.listeners) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null
                        && ServerPlayNetworking.canSend(player, ModPayloads.STOP_PLAYBACK)) {
                    ServerPlayNetworking.send(player, new StopPlaybackPayload(session.id));
                }
            }
        }
        if (stopVanilla && jukebox.getLevel() != null) {
            jukebox.getSongPlayer().stop(jukebox.getLevel(), jukebox.getBlockState());
        }
    }

    private static final class Session {
        private final UUID id;
        private final BiliAudio audio;
        private final Set<UUID> listeners = new HashSet<>();
        private long lastTicks;

        private Session(UUID id, BiliAudio audio) {
            this.id = id;
            this.audio = audio;
        }
    }
}
