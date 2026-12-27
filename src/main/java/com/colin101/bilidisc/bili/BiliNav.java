package com.colin101.bilidisc.bili;

/**
 * 登录状态（来自 {@code /x/web-interface/nav}）。
 *
 * @param loggedIn 是否已登录
 * @param uname    用户名（未登录为空串）
 * @param uid      mid（未登录为 0）
 * @param faceUrl  头像 URL（未登录为空串；可能是 http 或 https）
 */
public record BiliNav(boolean loggedIn, String uname, long uid, String faceUrl) {

    public BiliNav {
        uname = uname == null ? "" : uname;
        faceUrl = faceUrl == null ? "" : faceUrl;
    }

    /** 未登录状态。 */
    public static BiliNav loggedOut() {
        return new BiliNav(false, "", 0L, "");
    }

    /** 与 {@link #loggedIn()} 相同的别名。 */
    public boolean isLoggedIn() {
        return loggedIn;
    }
}
