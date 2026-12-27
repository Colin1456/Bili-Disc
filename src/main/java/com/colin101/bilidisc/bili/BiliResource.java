package com.colin101.bilidisc.bili;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 用户输入的视频标识：BV 号、av 号，或 bilibili.com 的完整视频链接（可带 {@code ?p=} 分P）。
 *
 * <p>支持的输入形式：</p>
 * <ul>
 *   <li>{@code BV1GJ411x7h7}</li>
 *   <li>{@code av80433022}（av 前缀大小写不敏感，规范化成十进制 aid）</li>
 *   <li>{@code https://www.bilibili.com/video/BV1GJ411x7h7/?p=2&spm_id_from=...}</li>
 *   <li>{@code https://www.bilibili.com/video/av80433022?p=3}（http / https、www / m / 裸域名均可）</li>
 * </ul>
 *
 * <p>明确拒绝：b23.tv 等短链、非 bilibili.com 主机、非 /video/ 路径、非法 BV/av 标识。
 * 解析失败抛 {@link IllegalArgumentException}，消息里保留原始输入，便于 UI 直接展示。</p>
 *
 * <p>设计：{@link #pageHint()} 在输入未指定 p 参数时返回 0；显式 p 参数从 1 开始。
 * 调用方拿到 0 时按“默认分P”（通常第一P）处理即可。</p>
 */
public final class BiliResource {

    /** 标识类型。 */
    public enum Kind {
        /** BV 号，{@link #id()} 形如 {@code BV1GJ411x7h7}。 */
        BV,
        /** av 号，{@link #id()} 是规范化后的十进制 aid 字符串（无前导零），形如 {@code 80433022}。 */
        AV
    }

    /** BV 号：BV + 10 位 base58（去掉 0/O/I/l），共 12 个字符，大小写敏感。 */
    private static final Pattern BV_PATTERN = Pattern.compile("^BV[1-9A-HJ-NP-Za-km-z]{10}$");
    /** av 号：av/AV + 最多 19 位数字。 */
    private static final Pattern AV_PATTERN = Pattern.compile("^[aA][vV]([0-9]{1,19})$");
    /** 分P 参数：纯数字，最多 9 位。 */
    private static final Pattern PAGE_PATTERN = Pattern.compile("^[0-9]{1,9}$");
    /** 输入长度上限，防止把整页 HTML 之类的东西塞进来。 */
    private static final int MAX_INPUT_LENGTH = 2048;

    private final String originalInput;
    private final Kind kind;
    private final String id;
    private final int pageHint;

    private BiliResource(String originalInput, Kind kind, String id, int pageHint) {
        this.originalInput = originalInput;
        this.kind = kind;
        this.id = id;
        this.pageHint = pageHint;
    }

    /**
     * 解析用户输入。
     *
     * @param input BV 号、av 号或 B站视频链接
     * @return 解析结果（不可变）
     * @throws IllegalArgumentException 输入为空或不是可识别的视频标识；消息包含原始输入
     */
    public static BiliResource parse(String input) {
        if (input == null) {
            throw new IllegalArgumentException("视频标识不能为空");
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            throw invalid(input, "视频标识不能为空");
        }
        if (trimmed.length() > MAX_INPUT_LENGTH) {
            throw invalid(input, "输入过长（最多 " + MAX_INPUT_LENGTH + " 个字符）");
        }

        // 1) 纯 BV / av
        BiliResource direct = tryParseId(input, trimmed, 0);
        if (direct != null) {
            return direct;
        }

        // 2) 短链明确拒绝（b23.tv 需要额外网络跳转，本模块不做）
        if (trimmed.toLowerCase(Locale.ROOT).contains("b23.tv")) {
            throw invalid(input, "不支持 b23.tv 等短链，请在浏览器打开后粘贴包含 BV 号或 av 号的完整视频链接");
        }

        // 3) 链接
        String candidate = trimmed;
        if (candidate.startsWith("//")) {
            candidate = "https:" + candidate;
        }
        URI uri;
        try {
            uri = new URI(candidate);
        } catch (URISyntaxException e) {
            throw invalid(input, "不是有效的 BV 号、av 号或视频链接");
        }
        if (uri.getScheme() == null) {
            // 容忍省略协议头的链接：www.bilibili.com/video/BV...
            if (!looksLikeBilibiliHostPrefix(candidate)) {
                throw invalid(input, "不是有效的 BV 号、av 号或视频链接");
            }
            try {
                uri = new URI("https://" + candidate);
            } catch (URISyntaxException e) {
                throw invalid(input, "不是有效的视频链接");
            }
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw invalid(input, "只支持 http/https 的 B站视频链接");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw invalid(input, "链接缺少主机名");
        }
        host = host.toLowerCase(Locale.ROOT);
        if (!host.equals("bilibili.com") && !host.endsWith(".bilibili.com")) {
            throw invalid(input, "不是 B站视频链接（主机必须是 bilibili.com）");
        }

        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty()) {
            throw invalid(input, "链接中没有视频路径");
        }
        List<String> segments = new ArrayList<>();
        for (String seg : rawPath.split("/")) {
            if (!seg.isEmpty()) {
                segments.add(seg);
            }
        }
        if (segments.size() < 2 || !segments.get(0).equalsIgnoreCase("video")) {
            throw invalid(input, "不是视频链接（需要 /video/BV... 或 /video/av... 形式）");
        }
        String idToken = segments.get(1);
        BiliResource parsedId = tryParseId(input, idToken, 0);
        if (parsedId == null) {
            throw invalid(input, "视频链接中的标识 \"" + display(idToken) + "\" 不是有效的 BV 号或 av 号");
        }

        int pageHint = parsePageHint(input, uri.getRawQuery());
        return new BiliResource(input, parsedId.kind, parsedId.id, pageHint);
    }

    /** 标识类型。 */
    public Kind kind() {
        return kind;
    }

    /**
     * 规范化后的标识：BV 为完整 BV 号（如 {@code BV1GJ411x7h7}）；av 为十进制 aid（如 {@code 80433022}）。
     */
    public String id() {
        return id;
    }

    /**
     * URL 中的 {@code p} 参数；未提供时返回 0，显式提供时从 1 开始。
     */
    public int pageHint() {
        return pageHint;
    }

    /** 用户原始输入（未裁剪、未改写），用于错误提示或回显。 */
    public String originalInput() {
        return originalInput;
    }

    /** 是否为 av 号。 */
    public boolean isAv() {
        return kind == Kind.AV;
    }

    /** 是否为 BV 号。 */
    public boolean isBv() {
        return kind == Kind.BV;
    }

    @Override
    public String toString() {
        return originalInput;
    }

    // ------------------------------------------------------------------

    private static BiliResource tryParseId(String originalInput, String token, int pageHint) {
        if (BV_PATTERN.matcher(token).matches()) {
            return new BiliResource(originalInput, Kind.BV, token, pageHint);
        }
        Matcher m = AV_PATTERN.matcher(token);
        if (m.matches()) {
            String digits = m.group(1);
            int i = 0;
            while (i < digits.length() - 1 && digits.charAt(i) == '0') {
                i++;
            }
            digits = digits.substring(i);
            long aid;
            try {
                aid = Long.parseLong(digits);
            } catch (NumberFormatException e) {
                return null;
            }
            if (aid <= 0) {
                return null;
            }
            return new BiliResource(originalInput, Kind.AV, Long.toString(aid), pageHint);
        }
        return null;
    }

    private static boolean looksLikeBilibiliHostPrefix(String candidate) {
        int slash = candidate.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String hostPart = candidate.substring(0, slash).toLowerCase(Locale.ROOT);
        return hostPart.equals("bilibili.com") || hostPart.endsWith(".bilibili.com");
    }

    private static int parsePageHint(String originalInput, String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return 0;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq < 0 ? pair : pair.substring(0, eq);
            String rawValue = eq < 0 ? "" : pair.substring(eq + 1);
            String key;
            try {
                key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                key = rawKey;
            }
            if (!key.equals("p")) {
                continue;
            }
            if (rawValue.isEmpty()) {
                return 0;
            }
            String value;
            try {
                value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw invalid(originalInput, "p 参数格式无效");
            }
            if (!PAGE_PATTERN.matcher(value).matches()) {
                throw invalid(originalInput, "p 参数 \"" + display(value) + "\" 不是有效的分P序号");
            }
            int p = Integer.parseInt(value);
            if (p < 1) {
                throw invalid(originalInput, "p 参数必须从 1 开始");
            }
            return p;
        }
        return 0;
    }

    private static IllegalArgumentException invalid(String originalInput, String reason) {
        return new IllegalArgumentException(
                "无法识别的视频标识 \"" + display(originalInput) + "\"：" + reason);
    }

    /** 截断并去掉控制字符，避免把超长/不可见输入原样塞进错误消息。 */
    private static String display(String s) {
        if (s == null) {
            return "null";
        }
        int max = Math.min(s.length(), 120);
        StringBuilder sb = new StringBuilder(max + 1);
        for (int i = 0; i < max; i++) {
            char c = s.charAt(i);
            sb.append(c < 0x20 || c == 0x7f ? ' ' : c);
        }
        if (s.length() > max) {
            sb.append('…');
        }
        return sb.toString();
    }
}
