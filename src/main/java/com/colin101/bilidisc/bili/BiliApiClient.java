package com.colin101.bilidisc.bili;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * B站纯 HTTP 客户端：视频信息、音频播放地址、登录状态、音频下载、头像下载。
 *
 * <p>只用 {@link HttpClient} + Gson，不依赖 Minecraft/Fabric。</p>
 *
 * <h2>安全约定</h2>
 * <ul>
 *   <li>SESSDATA 只以 {@code Cookie: SESSDATA=...} 的形式发送给 {@code https://api.bilibili.com}；
 *       下载音频/头像的请求（含重定向后的每一跳）一律不带 Cookie。</li>
 *   <li>本类不打印任何日志；异常消息里只出现主机名/路径/HTTP 状态，绝不出现 Cookie 或带签名的完整 URL。</li>
 *   <li>不设置 {@link java.net.CookieHandler}，HttpClient 不会自动保存或回放 Cookie。</li>
 * </ul>
 *
 * <h2>错误模型</h2>
 * <ul>
 *   <li>网络/HTTP 非 2xx/JSON 解析失败 → {@link IOException}（JSON 解析失败保留 cause，不吞掉）。</li>
 *   <li>HTTP 200 但 JSON {@code code != 0} → {@link BiliApiException}（带 apiCode 与 message）。</li>
 *   <li>输入参数非法 → {@link IllegalArgumentException}。</li>
 * </ul>
 */
public final class BiliApiClient {

    /** 桌面浏览器 UA。 */
    public static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/131.0.0.0 Safari/537.36";

    private static final String API_ORIGIN = "https://api.bilibili.com";
    private static final String API_HOST = "api.bilibili.com";
    private static final String REFERER = "https://www.bilibili.com/";
    private static final String SHORT_LINK_HOST = "b23.tv";
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_AVATAR_BYTES = 1024 * 1024;
    private static final int MAX_API_BODY_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SESSDATA_LENGTH = 4096;

    private static final long DEFAULT_TIMEOUT_SECONDS = 15L;

    /** 下载时检测“读不到新数据”的守护线程（守护线程，不阻止 JVM 退出）。 */
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "bili-disc-http-watchdog");
        t.setDaemon(true);
        return t;
    });

    private final HttpClient http;
    private final Gson gson = new Gson();
    private final Duration timeout;

    /** 默认 15 秒超时。 */
    public BiliApiClient() {
        this(DEFAULT_TIMEOUT_SECONDS);
    }

    /**
     * @param timeoutSeconds 连接超时、请求超时、下载时“无新数据”的超时（秒），必须大于 0
     */
    public BiliApiClient(long timeoutSeconds) {
        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("timeoutSeconds 必须大于 0");
        }
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        this.http = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER) // 重定向自己处理：下载/头像的每一跳都不带 Cookie
                .build();
    }

    // ------------------------------------------------------------------ view

    /**
     * 获取视频信息。{@code identifier} 可以是 BV 号、av 号、完整 B站视频 URL，或 {@code b23.tv} 短链。
     * 短链会先被解析为最终的 B站视频 URL，再交给 {@link BiliResource} 解析。
     *
     * @throws IllegalArgumentException identifier 不是合法视频标识
     */
    public BiliView fetchView(String identifier) throws IOException, InterruptedException, BiliApiException {
        BiliResource resource = BiliResource.parse(this.resolveShortLink(identifier));
        String query;
        if (resource.kind() == BiliResource.Kind.BV) {
            query = "bvid=" + encode(resource.id());
        } else {
            query = "aid=" + encode(resource.id());
        }
        JsonObject root = getApiJson("/x/web-interface/view?" + query, null);
        JsonObject data = requireData(root, "view");

        String bvid = stringOr(data, "bvid", resource.kind() == BiliResource.Kind.BV ? resource.id() : "");
        String title = stringOr(data, "title", "");
        String ownerName = "";
        JsonElement ownerEl = data.get("owner");
        if (ownerEl != null && ownerEl.isJsonObject()) {
            ownerName = stringOr(ownerEl.getAsJsonObject(), "name", "");
        }

        List<BiliView.Page> pages = new ArrayList<>();
        JsonElement pagesEl = data.get("pages");
        if (pagesEl != null && pagesEl.isJsonArray()) {
            for (JsonElement pe : pagesEl.getAsJsonArray()) {
                if (pe == null || !pe.isJsonObject()) {
                    continue;
                }
                JsonObject po = pe.getAsJsonObject();
                pages.add(new BiliView.Page(
                        longOr(po, "cid", 0L),
                        intOr(po, "page", pages.size() + 1),
                        stringOr(po, "part", ""),
                        longOr(po, "duration", 0L)));
            }
        }
        if (pages.isEmpty()) {
            long cid = longOr(data, "cid", 0L);
            if (cid > 0) {
                pages = new ArrayList<>();
                pages.add(new BiliView.Page(cid, 1, title, longOr(data, "duration", 0L)));
            }
        }
        return new BiliView(bvid, title, ownerName, pages);
    }

    /**
     * 把 {@code b23.tv} 短链解析成最终的 B站视频 URL。
     *
     * <p>只对手动识别的 {@code b23.tv} / {@code *.b23.tv} 主机生效；任意普通 BV/AV 号或
     * {@code bilibili.com} URL 原样返回。重定向自己处理，最多 5 跳，每一跳都只允许
     * {@code b23.tv} 或 {@code bilibili.com}，避免把请求带到任意主机；整个解析过程不带 Cookie。</p>
     */
    private String resolveShortLink(String identifier) throws IOException, InterruptedException {
        if (identifier == null) {
            return null;
        }
        String raw = identifier.strip();
        URI uri = shortLinkUri(raw);
        if (uri == null) {
            return raw;
        }
        for (int redirects = 0; ; redirects++) {
            HttpRequest request = baseRequest(uri)
                    .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                    .build();
            HttpResponse<Void> response;
            try {
                response = this.http.send(request, HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                throw new IOException("解析 b23 短链失败 (" + uri.getHost() + "): " + e.getMessage(), e);
            }
            int status = response.statusCode();
            if (isRedirect(status)) {
                if (redirects >= MAX_REDIRECTS) {
                    throw new IOException("b23 短链重定向次数过多");
                }
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new IOException("b23 短链重定向缺少 Location");
                }
                URI next = resolveRedirect(uri, location);
                if (!isShortLinkHost(next) && !isBilibiliHost(next)) {
                    throw new IOException("b23 短链跳转到了不支持的地址 (" + next.getHost() + ")");
                }
                uri = next;
                continue;
            }
            if (status < 200 || status >= 300) {
                throw new IOException("b23 短链返回 HTTP " + status);
            }
            if (!isBilibiliHost(uri)) {
                throw new IOException("b23 短链没有跳转到 B站");
            }
            return uri.toString();
        }
    }

    private static URI shortLinkUri(String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        String candidate = raw;
        if (candidate.startsWith("//")) {
            candidate = "https:" + candidate;
        }
        if (!candidate.contains("://")) {
            String lower = candidate.toLowerCase(Locale.ROOT);
            if (lower.startsWith("b23.tv/") || lower.startsWith("www.b23.tv/")) {
                candidate = "https://" + candidate;
            } else {
                return null;
            }
        }
        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException e) {
            return null;
        }
        if (!isShortLinkHost(uri)) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return null;
        }
        return uri;
    }

    private static boolean isShortLinkHost(URI uri) {
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals(SHORT_LINK_HOST) || lower.endsWith("." + SHORT_LINK_HOST);
    }

    private static boolean isBilibiliHost(URI uri) {
        String host = uri.getHost();
        if (host == null) {
            return false;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("bilibili.com") || lower.endsWith(".bilibili.com");
    }

    // ------------------------------------------------------------------ playurl

    /**
     * 获取音频流列表（DASH，{@code fnval=16}）。
     *
     * <p>只读取 {@code data.dash.audio}，不解析视频流。{@code code == 0} 但响应里没有 dash/audio 时返回空列表
     * （调用方显示“无可用音频流”）；{@code data} 缺失视为响应异常（IOException）。</p>
     *
     * @param bvid     BV 号（也接受含 BV 号的完整视频 URL）
     * @param cid      分P 的 cid
     * @param sessdata 可空的 SESSDATA；非空时仅作为 Cookie 发给 api.bilibili.com
     */
    public BiliPlayUrl fetchPlayUrl(String bvid, long cid, String sessdata)
            throws IOException, InterruptedException, BiliApiException {
        BiliResource resource = BiliResource.parse(bvid);
        if (resource.kind() != BiliResource.Kind.BV) {
            throw new IllegalArgumentException("fetchPlayUrl 需要 BV 号（或含 BV 号的视频链接）");
        }
        if (cid <= 0) {
            throw new IllegalArgumentException("cid 必须大于 0");
        }
        String query = "bvid=" + encode(resource.id())
                + "&cid=" + cid
                + "&fnval=16&fnver=0&fourk=1";
        JsonObject root = getApiJson("/x/player/playurl?" + query, sessdata);
        JsonObject data = requireData(root, "playurl");

        List<BiliPlayUrl.AudioStream> streams = new ArrayList<>();
        JsonElement dashEl = data.get("dash");
        if (dashEl != null && dashEl.isJsonObject()) {
            JsonElement audioEl = dashEl.getAsJsonObject().get("audio");
            if (audioEl != null && audioEl.isJsonArray()) {
                for (JsonElement ae : audioEl.getAsJsonArray()) {
                    if (ae == null || !ae.isJsonObject()) {
                        continue;
                    }
                    streams.add(parseAudioStream(ae.getAsJsonObject()));
                }
            }
        }
        return new BiliPlayUrl(streams);
    }

    private static BiliPlayUrl.AudioStream parseAudioStream(JsonObject o) {
        int id = intOr(o, "id", 0);
        long bandwidth = longOr(o, "bandwidth", 0L);
        String codecs = stringOr(o, "codecs", "");
        String mimeType = stringOr(o, "mimeType", "");
        if (mimeType.isEmpty()) {
            mimeType = stringOr(o, "mime_type", "");
        }

        // baseUrl 在前；base_url 是同一地址的旧字段名，去重后不会重复。
        Set<String> urls = new LinkedHashSet<>();
        addUrl(urls, stringOr(o, "baseUrl", ""));
        addUrl(urls, stringOr(o, "base_url", ""));
        addUrlArray(urls, o.get("backupUrl"));
        addUrlArray(urls, o.get("backup_url"));

        return new BiliPlayUrl.AudioStream(id, bandwidth, codecs, mimeType, new ArrayList<>(urls));
    }

    private static void addUrlArray(Set<String> urls, JsonElement arrayEl) {
        if (arrayEl == null || !arrayEl.isJsonArray()) {
            return;
        }
        for (JsonElement e : arrayEl.getAsJsonArray()) {
            if (e != null && e.isJsonPrimitive()) {
                addUrl(urls, e.getAsString());
            }
        }
    }

    private static void addUrl(Set<String> urls, String url) {
        if (url == null) {
            return;
        }
        String trimmed = url.trim();
        if (!trimmed.isEmpty()) {
            urls.add(trimmed);
        }
    }

    // ------------------------------------------------------------------ nav

    /**
     * 查询登录状态。
     *
     * <p>{@code sessdata} 为空直接返回 {@link BiliNav#loggedOut()}（不发请求）。
     * Cookie 无效/过期时 B站返回 code=-101，这里返回 {@code loggedIn=false} 而不是抛异常，
     * 方便 UI 区分“Cookie 无效或未登录”（正常返回，loggedIn=false）与“网络错误”（IOException）、
     * “其它 API 错误”（BiliApiException）。</p>
     */
    public BiliNav fetchNav(String sessdata) throws IOException, InterruptedException, BiliApiException {
        String cookie = normalizeSessdata(sessdata);
        if (cookie == null) {
            return BiliNav.loggedOut();
        }
        JsonObject root;
        try {
            root = getApiJson("/x/web-interface/nav", cookie);
        } catch (BiliApiException e) {
            if (e.apiCode() == -101) {
                return BiliNav.loggedOut();
            }
            throw e;
        }
        JsonObject data = requireData(root, "nav");
        if (!boolOr(data, "isLogin", false)) {
            return BiliNav.loggedOut();
        }
        String uname = stringOr(data, "uname", "");
        long mid = longOr(data, "mid", 0L);
        String face = stringOr(data, "face", "");
        if (face.startsWith("//")) {
            face = "https:" + face;
        }
        return new BiliNav(true, uname, mid, face);
    }

    // ------------------------------------------------------------------ download audio

    /**
     * 依次尝试 {@code stream.urls()}，把音频流写到 {@code target}（覆盖，不做原子改名）。
     *
     * <ul>
     *   <li>请求不带 Cookie，带浏览器 UA 与 {@code Referer: https://www.bilibili.com/}。</li>
     *   <li>支持 http/https 重定向（最多 5 跳），每一跳都不带 Cookie。</li>
     *   <li>非 2xx 视为失败并尝试下一个地址；全部失败抛 IOException（最后一个失败作为 cause）。</li>
     *   <li>超过 {@code maxBytes} 立即中止、删除部分文件并直接抛 IOException（不再尝试后续地址）。</li>
     *   <li>其它失败（网络中断、空响应、Content-Type 是 text/html/json 等）也会删除部分文件后尝试下一个地址。</li>
     * </ul>
     */
    public void downloadAudio(BiliPlayUrl.AudioStream stream, Path target, long maxBytes) throws IOException {
        downloadAudio(stream, target, maxBytes, null);
    }

    /** Receives byte progress for the current download attempt; failures are ignored. */
    @FunctionalInterface
    public interface DownloadProgress {
        void onProgress(long downloaded, long totalBytes);
    }

    /**
     * Same as {@link #downloadAudio(BiliPlayUrl.AudioStream, Path, long)}, with progress callbacks
     * from the worker thread. The callback must stay cheap and must not throw.
     */
    public void downloadAudio(BiliPlayUrl.AudioStream stream, Path target, long maxBytes,
            DownloadProgress progress) throws IOException {
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(target, "target");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes 必须大于 0");
        }
        List<String> urls = stream.urls();
        if (urls.isEmpty()) {
            throw new IOException("音频流没有可下载地址 (id=" + stream.id() + ")");
        }
        Path out = target.toAbsolutePath().normalize();
        Path parent = out.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        List<IOException> failures = new ArrayList<>();
        for (String url : urls) {
            try {
                downloadOne(url, out, maxBytes, progress);
                return;
            } catch (SizeLimitExceededException e) {
                deleteQuietly(out);
                throw new IOException(e.getMessage(), e);
            } catch (InterruptedException e) {
                deleteQuietly(out);
                Thread.currentThread().interrupt();
                throw new IOException("音频下载被中断", e);
            } catch (IOException e) {
                deleteQuietly(out);
                failures.add(e);
            }
        }
        IOException last = failures.get(failures.size() - 1);
        IOException ex = new IOException("所有音频地址均下载失败（" + urls.size() + " 个）: " + last.getMessage(), last);
        for (int i = 0; i < failures.size() - 1; i++) {
            ex.addSuppressed(failures.get(i));
        }
        throw ex;
    }

    private void downloadOne(String url, Path target, long maxBytes, DownloadProgress progress)
            throws IOException, InterruptedException, SizeLimitExceededException {
        URI uri = parseHttpUri(url);
        for (int redirects = 0; ; redirects++) {
            HttpRequest request = baseRequest(uri)
                    .header("Accept", "*/*")
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException e) {
                throw new IOException("下载请求失败 (" + uri.getHost() + "): " + e.getMessage(), e);
            }
            int status = response.statusCode();

            if (isRedirect(status)) {
                closeQuietly(response.body());
                if (redirects >= MAX_REDIRECTS) {
                    throw new IOException("重定向次数过多 (" + uri.getHost() + ")");
                }
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new IOException("HTTP " + status + " 重定向缺少 Location (" + uri.getHost() + ")");
                }
                uri = resolveRedirect(uri, location);
                continue;
            }
            if (status < 200 || status >= 300) {
                closeQuietly(response.body());
                throw new IOException("下载失败 HTTP " + status + " (" + uri.getHost() + ")");
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("")
                    .toLowerCase(Locale.ROOT);
            if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("json")) {
                closeQuietly(response.body());
                throw new IOException("下载地址返回的不是音频 (Content-Type: " + contentType + ")");
            }
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (contentLength > maxBytes) {
                closeQuietly(response.body());
                throw new SizeLimitExceededException("音频大小 " + contentLength + " 字节超过上限 " + maxBytes);
            }
            reportProgress(progress, 0L, contentLength);
            try (InputStream in = response.body()) {
                copyLimited(in, target, maxBytes, contentLength, progress);
            }
            return;
        }
    }

    private void copyLimited(InputStream in, Path target, long maxBytes, long contentLength,
            DownloadProgress progress) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long total = 0;
        try (StallGuard guard = new StallGuard(in);
             OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE,
                     StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > maxBytes) {
                    throw new SizeLimitExceededException("音频超过大小上限 " + maxBytes + " 字节，已中止下载");
                }
                out.write(buf, 0, n);
                guard.progress();
                reportProgress(progress, total, contentLength);
            }
        }
        if (total == 0) {
            throw new IOException("下载到的音频内容为空");
        }
    }

    private static void reportProgress(DownloadProgress progress, long downloaded, long total) {
        if (progress == null) {
            return;
        }
        try {
            progress.onProgress(downloaded, total);
        } catch (RuntimeException ignored) {
            // A progress listener must never break the transfer.
        }
    }

    // ------------------------------------------------------------------ avatar

    /**
     * 下载头像字节（不落盘、不缓存，由调用方处理）。
     *
     * <p>只允许 http/https（{@code //host/...} 会补成 https），只请求 JPEG/PNG，最多约 1MB，
     * 支持重定向且不带 Cookie，失败抛 IOException。调用方负责把 JPEG 转成 PNG 再交给
     * {@code NativeImage}。</p>
     */
    public byte[] downloadAvatar(String url) throws IOException {
        if (url == null || url.isBlank()) {
            throw new IOException("头像地址为空");
        }
        String raw = url.trim();
        if (raw.startsWith("//")) {
            raw = "https:" + raw;
        }
        URI uri = parseHttpUri(raw);
        for (int redirects = 0; ; redirects++) {
            HttpRequest request = baseRequest(uri)
                    .header("Accept", "image/jpeg,image/png")
                    .build();
            HttpResponse<InputStream> response;
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("下载头像被中断", e);
            } catch (IOException e) {
                throw new IOException("下载头像请求失败 (" + uri.getHost() + "): " + e.getMessage(), e);
            }
            int status = response.statusCode();

            if (isRedirect(status)) {
                closeQuietly(response.body());
                if (redirects >= MAX_REDIRECTS) {
                    throw new IOException("头像地址重定向次数过多 (" + uri.getHost() + ")");
                }
                String location = response.headers().firstValue("Location").orElse(null);
                if (location == null || location.isBlank()) {
                    throw new IOException("HTTP " + status + " 重定向缺少 Location (" + uri.getHost() + ")");
                }
                uri = resolveRedirect(uri, location);
                continue;
            }
            if (status < 200 || status >= 300) {
                closeQuietly(response.body());
                throw new IOException("下载头像失败 HTTP " + status + " (" + uri.getHost() + ")");
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("")
                    .toLowerCase(Locale.ROOT);
            if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("json")) {
                closeQuietly(response.body());
                throw new IOException("头像地址返回的不是图片 (Content-Type: " + contentType + ")");
            }
            long contentLength = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (contentLength > MAX_AVATAR_BYTES) {
                closeQuietly(response.body());
                throw new IOException("头像超过大小上限 " + MAX_AVATAR_BYTES + " 字节");
            }
            try (InputStream in = response.body()) {
                return readLimited(in, MAX_AVATAR_BYTES, "头像");
            }
        }
    }

    private byte[] readLimited(InputStream in, int maxBytes, String what) throws IOException {
        byte[] buf = new byte[16 * 1024];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int total = 0;
        try (StallGuard guard = new StallGuard(in)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                total += n;
                if (total > maxBytes) {
                    throw new IOException(what + "超过大小上限 " + maxBytes + " 字节");
                }
                out.write(buf, 0, n);
                guard.progress();
            }
        }
        if (total == 0) {
            throw new IOException(what + "内容为空");
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ HTTP helpers

    /**
     * GET JSON API。只有目标明确是 {@code https://api.bilibili.com} 时才附带 {@code Cookie: SESSDATA=...}。
     */
    private JsonObject getApiJson(String pathAndQuery, String sessdata)
            throws IOException, InterruptedException, BiliApiException {
        URI uri = URI.create(API_ORIGIN + pathAndQuery);
        HttpRequest.Builder builder = baseRequest(uri)
                .header("Accept", "application/json, text/plain, */*");
        String cookie = normalizeSessdata(sessdata);
        if (cookie != null && isApiCookieTarget(uri)) {
            builder.header("Cookie", "SESSDATA=" + cookie);
        }
        HttpResponse<byte[]> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new IOException("请求 B站 API 失败 (" + uri.getHost() + uri.getPath() + "): " + e.getMessage(), e);
        }
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            throw new IOException("B站 API 返回 HTTP " + status + " (" + uri.getHost() + uri.getPath() + ")");
        }
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            throw new IOException("B站 API 返回空响应 (" + uri.getPath() + ")");
        }
        if (body.length > MAX_API_BODY_BYTES) {
            throw new IOException("B站 API 响应过大 (" + body.length + " 字节)");
        }

        JsonElement rootElement;
        try {
            rootElement = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
        } catch (JsonParseException e) {
            throw new IOException("无法解析 B站 API 返回的 JSON: " + e.getMessage(), e);
        }
        if (rootElement == null || !rootElement.isJsonObject()) {
            throw new IOException("B站 API 返回的 JSON 不是对象 (" + uri.getPath() + ")");
        }
        JsonObject root = rootElement.getAsJsonObject();

        JsonElement codeEl = root.get("code");
        if (codeEl == null || !codeEl.isJsonPrimitive()) {
            throw new IOException("B站 API 响应缺少 code 字段 (" + uri.getPath() + ")");
        }
        int code;
        try {
            code = codeEl.getAsInt();
        } catch (RuntimeException e) {
            throw new IOException("B站 API 响应 code 字段格式错误", e);
        }
        if (code != 0) {
            String message = stringOr(root, "message", "");
            if (message.isEmpty()) {
                message = stringOr(root, "msg", "");
            }
            throw new BiliApiException(code, message);
        }
        return root;
    }

    private static JsonObject requireData(JsonObject root, String apiName) throws IOException {
        JsonElement data = root.get("data");
        if (data == null || !data.isJsonObject()) {
            throw new IOException("B站 API " + apiName + " 响应缺少 data");
        }
        return data.getAsJsonObject();
    }

    private HttpRequest.Builder baseRequest(URI uri) {
        return HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .GET()
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Referer", REFERER)
                .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
    }

    private static boolean isApiCookieTarget(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme())
                && API_HOST.equalsIgnoreCase(uri.getHost())
                && uri.getPort() == -1;
    }

    /**
     * 校验 SESSDATA：空/仅空白视为 null；含空白、换行、控制字符、分号或非 ASCII 字符则拒绝。
     */
    private static String normalizeSessdata(String sessdata) {
        if (sessdata == null || sessdata.isEmpty()) {
            return null;
        }
        if (sessdata.length() > MAX_SESSDATA_LENGTH) {
            throw new IllegalArgumentException("SESSDATA 过长");
        }
        for (int i = 0; i < sessdata.length(); i++) {
            char c = sessdata.charAt(i);
            if (c < 0x21 || c > 0x7E || c == ';') {
                throw new IllegalArgumentException("SESSDATA 含有非法字符（空白、换行、分号或非 ASCII）");
            }
        }
        return sessdata;
    }

    private static URI parseHttpUri(String raw) throws IOException {
        if (raw == null || raw.isBlank()) {
            throw new IOException("URL 为空");
        }
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException e) {
            throw new IOException("无效的 URL", e);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IOException("只允许 http/https URL");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IOException("URL 缺少主机名");
        }
        return uri;
    }

    private static URI resolveRedirect(URI base, String location) throws IOException {
        try {
            URI resolved = base.resolve(new URI(location.trim()));
            return parseHttpUri(resolved.toString());
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("无效的重定向地址", e);
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
                // 关闭失败不影响主流程
            }
        }
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // 尽力清理部分文件
        }
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    // ------------------------------------------------------------------ JSON field helpers

    private static String stringOr(JsonObject o, String name, String def) {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            String s = e.getAsString();
            return s == null ? def : s;
        } catch (RuntimeException ex) {
            return def;
        }
    }

    private static long longOr(JsonObject o, String name, long def) {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            return e.getAsLong();
        } catch (RuntimeException ex) {
            try {
                return (long) e.getAsDouble();
            } catch (RuntimeException ex2) {
                return def;
            }
        }
    }

    private static int intOr(JsonObject o, String name, int def) {
        long v = longOr(o, name, Long.MIN_VALUE);
        if (v == Long.MIN_VALUE || v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            return def;
        }
        return (int) v;
    }

    private static boolean boolOr(JsonObject o, String name, boolean def) {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonPrimitive()) {
            return def;
        }
        JsonPrimitive p = e.getAsJsonPrimitive();
        try {
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                return p.getAsInt() != 0;
            }
            String s = p.getAsString().trim();
            if (s.equalsIgnoreCase("true")) {
                return true;
            }
            if (s.equalsIgnoreCase("false")) {
                return false;
            }
            return Long.parseLong(s) != 0;
        } catch (RuntimeException ex) {
            return def;
        }
    }

    // ------------------------------------------------------------------ internals

    /** 超过大小上限：直接中止，不重试其它地址。 */
    private static final class SizeLimitExceededException extends IOException {

        private static final long serialVersionUID = 1L;
        SizeLimitExceededException(String message) {
            super(message);
        }
    }

    /**
     * 读取守护：超过 timeout 没有新数据就关闭流，让阻塞中的 read 抛错。
     * （HttpRequest.timeout 只覆盖到响应头，不覆盖流式读取 body。）
     */
    private final class StallGuard implements AutoCloseable {
        private final InputStream in;
        private final AtomicLong lastProgress = new AtomicLong(System.nanoTime());
        private final AtomicBoolean done = new AtomicBoolean(false);
        private final ScheduledFuture<?> task;

        StallGuard(InputStream in) {
            this.in = in;
            long stallNanos = timeout.toNanos();
            this.task = WATCHDOG.scheduleAtFixedRate(() -> {
                if (!done.get() && System.nanoTime() - lastProgress.get() > stallNanos) {
                    try {
                        in.close();
                    } catch (IOException ignored) {
                        // 关闭失败也无能为力
                    }
                }
            }, 1000L, 1000L, TimeUnit.MILLISECONDS);
        }

        void progress() {
            lastProgress.set(System.nanoTime());
        }

        @Override
        public void close() {
            done.set(true);
            task.cancel(false);
        }
    }
}
