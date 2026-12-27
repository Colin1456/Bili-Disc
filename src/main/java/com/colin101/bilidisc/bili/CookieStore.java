package com.colin101.bilidisc.bili;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;

/**
 * 每 OS 用户一份的 Cookie 存储，只保存 SESSDATA。
 *
 * <p>默认路径：</p>
 * <ul>
 *   <li>Windows：{@code %APPDATA%\bili-disc\session.json}</li>
 *   <li>macOS：{@code ~/Library/Application Support/bili-disc/session.json}</li>
 *   <li>Linux/其它：{@code $XDG_CONFIG_HOME/bili-disc/session.json}，未设置则 {@code ~/.config/bili-disc/session.json}</li>
 * </ul>
 *
 * <p>文件内容形如 {@code {"sessdata":"..."}}。保存时先写同目录临时文件再原子替换；
 * 支持 POSIX 权限的平台会尽量设为仅当前用户可读写（失败不致命）。
 * 本类不打印任何日志，异常消息里也不包含 SESSDATA。</p>
 */
public final class CookieStore {

    private static final String DIR_NAME = "bili-disc";
    private static final String FILE_NAME = "session.json";
    private static final int MAX_SESSDATA_LENGTH = 4096;
    private static final long MAX_FILE_BYTES = 64 * 1024;

    private final Path file;
    private final String sourceDescription;

    /** 自动选择当前 OS 用户的标准配置路径。 */
    public CookieStore() {
        this.file = defaultFile();
        this.sourceDescription = defaultSourceDescription();
    }

    /** 指定文件路径（测试用）。路径会被规范化为绝对路径。 */
    public CookieStore(Path file) {
        if (file == null) {
            throw new IllegalArgumentException("file 不能为空");
        }
        this.file = file.toAbsolutePath().normalize();
        this.sourceDescription = "自定义路径";
    }

    /** 存储文件路径。 */
    public Path file() {
        return file;
    }

    /**
     * 读取 SESSDATA。文件不存在、JSON 无效、字段缺失或 SESSDATA 非法时返回 null。
     */
    public synchronized String loadSessdata() {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            if (Files.size(file) > MAX_FILE_BYTES) {
                return null;
            }
            String json = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(json);
            if (root == null || !root.isJsonObject()) {
                return null;
            }
            JsonElement el = root.getAsJsonObject().get("sessdata");
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
                return null;
            }
            String value = el.getAsString();
            return isValidSessdata(value) ? value : null;
        } catch (Exception e) {
            // 文件损坏/不可读一律视为“没有有效 Cookie”，不打印内容
            return null;
        }
    }

    /**
     * 保存 SESSDATA（覆盖旧值）。先写同目录临时文件，再原子移动替换。
     *
     * @throws IllegalArgumentException sessdata 为空或含空白、换行、控制字符、分号、非 ASCII 字符
     * @throws UncheckedIOException     写入/移动失败
     */
    public synchronized void saveSessdata(String sessdata) {
        if (!isValidSessdata(sessdata)) {
            throw new IllegalArgumentException("SESSDATA 为空或包含非法字符（空白、换行、分号等）");
        }
        Path dir = file.getParent();
        Path temp = null;
        try {
            if (dir != null) {
                Files.createDirectories(dir);
            }
            temp = Files.createTempFile(dir, FILE_NAME + ".", ".tmp");
            restrictPermissions(temp);

            JsonObject obj = new JsonObject();
            obj.addProperty("sessdata", sessdata);
            Files.writeString(temp, obj.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            restrictPermissions(temp);

            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            temp = null;
            restrictPermissions(file);
        } catch (IOException e) {
            throw new UncheckedIOException("保存 Cookie 失败: " + e.getMessage(), e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 清理失败不掩盖原始异常
                }
            }
        }
    }

    /**
     * 删除存储文件（不存在则无操作）。同时尽力清理残留的临时文件。
     *
     * @throws UncheckedIOException 删除失败
     */
    public synchronized void clear() {
        try {
            Files.deleteIfExists(file);
            Path dir = file.getParent();
            if (dir != null && Files.isDirectory(dir)) {
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, FILE_NAME + ".*.tmp")) {
                    for (Path p : ds) {
                        Files.deleteIfExists(p);
                    }
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响主流程
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("清除 Cookie 失败: " + e.getMessage(), e);
        }
    }

    /** 路径来源的人类可读描述，例如“系统用户配置目录（%APPDATA%）”。 */
    public String sourceDescription() {
        return sourceDescription;
    }

    /**
     * 从用户粘贴的内容里取出 SESSDATA。
     *
     * <p>既接受只含 SESSDATA 的值，也接受浏览器里复制的完整 Cookie 串（例如
     * {@code SESSDATA=abc; bili_jct=...}）或 {@code Cookie:} 头。找不到 SESSDATA 时原样返回，
     * 让调用方继续用自己的校验给出错误；空输入返回 null。</p>
     */
    public static String extractSessdata(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.strip();
        if (value.isEmpty()) {
            return null;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        int marker = lower.indexOf("sessdata=");
        if (marker < 0) {
            return value;
        }
        int start = marker + "sessdata=".length();
        int end = value.indexOf(';', start);
        String token = (end < 0 ? value.substring(start) : value.substring(start, end)).strip();
        if (token.length() >= 2 && token.startsWith("\"") && token.endsWith("\"")) {
            token = token.substring(1, token.length() - 1);
        }
        return token.isEmpty() ? null : token;
    }

    // ------------------------------------------------------------------ internals

    /**
     * SESSDATA 必须是可见 ASCII、非空白、不含分号（避免 Cookie 头注入），长度 1..4096。
     */
    static boolean isValidSessdata(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_SESSDATA_LENGTH) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x21 || c > 0x7E || c == ';') {
                return false;
            }
        }
        return true;
    }

    private static Path defaultFile() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", "");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            Path base = (appData != null && !appData.isBlank())
                    ? Path.of(appData)
                    : Path.of(home, "AppData", "Roaming");
            return base.resolve(DIR_NAME).resolve(FILE_NAME);
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return Path.of(home, "Library", "Application Support", DIR_NAME, FILE_NAME);
        }
        String xdg = System.getenv("XDG_CONFIG_HOME");
        Path base = (xdg != null && !xdg.isBlank()) ? Path.of(xdg) : Path.of(home, ".config");
        return base.resolve(DIR_NAME).resolve(FILE_NAME);
    }

    private static String defaultSourceDescription() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "系统用户配置目录（%APPDATA%）";
        }
        if (os.contains("mac") || os.contains("darwin")) {
            return "系统用户配置目录（~/Library/Application Support）";
        }
        return "系统用户配置目录（$XDG_CONFIG_HOME 或 ~/.config）";
    }

    /**
     * 尽量把文件权限设为仅当前用户可读写；不支持的平台/失败都忽略。
     */
    private static void restrictPermissions(Path p) {
        try {
            if (Files.getFileStore(p).supportsFileAttributeView(PosixFileAttributeView.class)) {
                Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rw-------"));
            }
        } catch (Exception ignored) {
            // 权限收紧失败不致命
        }
    }
}
