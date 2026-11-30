package com.dshbox.app.keepalive

/**
 * 悬浮面板展开/收起的口径集中地（纯函数，JVM 单测锁口径，见
 * `PanelExpandPolicyTest`）。
 *
 *  - 收起态 body 底部 padding 固定为 [BODY_BOTTOM_PADDING_DP]：缩放手柄是
 *    右下角浮层热区，不再靠 body padding 占位，反复展开/收起、输入显隐
 *    切换后间距保持一致；
 *  - 展开态预览顶部保留一条透明拖动带（高 [EXPANDED_DRAG_BAND_DP]）：
 *    只负责挪动悬浮窗，不抢预览内容的交互；
 *  - 展开态缩放手柄**常驻**右下角（预览可继续缩放）；只有收起态且输入框
 *    展开时才让位——34dp 热区会压住发送按钮；
 *  - 收起还原几何时统一夹回屏内与合法区间：历史异常数据（0 高、越界、超宽）
 *    由该策略拦截，避免面板移出屏幕。
 */
object PanelExpandPolicy {

    /** 收起态 body 底部 padding：只留呼吸位，与缩放手柄热区无关。 */
    const val BODY_BOTTOM_PADDING_DP = 10f

    /** 展开态预览顶部透明拖动带高度：够抓手，又不挡预览主画面。 */
    const val EXPANDED_DRAG_BAND_DP = 20f

    /** 展开前保存的面板几何：悬浮窗宽、位置与内容区高度。 */
    data class Geometry(val widthPx: Int, val x: Int, val y: Int, val contentHeightPx: Int)

    /**
     * 右下角缩放手柄是否可见：收起态且输入框展开时让位给发送按钮；
     * 展开态输入行本就隐藏，手柄常驻（预览要能继续缩放）。
     */
    fun isResizeHandleVisible(expanded: Boolean, inputVisible: Boolean): Boolean =
        !(inputVisible && !expanded)

    /**
     * 收起还原：把展开前保存的 [Geometry] 夹回屏幕与合法区间。保存值非法
     * （0 宽/0 高）或屏幕尺寸非正时返回 null，调用方保持现状即可。
     *
     * y 只做粗夹（屏内、留边距）：面板总高要等布局产出真实值，调用方在
     * 布局后还会用真实高度做最终一夹。
     */
    fun restoreGeometry(
        saved: Geometry,
        screenW: Int,
        screenH: Int,
        gapPx: Int,
        minWidthPx: Int,
        maxWidthPx: Int,
        minContentHeightPx: Int,
        maxContentHeightPx: Int,
    ): Geometry? {
        if (screenW <= 0 || screenH <= 0) return null
        if (saved.widthPx <= 0 || saved.contentHeightPx <= 0) return null
        val width = saved.widthPx
            .coerceIn(minWidthPx, maxWidthPx)
            .coerceAtMost((screenW - gapPx * 2).coerceAtLeast(minWidthPx))
        val x = saved.x.coerceIn(gapPx, (screenW - width - gapPx).coerceAtLeast(gapPx))
        val y = saved.y.coerceIn(gapPx, (screenH - gapPx).coerceAtLeast(gapPx))
        val contentHeight = saved.contentHeightPx.coerceIn(minContentHeightPx, maxContentHeightPx)
        return Geometry(width, x, y, contentHeight)
    }
}
