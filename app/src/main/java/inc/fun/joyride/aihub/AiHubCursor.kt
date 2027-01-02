package inc.`fun`.joyride.aihub

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import inc.`fun`.joyride.skydive.SkydiveWindows
import kotlin.math.hypot
import kotlin.math.min

/**
 * Touch cursor that shows on the phone screen only while the AI Team Hub is driving the phone.
 *
 * [AiHubActions] calls [tap] / [path] for hub-issued tap, long_press, swipe and scroll commands.
 * A finger touch by the user never reaches this object, so no cursor appears then.
 *
 * Drawing happens on a TYPE_ACCESSIBILITY_OVERLAY window of the running accessibility service,
 * which needs no SYSTEM_ALERT_WINDOW permission. Everything is wrapped in try/catch so that a
 * drawing failure can never block or delay the real input gesture.
 *
 * The cursor is a slim white mouse-arrow pointer (dark charcoal outline, soft shadow) whose tip
 * sits exactly on the touched coordinate.
 */
internal object AiHubCursor {
    private var view: CursorView? = null

    fun tap(ax: SkydiveWindows, x: Float, y: Float, holdMs: Long, longPress: Boolean) {
        try {
            overlay(ax).addTap(x, y, holdMs, longPress)
        } catch (_: Throwable) {
            // The cursor is cosmetic: never let it break a hub command.
        }
    }

    fun path(ax: SkydiveWindows, x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        try {
            overlay(ax).addPath(x1, y1, x2, y2, durationMs)
        } catch (_: Throwable) {
        }
    }

    /** Called when the accessibility service unbinds so no overlay outlives it. */
    fun detach() {
        try {
            val current = view ?: return
            view = null
            current.release()
        } catch (_: Throwable) {
        }
    }

    private fun overlay(ax: SkydiveWindows): CursorView {
        val current = view
        if (current != null && current.service === ax && current.attached) return current
        if (current != null) {
            view = null
            current.release()
        }
        val created = CursorView(ax)
        created.attach()
        view = created
        return created
    }
}

/** Full-screen transparent overlay that paints the pointer and its feedback, then removes itself. */
private class CursorView(val service: SkydiveWindows) : View(service) {
    var attached = false
        private set

    private val d = resources.displayMetrics.density
    private val arrow = buildArrowPath(d)
    private val arcBox = RectF()

