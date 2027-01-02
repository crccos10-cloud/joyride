package inc.`fun`.joyride.aihub

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import inc.`fun`.joyride.skydive.SkydiveWindows

/**
 * Touch cursor that shows on the phone screen only while the AI Team Hub is driving the phone.
 *
 * [AiHubActions] calls [tap] / [path] for hub-issued tap, long_press, swipe and scroll commands.
 * A finger touch by the user never reaches this object, so no cursor appears then.
 *
 * Drawing happens on a TYPE_ACCESSIBILITY_OVERLAY window of the running accessibility service,
 * which needs no SYSTEM_ALERT_WINDOW permission. Everything is wrapped in try/catch so that a
 * drawing failure can never block or delay the real input gesture.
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

/** Full-screen transparent overlay that paints the cursor and its ripple, then removes itself. */
private class CursorView(val service: SkydiveWindows) : View(service) {
    var attached = false
        private set

    private val d = resources.displayMetrics.density
    private val neon = 0xffff2d55.toInt()

    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * d
        color = Color.WHITE
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x66ffffff
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = neon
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

    private fun tapHoldEnd(m: TapMark) = if (m.longPress) m.holdMs + 120L else TAP_HOLD_MS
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
        val fade = if (elapsed <= holdEnd) 1f
        else (1f - (elapsed - holdEnd).toFloat() / (life - holdEnd).toFloat()).coerceIn(0f, 1f)

        drawRipple(canvas, m.x, m.y, elapsed, 0L, fade)
        if (!m.longPress) drawRipple(canvas, m.x, m.y, elapsed, 110L, fade)

        val press = if (m.longPress) {
            // Press-in over the first 120 ms, then a slow breathing hold.
            if (elapsed < 120L) 1.2f - 0.3f * (elapsed / 120f)
            else 0.9f + 0.03f * kotlin.math.sin((elapsed - 120L) / 140.0).toFloat()
        } else {
            when {
                elapsed < 90L -> 1.24f - 0.42f * (elapsed / 90f)
                elapsed < 220L -> 0.82f + 0.18f * ((elapsed - 90f) / 130f)
                else -> 1f
            }
        }
        val radius = (if (m.longPress) 13f else 11f) * d * press
        dot.color = neon
        dot.alpha = (255 * fade).toInt()
        canvas.drawCircle(m.x, m.y, radius, dot)
        edge.alpha = (255 * fade).toInt()
        canvas.drawCircle(m.x, m.y, radius, edge)
        shine.alpha = (110 * fade).toInt()
        canvas.drawCircle(m.x - radius * 0.28f, m.y - radius * 0.28f, radius * 0.32f, shine)

        if (m.longPress) {
            // Ring that widens while the finger stays down, so the hold is visible.
            val held = (elapsed.toFloat() / m.holdMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
            ring.color = neon
            ring.strokeWidth = 3.6f * d
            ring.alpha = (215 * fade).toInt()
            canvas.drawCircle(m.x, m.y, (17f + 9f * held) * d, ring)
        }
    }

    private fun drawRipple(canvas: Canvas, x: Float, y: Float, elapsed: Long, delay: Long, fade: Float) {
        val t = elapsed - delay
        if (t < 0L || t >= RIPPLE_MS) return
        val p = t.toFloat() / RIPPLE_MS
        val eased = 1f - (1f - p) * (1f - p) * (1f - p)
        ring.color = neon
        ring.strokeWidth = (4.2f - 2.0f * p) * d
        ring.alpha = ((1f - p) * 0.95f * fade * 255f).toInt().coerceIn(0, 255)
        canvas.drawCircle(x, y, (9f + 34f * eased) * d, ring)
    }

    private fun drawPath(canvas: Canvas, m: PathMark, now: Long) {
        val elapsed = (now - m.started).coerceAtLeast(0L)
        val duration = m.durationMs.coerceAtLeast(1L)
        val holdEnd = m.durationMs + PATH_HOLD_MS
        val life = pathLife(m)
        val fade = if (elapsed <= holdEnd) 1f
        else (1f - (elapsed - holdEnd).toFloat() / (life - holdEnd).toFloat()).coerceIn(0f, 1f)
        val progress = (elapsed.toFloat() / duration).coerceIn(0f, 1f)

        val hx = m.x1 + (m.x2 - m.x1) * progress
        val hy = m.y1 + (m.y2 - m.y1) * progress

        drawRipple(canvas, m.x1, m.y1, elapsed, 0L, fade)

        // Trail behind the moving cursor: a few brighter segments toward the head.
        val tail = (progress - 0.30f).coerceAtLeast(0f)
        val segments = 5
        trail.strokeWidth = 7f * d
        for (i in 0 until segments) {
            val a = tail + (progress - tail) * (i.toFloat() / segments)
            val b = tail + (progress - tail) * ((i + 1).toFloat() / segments)
            if (b <= a) continue
            val ax = m.x1 + (m.x2 - m.x1) * a
            val ay = m.y1 + (m.y2 - m.y1) * a
            val bx = m.x1 + (m.x2 - m.x1) * b
            val by = m.y1 + (m.y2 - m.y1) * b
            trail.alpha = ((0.10f + 0.42f * ((i + 1).toFloat() / segments)) * fade * 255f)
                .toInt().coerceIn(0, 255)
            canvas.drawLine(ax, ay, bx, by, trail)
        }

        val radius = 10.5f * d
        dot.color = neon
        dot.alpha = (255 * fade).toInt()
        canvas.drawCircle(hx, hy, radius, dot)
        edge.alpha = (255 * fade).toInt()
        canvas.drawCircle(hx, hy, radius, edge)
        shine.alpha = (110 * fade).toInt()
        canvas.drawCircle(hx - radius * 0.28f, hy - radius * 0.28f, radius * 0.32f, shine)
    }

    private companion object {
        const val RIPPLE_MS = 550L
        const val TAP_HOLD_MS = 560L
        const val TAP_FADE_MS = 300L
        const val LONG_FADE_MS = 420L
        const val PATH_HOLD_MS = 140L
        const val PATH_FADE_MS = 400L
    }
}
