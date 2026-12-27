package com.colin101.bilidisc.bili;

import java.util.List;

/**
 * 视频基本信息（来自 {@code /x/web-interface/view}）。不可变。
 *
 * @param bvid      视频 BV 号（如 {@code BV1GJ411x7h7}）
 * @param title     视频标题
 * @param ownerName 视频作者名（来自响应的 {@code owner.name}）；接口未返回时为空串
 * @param pages     分P 列表，至少包含当前视频的各个分P；API 未返回时为空列表（永不为 null）
 */
public record BiliView(String bvid, String title, String ownerName, List<Page> pages) {

    public BiliView {
        bvid = bvid == null ? "" : bvid;
        title = title == null ? "" : title;
        ownerName = ownerName == null ? "" : ownerName.strip();
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    /**
     * 按分P 序号（从 1 开始）查找；找不到返回 null。
     */
    public Page page(int pageNumber) {
        for (Page p : pages) {
            if (p.page() == pageNumber) {
                return p;
            }
        }
        return null;
    }

    /**
     * 单个分P。
     *
     * @param cid             分P 的 cid，播放地址接口需要
     * @param page            分P 序号，从 1 开始
     * @param part            分P 标题
     * @param durationSeconds 分P 时长（秒）
     */
    public record Page(long cid, int page, String part, long durationSeconds) {

        public Page {
            part = part == null ? "" : part;
        }
    }
}