    // Pure white pointer body with a soft shadow so it reads on light backgrounds too.
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = WHITE
        setShadowLayer(3.0f * d, 0f, 1.2f * d, 0x66000000.toInt())
    }
    // Thin charcoal outline: keeps the white arrow visible on white screens.
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = CHARCOAL
        strokeWidth = 1.3f * d
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    // Subtle two-tone feedback (thin charcoal line + thin white line) for ripple, ring and trail.
    private val darkLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = CHARCOAL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val lightLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = WHITE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private class TapMark(val x: Float, val y: Float, val started: Long, val holdMs: Long, val longPress: Boolean)
    private class PathMark(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val started: Long, val durationMs: Long)

    private val taps = ArrayList<TapMark>(4)
    private val paths = ArrayList<PathMark>(4)
    private var ticking = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false
        isFocusable = false
    }

    fun attach() {
        if (attached) return
        val wm = service.getSystemService(WindowManager::class.java) ?: error("no_window_manager")
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "Joyride AI Hub cursor"
        }
        wm.addView(this, params)
        attached = true
    }

    fun release() {
        if (!attached) return
        attached = false
        ticking = false
        removeCallbacks(tick)
        try {
            service.getSystemService(WindowManager::class.java)?.removeViewImmediate(this)
        } catch (_: Throwable) {
        }
    }

    fun addTap(x: Float, y: Float, holdMs: Long, longPress: Boolean) {
        if (!attached) return
        if (taps.size >= 6) taps.removeAt(0)
        taps.add(TapMark(x, y, SystemClock.uptimeMillis(), holdMs, longPress))
        startTicking()
    }

    fun addPath(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        if (!attached) return
        if (paths.size >= 6) paths.removeAt(0)
        paths.add(PathMark(x1, y1, x2, y2, SystemClock.uptimeMillis(), durationMs))
        startTicking()
    }

    private fun startTicking() {
        invalidate()
        if (ticking) return
        ticking = true
        postOnAnimation(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!attached) {
                ticking = false
                return
            }
            val now = SystemClock.uptimeMillis()
            taps.removeAll { now - it.started >= tapLife(it) }
            paths.removeAll { now - it.started >= pathLife(it) }
            invalidate()
            if (taps.isNotEmpty() || paths.isNotEmpty()) {
                postOnAnimation(this)
            } else {
                ticking = false
                release()
            }
        }
    }

    private fun tapHoldEnd(m: TapMark) = if (m.longPress) m.holdMs else TAP_HOLD_MS
    private fun tapLife(m: TapMark) = tapHoldEnd(m) + if (m.longPress) LONG_FADE_MS else TAP_FADE_MS
    private fun pathLife(m: PathMark) = m.durationMs + PATH_HOLD_MS + PATH_FADE_MS

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        for (m in taps) drawTap(canvas, m, now)
        for (m in paths) drawPath(canvas, m, now)
    }

    private fun drawTap(canvas: Canvas, m: TapMark, now: Long) {
        val elapsed = (now - m.started).coerceAtLeast(0L)
        val holdEnd = tapHoldEnd(m)
        val life = tapLife(m)
        val fadeMs = (life - holdEnd).toFloat().coerceAtLeast(1f)
        val fade = if (elapsed <= holdEnd) 1f
        else (1f - (elapsed - holdEnd) / fadeMs).coerceIn(0f, 1f)

        if (m.longPress) {
            // Thin progress ring around the press point, shown while the finger stays down.
            drawHoldRing(canvas, m.x, m.y, elapsed, m.holdMs, fade)
        } else {
            // One thin, quiet ripple at the moment the tap lands.
            drawRipple(canvas, m.x, m.y, elapsed, fade)
        }

        val press = when {
            m.longPress -> when {
                elapsed < PRESS_IN_MS -> 1f - (1f - LONG_PRESS_SCALE) * (elapsed / PRESS_IN_MS.toFloat())
                elapsed <= holdEnd -> LONG_PRESS_SCALE
                else -> LONG_PRESS_SCALE + (1f - LONG_PRESS_SCALE) * (1f - fade)
            }
            elapsed < 70L -> 1f - (1f - TAP_PRESS_SCALE) * (elapsed / 70f)
            elapsed < 200L -> TAP_PRESS_SCALE + (1f - TAP_PRESS_SCALE) * ((elapsed - 70f) / 130f)
            else -> 1f
        }

        drawArrow(canvas, m.x, m.y, press, fade)
    }

    private fun drawHoldRing(canvas: Canvas, x: Float, y: Float, elapsed: Long, holdMs: Long, fade: Float) {
        val held = (elapsed.toFloat() / holdMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        val radius = HOLD_RING_RADIUS * d

        darkLine.strokeWidth = 2.4f * d
        darkLine.alpha = (255f * 0.22f * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, radius, darkLine)
        lightLine.strokeWidth = 1.3f * d
        lightLine.alpha = (255f * 0.18f * fade).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, radius, lightLine)

        if (held <= 0f) return
        arcBox.set(x - radius, y - radius, x + radius, y + radius)
        val sweep = 360f * held
        darkLine.strokeWidth = 2.4f * d
        darkLine.alpha = (255f * 0.45f * fade).toInt().coerceIn(0, 255)
        canvas.drawArc(arcBox, -90f, sweep, false, darkLine)
        lightLine.strokeWidth = 1.35f * d
        lightLine.alpha = (255f * 0.92f * fade).toInt().coerceIn(0, 255)
        canvas.drawArc(arcBox, -90f, sweep, false, lightLine)
    }

    private fun drawRipple(canvas: Canvas, x: Float, y: Float, elapsed: Long, fade: Float) {
        if (elapsed >= RIPPLE_MS) return
        val p = elapsed.toFloat() / RIPPLE_MS
        val eased = 1f - (1f - p) * (1f - p) * (1f - p)
        val radius = (6.5f + 15.5f * eased) * d
        val a = (1f - p) * fade
        darkLine.strokeWidth = 2.2f * d
        darkLine.alpha = (255f * 0.24f * a).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, radius, darkLine)
        lightLine.strokeWidth = 1.2f * d
        lightLine.alpha = (255f * 0.72f * a).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, radius, lightLine)
    }

    private fun drawPath(canvas: Canvas, m: PathMark, now: Long) {
        val elapsed = (now - m.started).coerceAtLeast(0L)
        val duration = m.durationMs.coerceAtLeast(1L)
        val holdEnd = m.durationMs + PATH_HOLD_MS
        val fadeMs = PATH_FADE_MS.toFloat()
        val fade = if (elapsed <= holdEnd) 1f
        else (1f - (elapsed - holdEnd) / fadeMs).coerceIn(0f, 1f)

        val raw = (elapsed.toFloat() / duration).coerceIn(0f, 1f)
        val eased = raw * raw * (3f - 2f * raw)
        val hx = m.x1 + (m.x2 - m.x1) * eased
        val hy = m.y1 + (m.y2 - m.y1) * eased

        // Very thin translucent trail left behind the moving pointer.
        val dx = hx - m.x1
        val dy = hy - m.y1
        if (dx * dx + dy * dy > 1f) {
            darkLine.strokeWidth = 4.0f * d
            darkLine.alpha = (255f * 0.20f * fade).toInt().coerceIn(0, 255)
            canvas.drawLine(m.x1, m.y1, hx, hy, darkLine)
            lightLine.strokeWidth = 2.5f * d
            lightLine.alpha = (255f * 0.62f * fade).toInt().coerceIn(0, 255)
            canvas.drawLine(m.x1, m.y1, hx, hy, lightLine)
        }

        drawArrow(canvas, hx, hy, 1f, fade)
    }

    /** Draws the pointer with its tip (local 0,0) exactly at [x],[y]. */
    private fun drawArrow(canvas: Canvas, x: Float, y: Float, scale: Float, alpha: Float) {
        val a = (255f * alpha).toInt().coerceIn(0, 255)
        fill.alpha = a
        fill.setShadowLayer(3.0f * d, 0f, 1.2f * d, (SHADOW_ALPHA * a / 255) shl 24)
        ink.alpha = a
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        canvas.drawPath(arrow, fill)
        canvas.drawPath(arrow, ink)
        canvas.restore()
    }

    private companion object {
        const val WHITE = 0xffffffff.toInt()
        const val CHARCOAL = 0xff1a1a1f.toInt()
        const val SHADOW_ALPHA = 102 // 0x66, soft shadow under the pointer

        const val RIPPLE_MS = 420L
        const val TAP_HOLD_MS = 450L
        const val TAP_FADE_MS = 230L
        const val LONG_FADE_MS = 360L
        const val PATH_HOLD_MS = 170L
        const val PATH_FADE_MS = 340L
        const val PRESS_IN_MS = 90L
        const val TAP_PRESS_SCALE = 0.88f
        const val LONG_PRESS_SCALE = 0.90f
        const val HOLD_RING_RADIUS = 10.5f
    }
}

