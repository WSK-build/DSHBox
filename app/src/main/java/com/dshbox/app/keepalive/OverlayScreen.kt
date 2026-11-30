package com.dshbox.app.keepalive

import android.content.Context
import android.os.Build
import android.util.Size
import android.view.WindowManager

/**
 * 悬浮窗坐标系里的“当前屏幕尺寸”。
 *
 * **不能用 `resources.displayMetrics`**：平板的自然方向常常是横屏，应用资源里的
 * displayMetrics 会一直报自然方向的宽高；而 `WindowManager` 摆放 overlay 用的是
 * **当前旋转后**的坐标系。两者混用会把球摆到屏幕外（竖屏下 x 取到横屏的宽度），
 * 表现为“悬浮球装了但看不见”。
 */
internal object OverlayScreen {

    fun size(context: Context): Size {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                return Size(bounds.width(), bounds.height())
            }
        }
        val dm = context.resources.displayMetrics
        return Size(dm.widthPixels, dm.heightPixels)
    }

    fun width(context: Context): Int = size(context).width

    fun height(context: Context): Int = size(context).height
}
