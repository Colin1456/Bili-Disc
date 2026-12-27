package com.colin101.bilidisc.client;

import com.colin101.bilidisc.bili.AudioCache;
import com.colin101.bilidisc.bili.BiliApiClient;
import com.colin101.bilidisc.bili.CookieStore;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;

/**
 * Process-wide client services. The Bilibili API and cookie store are deliberately shared by
 * the screens and the playback manager so a session token entered in the cookie screen is
 * immediately used by playback.
 */
public final class ClientServices {
    public static final BiliApiClient BILI = new BiliApiClient();
    public static final CookieStore COOKIES = new CookieStore();
    public static final ClientConfig CONFIG = new ClientConfig();

    private static final AtomicInteger THREAD_ID = new AtomicInteger();
    private static final ExecutorService IO = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "bilidisc-io-" + THREAD_ID.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    });

    private static volatile AudioCache cache;

    private ClientServices() {
    }

    public static ExecutorService io() {
        return IO;
    }

    /** Loads the client config from {@code <gameDir>/config/bilidisc-client.json}. */
    public static void loadConfig() {
        try {
            File gameDirectory = Minecraft.getInstance().gameDirectory;
            CONFIG.load(new File(gameDirectory, "config/bilidisc-client.json").toPath());
        } catch (RuntimeException e) {
            // A config path or game directory that is not ready yet keeps the defaults.
        }
    }

    /** Drops the cached instance so the next access uses the current configured limit. */
    public static void reloadCache() {
        synchronized (ClientServices.class) {
            cache = null;
        }
    }

    public static AudioCache cache() {
        long limit = CONFIG.cacheLimitBytes();
        AudioCache current = cache;
        if (current != null && current.maxBytes() == limit) {
            return current;
        }
        synchronized (ClientServices.class) {
            current = cache;
            if (current == null || current.maxBytes() != limit) {
                File gameDirectory = Minecraft.getInstance().gameDirectory;
                current = new AudioCache(new File(gameDirectory, "bilidisc-cache").toPath(), limit);
                cache = current;
            }
        }
        return current;
    }

    /** Current SESSDATA, or null when the user has not stored one. */
    public static String sessdata() {
        return COOKIES.loadSessdata();
    }
}