/**
 * Builds the slim arrow pointer path in pixels. Local origin (0,0) is the tip, which is left
 * sharp so the pointer points exactly at the touched coordinate; the other corners are slightly
 * rounded for a soft, modern finish. Overall size is about 13dp wide and 22dp tall.
 */
private fun buildArrowPath(d: Float): Path {
    val points = floatArrayOf(
        0f, 0f,          // tip
        0f, 19.6f,       // left edge base
        4.5f, 15.4f,     // inner notch (left of tail)
        7.6f, 22.0f,     // tail bottom-left
        10.1f, 20.9f,    // tail bottom-right
        6.9f, 14.6f,     // inner notch (right of tail)
        12.8f, 14.1f     // right wing
    )
    val radius = 1.15f * d
    val count = points.size / 2
    fun px(i: Int) = points[2 * (i % count)] * d
    fun py(i: Int) = points[2 * (i % count) + 1] * d

    val path = Path()
    path.moveTo(px(0), py(0))
    for (i in 1 until count) {
        val vx = px(i)
        val vy = py(i)
        val pxi = px(i - 1)
        val pyi = py(i - 1)
        val nxi = px((i + 1) % count)
        val nyi = py((i + 1) % count)
        val inLen = hypot(vx - pxi, vy - pyi)
        val outLen = hypot(nxi - vx, nyi - vy)
        if (inLen < 0.001f || outLen < 0.001f) {
            path.lineTo(vx, vy)
            continue
        }
        val rIn = min(radius, inLen * 0.45f)
        val rOut = min(radius, outLen * 0.45f)
        val ax = vx + (pxi - vx) / inLen * rIn
        val ay = vy + (pyi - vy) / inLen * rIn
        val bx = vx + (nxi - vx) / outLen * rOut
        val by = vy + (nyi - vy) / outLen * rOut
        path.lineTo(ax, ay)
        path.quadTo(vx, vy, bx, by)
    }
    path.close()
    return path
}
