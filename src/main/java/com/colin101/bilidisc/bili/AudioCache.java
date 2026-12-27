package com.colin101.bilidisc.bili;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * 本地音频缓存（目录由调用方传入，例如 {@code <gameDir>/bilidisc-cache}）。
 *
 * <p>文件命名：已提交文件 {@code <key>.m4s}，临时文件 {@code <key>-<随机>.part}（同目录）。
 * key 由调用方给出（如 {@code cid-audioId}），这里会清洗非法字符并限制长度，保证路径不会越出缓存目录。
 * 所有方法 synchronized，可跨线程使用。</p>
 *
 * <p>LRU：{@link #getExisting(String)} 命中时会 touch 修改时间；{@link #enforceLimit(Path)} 按修改时间从旧到新删除
 * {@code .m4s}，跳过 keep，直到总量不超过上限（keep 即使单独超限也不会被删）。{@code .part} 不计入总量。</p>
 */
public final class AudioCache {

    private static final String COMMITTED_SUFFIX = ".m4s";
    private static final String TEMP_SUFFIX = ".part";
    private static final int MAX_KEY_LENGTH = 64;

    private final Path directory;
    private final long maxBytes;

    /**
     * @param directory 缓存目录（不存在时在第一次 {@link #tempFile(String)} 时创建）
     * @param maxBytes  缓存上限（字节），必须大于 0；推荐调用方传 512MB
     */
    public AudioCache(Path directory, long maxBytes) {
        if (directory == null) {
            throw new IllegalArgumentException("directory 不能为空");
        }
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes 必须大于 0");
        }
        this.directory = directory.toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    /** 缓存目录（绝对、规范化）。 */
    public Path directory() {
        return directory;
    }

    /** 缓存上限（字节）。 */
    public long maxBytes() {
        return maxBytes;
    }

    /**
     * 已缓存的音频文件；不存在返回 null。命中时 touch 修改时间（LRU）。
     */
    public synchronized Path getExisting(String key) {
        Path p = cacheFile(key);
        if (!Files.isRegularFile(p)) {
            return null;
        }
        try {
            Files.setLastModifiedTime(p, FileTime.from(Instant.now()));
        } catch (IOException ignored) {
            // touch 失败不影响命中
        }
        return p;
    }

    /**
     * 在缓存目录创建并返回一个唯一的 {@code .part} 临时文件路径（文件已存在且为空）。
     */
    public synchronized Path tempFile(String key) throws IOException {
        String name = sanitizeKey(key);
        Files.createDirectories(directory);
        return Files.createTempFile(directory, name + "-", TEMP_SUFFIX);
    }

    /**
     * 把临时文件原子移动为 {@code <key>.m4s}（同名覆盖）。不支持 ATOMIC_MOVE 时退化为普通 move。
     *
     * @param temp 必须是缓存目录内的 {@code .part} 文件（通常来自 {@link #tempFile(String)}）
     * @return 提交后的文件路径
     * @throws IOException 临时文件不存在/不在缓存目录/后缀不对，或移动失败
     */
    public synchronized Path commit(Path temp, String key) throws IOException {
        if (temp == null) {
            throw new IOException("临时文件为空");
        }
        Path src = temp.toAbsolutePath().normalize();
        if (!directory.equals(src.getParent())) {
            throw new IOException("临时文件必须位于缓存目录内: " + src.getFileName());
        }
        String fileName = src.getFileName().toString();
        if (!fileName.endsWith(TEMP_SUFFIX)) {
            throw new IOException("临时文件必须以 " + TEMP_SUFFIX + " 结尾: " + fileName);
        }
        if (!Files.isRegularFile(src)) {
            throw new NoSuchFileException(src.toString());
        }
        Path target = cacheFile(key);
        try {
            Files.move(src, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(src, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    /**
     * 统计 {@code .m4s} 总大小；超过 {@code maxBytes} 时按修改时间从旧到新删除，keep 不删。
     * 目录不存在、统计/删除失败都按“尽力而为”处理（不抛异常）。
     *
     * @param keep 当前正在使用/刚提交的文件（可为 null），即使超限也保留
     */
    public synchronized void enforceLimit(Path keep) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        Path keepPath = keep == null ? null : keep.toAbsolutePath().normalize();
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(directory, "*" + COMMITTED_SUFFIX)) {
            for (Path p : ds) {
                try {
                    if (!Files.isRegularFile(p)) {
                        continue;
                    }
                    long size = Files.size(p);
                    long mtime = Files.getLastModifiedTime(p).toMillis();
                    entries.add(new Entry(p, size, mtime));
                    total += size;
                } catch (IOException ignored) {
                    // 单个文件读不到就跳过
                }
            }
        } catch (IOException e) {
            return;
        }
        if (total <= maxBytes) {
            return;
        }
        entries.sort(Comparator.comparingLong((Entry e) -> e.mtime)
                .thenComparing(e -> e.path.getFileName().toString()));
        for (Entry e : entries) {
            if (total <= maxBytes) {
                break;
            }
            if (keepPath != null && keepPath.equals(e.path.toAbsolutePath().normalize())) {
                continue;
            }
            try {
                if (Files.deleteIfExists(e.path)) {
                    total -= e.size;
                }
            } catch (IOException ignored) {
                // 删除失败就跳过，继续删后面的
            }
        }
    }

    /** 当前 {@code .m4s} 文件总大小（字节）；目录不存在返回 0。 */
    public synchronized long totalBytes() {
        if (!Files.isDirectory(directory)) {
            return 0L;
        }
        long total = 0;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(directory, "*" + COMMITTED_SUFFIX)) {
            for (Path p : ds) {
                try {
                    if (Files.isRegularFile(p)) {
                        total += Files.size(p);
                    }
                } catch (IOException ignored) {
                    // 忽略单个文件错误
                }
            }
        } catch (IOException ignored) {
            return total;
        }
        return total;
    }

    /**
     * Deletes committed and temporary cache files. A file still open by an active playback may
     * fail to delete; that is ignored so the caller can report whatever was actually removed.
     *
     * @return number of bytes deleted
     */
    public synchronized long clear() {
        if (!Files.isDirectory(directory)) {
            return 0L;
        }
        long deleted = 0L;
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(directory)) {
            for (Path p : ds) {
                String name = p.getFileName().toString();
                if (!name.endsWith(COMMITTED_SUFFIX) && !name.endsWith(TEMP_SUFFIX)) {
                    continue;
                }
                try {
                    if (!Files.isRegularFile(p)) {
                        continue;
                    }
                    long size = Files.size(p);
                    if (Files.deleteIfExists(p)) {
                        deleted += size;
                    }
                } catch (IOException ignored) {
                    // An active playback can keep a file locked; leave it for the next pass.
                }
            }
        } catch (IOException ignored) {
            // Best effort; the caller can still show the bytes removed so far.
        }
        return deleted;
    }

    // ------------------------------------------------------------------ internals

    private Path cacheFile(String key) {
        String name = sanitizeKey(key);
        Path p = directory.resolve(name + COMMITTED_SUFFIX).normalize();
        if (!directory.equals(p.getParent())) {
            throw new IllegalArgumentException("非法的缓存 key");
        }
        return p;
    }

    /**
     * 清洗 key：仅保留 [A-Za-z0-9._-]，其它字符（含路径分隔符）替换为 '_'；
     * 去掉开头的点（避免隐藏文件与 ".."）；空结果用 "key"；超过 64 字符时截断并附加原始 key 的 SHA-256 前 8 位十六进制。
     */
    static String sanitizeKey(String key) {
        if (key == null) {
            throw new IllegalArgumentException("key 不能为空");
        }
        String raw = key.trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("key 不能为空");
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            sb.append(ok ? c : '_');
        }
        // 折叠连续的点（避免 ".."），并去掉首尾的点（避免隐藏文件与 Windows 尾点问题）
        StringBuilder collapsed = new StringBuilder(sb.length());
        char prev = 0;
        for (int i = 0; i < sb.length(); i++) {
            char c = sb.charAt(i);
            if (c == '.' && prev == '.') {
                continue;
            }
            collapsed.append(c);
            prev = c;
        }
        int start = 0;
        while (start < collapsed.length() && collapsed.charAt(start) == '.') {
            start++;
        }
        int end = collapsed.length();
        while (end > start && collapsed.charAt(end - 1) == '.') {
            end--;
        }
        String s = collapsed.substring(start, end);
        if (s.isEmpty()) {
            s = "key";
        }
        if (s.length() > MAX_KEY_LENGTH) {
            s = s.substring(0, MAX_KEY_LENGTH) + "-" + shortHash(raw);
        }
        return s;
    }

    private static String shortHash(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法，不会到这里
            throw new IllegalStateException(e);
        }
    }

    private record Entry(Path path, long size, long mtime) {
    }
}
