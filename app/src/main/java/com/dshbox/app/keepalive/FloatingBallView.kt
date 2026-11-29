package com.dshbox.app.keepalive

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.graphics.PathParser
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.min

/**
 * 悬浮球本体：自定义 View，Canvas 纯描边绘制（外圈圆 + 内部六段胶囊循环纹样，
 * 无填充、无彩色、无阴影无发光），约 48dp。
 *
 * 行为与 DSH 页内的悬浮球同口径：
 *  - **空闲 3 秒自动收边**：只露直径 1/4，体态缩到 0.96、透明度 45%；
 *  - **松手贴边即收**：拖动结束若球心贴近左/右缘，立刻滑入收边态；
 *  - 收边态点击直接开面板（按下瞬时恢复完整球，抬起即展开）；
 *  - 面板展开期间由控制器 [setExpanded] 告知：暂停收边并恢复完整显示
 *    （面板展开时会隐藏悬浮球，本回调仅复位状态）。
 *
 * 触摸职责全在本类内：拖动直接改 LayoutParams 再 `updateViewLayout`；
 * 位置动画同时插值 X、透明度与体态，220ms 减速收尾。
 */
class FloatingBallView(
    context: Context,
    private val windowManager: WindowManager,
    private val onBallClick: () -> Unit,
) : View(context) {

    private val strokePx = dp(STROKE_DP)
    private val ballSizePx = dp(BALL_SIZE_DP).toInt()
    private val edgeInsetPx = dp(EDGE_INSET_DP)
    private val idleMs = IDLE_RETRACT_MS

    /** 双线描边：外圈深、内圈浅——悬浮球浮在任意应用之上，任何底色上都至少有一条线看得见。 */
    private val darkLinePaint = strokePaint(DARK_LINE_COLOR)
    private val lightLinePaint = strokePaint(LIGHT_LINE_COLOR)

    /** 内部六段胶囊循环几何：六段 60° petal 路径，按球体尺寸缩放。 */
    private val innerPetalPath: Path by lazy { PathParser.createPathFromPathData(INNER_PETAL_PATH) }
    private val innerMaskPath: Path by lazy { PathParser.createPathFromPathData(INNER_MASK_PATH) }
    private val innerPetalDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = DARK_LINE_COLOR
    }
    private val innerMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    /** 当前是否处于收边态（决定点击语义：恢复全显 vs 展开面板）。 */
    private var retracted = false

    /** 面板展开期间为 true：暂停空闲收边、保持完整显示。 */
    private var expanded = false

    /** 收边前的完整球心 X；恢复时使用该坐标，不强制贴到固定边距。 */
    private var fullCenterX = Float.NaN

    private var downRawX = 0f
    private var downRawY = 0f
    private var startLeft = 0
    private var startTop = 0
    private var draggedBeyondSlop = false

    private var snapAnimator: ValueAnimator? = null

    private val retractWhenIdle = Runnable {
        if (!expanded) animateRetract()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(ballSizePx, ballSizePx)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val outerRadius = min(cx, cy) - strokePx / 2f
        canvas.drawCircle(cx, cy, outerRadius, darkLinePaint)
        canvas.drawCircle(cx, cy, outerRadius - strokePx, lightLinePaint)
        // 内部图形由同一 petal 路径复制六份，每份旋转 60°，并引用下一段的
        // underAtStart 遮罩；描边使用与外圈一致的颜色，线宽约 0.5dp。
        val scale = width / 1024f
        val innerStrokePx = dp(INNER_STROKE_DP)
        innerPetalDarkPaint.strokeWidth =
            if (scale > 0f) innerStrokePx / scale else innerStrokePx
        innerMaskPaint.strokeWidth = 216f
        for (index in 0 until 6) {
            canvas.saveLayer(null, null)
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(index * 60f)
            canvas.scale(scale, scale)
            canvas.translate(-512f, -512f)
            canvas.drawPath(innerPetalPath, innerPetalDarkPaint)
            // 与本组同一用户坐标系，再旋 +60° 应用 SVG 的 underAtStart。
            canvas.rotate(60f, 512f, 512f)
            canvas.drawPath(innerMaskPath, innerMaskPaint)
            canvas.restore()
            canvas.restore()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val params = layoutParams as? WindowManager.LayoutParams ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPendingRetract()
                snapAnimator?.cancel()
                // 收边态一碰就恢复全显（立即生效，避免与拖动/动画互相抢位置）。
                // 这一下仍然算点击：抬起时直接开面板，不再要求先点一次展开球。
                if (retracted) restoreFull(animate = false)
                downRawX = event.rawX
                downRawY = event.rawY
                startLeft = params.x
                startTop = params.y
                draggedBeyondSlop = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (abs(dx) > slopPx || abs(dy) > slopPx) draggedBeyondSlop = true
                if (!draggedBeyondSlop) return true
                // 水平至少保住半个球（球心不出 [0, screenW]）；垂直全量夹在屏内。
                params.x = (startLeft + dx)
                    .coerceIn(-halfSize(), screenW() - halfSize())
                    .toInt()
                params.y = (startTop + dy).coerceIn(0f, (screenH() - ballSizePx).toFloat()).toInt()
                runCatching { windowManager.updateViewLayout(this, params) }
            }
            MotionEvent.ACTION_UP -> {
                if (draggedBeyondSlop) {
                    settleAfterDrag(params)
                } else {
                    performClick()
                    onBallClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> if (draggedBeyondSlop) settleAfterDrag(params)
        }
        return true
    }

    /**
     * 面板展开/收起：展开时暂停收边并恢复完整显示；收起后重新开始 3 秒空闲计时。
     * 球的显隐由控制器负责（展开时整颗隐藏），本类仅维护显示状态。
     */
    fun setExpanded(expanded: Boolean) {
        this.expanded = expanded
        cancelPendingRetract()
        if (expanded) {
            if (retracted) restoreFull(animate = false)
        } else {
            scheduleRetract()
        }
    }

    /** 松手落定：贴边则滑入收边态，否则停在原位并在空闲后自动收边。 */
    private fun settleAfterDrag(params: WindowManager.LayoutParams) {
        val centerX = params.x + halfSize()
        val result = BallSnapPolicy.settlePosition(
            x = centerX,
            edgeInset = edgeInsetPx,
            screenW = screenW(),
            radius = halfSize(),
        )
        if (result.retracted) {
            fullCenterX = centerX
            animateTo(
                targetLeft = result.centerX - halfSize(),
                targetAlpha = BallSnapPolicy.RETRACTED_ALPHA,
                targetScale = BallSnapPolicy.RETRACTED_SCALE,
            ) { retracted = true }
        } else {
            retracted = false
            scheduleRetract()
        }
    }

    /** 空闲到期：滑向最近的水平缘，只露 1/4。 */
    private fun animateRetract() {
        val params = layoutParams as? WindowManager.LayoutParams ?: return
        if (retracted || expanded) return
        val centerX = params.x + halfSize()
        fullCenterX = centerX
        val leftEdge = BallSnapPolicy.nearestLeft(centerX, screenW())
        val targetCenter = BallSnapPolicy.retractedCenterX(leftEdge, screenW(), halfSize())
        animateTo(
            targetLeft = targetCenter - halfSize(),
            targetAlpha = BallSnapPolicy.RETRACTED_ALPHA,
            targetScale = BallSnapPolicy.RETRACTED_SCALE,
        ) { retracted = true }
    }

    /** 收边态恢复完整显示：回到收边前的球心，不瞬跳。 */
    private fun restoreFull(animate: Boolean) {
        val params = layoutParams as? WindowManager.LayoutParams ?: return
        val center = if (fullCenterX.isNaN()) params.x + halfSize() else fullCenterX
        val targetLeft = center - halfSize()
        if (!animate) {
            params.x = targetLeft.toInt()
            alpha = 1f
            scaleX = 1f
            scaleY = 1f
            runCatching { windowManager.updateViewLayout(this, params) }
            retracted = false
            // 瞬时复位后必须重新开始空闲计时，否则球会一直全显、再也不收边。
            scheduleRetract()
            return
        }
        animateTo(targetLeft, targetAlpha = 1f, targetScale = 1f) {
            retracted = false
            scheduleRetract()
        }
    }

    private fun animateTo(
        targetLeft: Float,
        targetAlpha: Float,
        targetScale: Float,
        onEnd: () -> Unit,
    ) {
        val params = layoutParams as? WindowManager.LayoutParams ?: return
        val fromLeft = params.x.toFloat()
        val fromAlpha = alpha
        val fromScale = scaleX
        snapAnimator?.cancel()
        val animator = ValueAnimator.ofFloat(0f, 1f)
        animator.duration = SNAP_ANIM_MS
        animator.interpolator = DecelerateInterpolator()
        animator.addUpdateListener { anim ->
            val t = anim.animatedValue as Float
            val lp = layoutParams as? WindowManager.LayoutParams ?: return@addUpdateListener
            lp.x = (fromLeft + (targetLeft - fromLeft) * t).toInt()
            alpha = fromAlpha + (targetAlpha - fromAlpha) * t
            val scale = fromScale + (targetScale - fromScale) * t
            scaleX = scale
            scaleY = scale
            runCatching { windowManager.updateViewLayout(this@FloatingBallView, lp) }
        }
        // cancel() 会同步回调 onAnimationEnd；被新动画/触摸打断时不能再提交旧终态，
        // 否则会把 retracted 翻成 true —— 下一次按下就会被当成"收边恢复"吞掉。
        var cancelled = false
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: android.animation.Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: android.animation.Animator) {
                if (!cancelled) onEnd()
            }
        })
        snapAnimator = animator
        animator.start()
    }

    private fun scheduleRetract() {
        removeCallbacks(retractWhenIdle)
        postDelayed(retractWhenIdle, idleMs)
    }

    private fun cancelPendingRetract() {
        removeCallbacks(retractWhenIdle)
    }

    /** 摘球前由控制器调用：叫停在途动画（ValueAnimator 抓着已卸下的视图会持续重绘）。 */
    fun cancelAnimation() {
        cancelPendingRetract()
        snapAnimator?.cancel()
        snapAnimator = null
    }

    private fun halfSize(): Float = ballSizePx / 2f

    private fun screenW(): Float = OverlayScreen.width(context).toFloat()

    private fun screenH(): Float = OverlayScreen.height(context).toFloat()

    private val slopPx: Float by lazy {
        ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    }

    private fun strokePaint(lineColor: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        color = lineColor
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private companion object {
        /** 球体直径约 48dp。 */
        const val BALL_SIZE_DP = 48f

        /** 外圈描边线宽：约 2dp。 */
        const val STROKE_DP = 2f

        /** 内部六段纹样线宽：约 0.5dp，明显细于外圈。 */
        const val INNER_STROKE_DP = 0.5f

        /** 贴边吸附阈值：球心距缘小于该值即吸附（与页内悬浮球 24dp 口径一致）。 */
        const val EDGE_INSET_DP = 24f

        /** 吸附/收边过渡短动画：220ms。 */
        const val SNAP_ANIM_MS = 220L

        /** 空闲自动收边的等待：3 秒（与页内球一致）。 */
        const val IDLE_RETRACT_MS = 3_000L

        /** 深色线（浅底可见）/ 浅色线（深底可见）：灰阶，无彩色（ARGB 超 Int 正域，toInt 落成负值）。 */
        val DARK_LINE_COLOR = 0xAA242424.toInt()
        val LIGHT_LINE_COLOR = 0xE6F5F5F5.toInt()

        /** 单段 petal 路径（1024 单位视图）。 */
        const val INNER_PETAL_PATH =
            "M 309.76 401.93 A 344 344 0 0 0 714.24 401.93 A 104 104 0 0 0 591.96 233.67 " +
                "A 136 136 0 0 1 432.04 233.67 A 104 104 0 0 0 309.76 401.93 Z"

        /** 同一 1024 单位视图的 mask 弧：起始段交叠处用粗弧擦除。 */
        const val INNER_MASK_PATH = "M370.9 317.8 A240 240 0 0 0 653.1 317.8"
    }
}
