package com.colin101.bilidisc.bili;

/**
 * B站 API 返回非零 {@code code} 时抛出的异常。
 *
 * <p>{@link #apiCode()} 是 B站 JSON 里的 {@code code} 原值（例如 -101 未登录、-404 稿件不存在），
 * {@link #apiMessage()} 是 {@code message} 字段的原文，异常 message 是人类可读的拼接结果。
 * 网络错误不会用本异常表示（它们是 {@link java.io.IOException}），JSON 解析错误也不会被本异常吞掉
 * （见 {@link BiliApiClient}，解析失败会作为 IOException 抛出并保留 cause）。</p>
 */
public class BiliApiException extends Exception {

    private static final long serialVersionUID = 1L;

    private static final int MAX_MESSAGE_LENGTH = 500;

    private final int apiCode;
    private final String apiMessage;

    public BiliApiException(int apiCode, String apiMessage) {
        this(apiCode, apiMessage, null);
    }

    public BiliApiException(int apiCode, String apiMessage, Throwable cause) {
        super(buildMessage(apiCode, apiMessage), cause);
        this.apiCode = apiCode;
        this.apiMessage = apiMessage == null ? "" : truncate(apiMessage.strip());
    }

    /** B站 JSON 中的 {@code code} 原值（非 0）。 */
    public int apiCode() {
        return apiCode;
    }

    /** 与 {@link #apiCode()} 相同的 JavaBean 风格别名。 */
    public int getApiCode() {
        return apiCode;
    }

    /** B站 JSON 中的 {@code message}（已去除首尾空白，空则为空串）。 */
    public String apiMessage() {
        return apiMessage;
    }

    private static String buildMessage(int apiCode, String apiMessage) {
        String readable = (apiMessage == null || apiMessage.isBlank()) ? "未知错误" : apiMessage.strip();
        return "B站 API 返回错误 code=" + apiCode + ": " + truncate(readable);
    }

    private static String truncate(String s) {
        if (s.length() <= MAX_MESSAGE_LENGTH) {
            return s;
        }
        return s.substring(0, MAX_MESSAGE_LENGTH) + "…";
    }
}
