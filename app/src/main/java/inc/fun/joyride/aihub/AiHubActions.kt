package inc.`fun`.joyride.aihub

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import inc.`fun`.joyride.skydive.SkydiveEditor
import inc.`fun`.joyride.skydive.SkydiveWindows
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Executes one JSON command from the AI Team Hub with the app's AccessibilityService.
 *
 * Supported actions: tap, long_press, swipe, scroll, back, home, recents, notifications,
 * open_app, type, screenshot, get_state. Every action answers exactly once with a JSON object
 * containing `ok` and either result fields or `error`.
 *
 * tap, long_press, swipe and scroll also ask [AiHubCursor] to draw a cursor on the screen so the
 * person holding the phone can see where the hub is touching. The cursor never runs for a finger
 * touch by the user, and a cursor failure never blocks the gesture.
 */
object AiHubActions {
    private val main = Handler(Looper.getMainLooper())

    fun execute(ax: SkydiveWindows, command: JSONObject, done: (JSONObject) -> Unit) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { execute(ax, command, done) }
            return
        }
        val action = command.optString("action").trim().lowercase()
        var answered = false
        val reply: (JSONObject) -> Unit = { result ->
            if (!answered) {
                answered = true
                done(result)
            }
        }
        try {
            when (action) {
                "tap" -> tap(ax, command, 45L, reply)
                "long_press" -> tap(ax, command, command.optLong("duration_ms", 650L).coerceIn(300L, 3000L), reply, longPress = true)
                "swipe" -> swipe(ax, command, reply)
                "scroll" -> scroll(ax, command, reply)
                "back" -> global(ax, AccessibilityService.GLOBAL_ACTION_BACK, reply)
                "home" -> global(ax, AccessibilityService.GLOBAL_ACTION_HOME, reply)
                "recents" -> global(ax, AccessibilityService.GLOBAL_ACTION_RECENTS, reply)
                "notifications" -> global(ax, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, reply)
                "open_app" -> openApp(ax, command, reply)
                "type" -> type(ax, command, reply)
                "screenshot" -> screenshot(ax, command, reply)
                "get_state" -> ok(reply, JSONObject().put("state", AiHubState.build(ax)))
                else -> fail(reply, "unknown_action")
            }
        } catch (e: Exception) {
            fail(reply, "exception:" + e.javaClass.simpleName)
        }
    }

    private fun ok(reply: (JSONObject) -> Unit, extra: JSONObject = JSONObject()) {
        val out = JSONObject().put("ok", true)
        extra.keys().forEach { key -> out.put(key, extra.get(key)) }
        reply(out)
    }

    private fun fail(reply: (JSONObject) -> Unit, error: String) {
        reply(JSONObject().put("ok", false).put("error", error))
    }

    private fun tap(ax: SkydiveWindows, command: JSONObject, durationMs: Long, reply: (JSONObject) -> Unit,
                    longPress: Boolean = false) {
        val x = command.optDouble("x", Double.NaN)
        val y = command.optDouble("y", Double.NaN)
        if (!x.isFinite() || !y.isFinite()) return fail(reply, "invalid_coordinates")
        if (!inside(ax, x, y)) return fail(reply, "coordinates_outside_screen")
        AiHubCursor.tap(ax, x.toFloat(), y.toFloat(), durationMs, longPress)
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        gesture(ax, StrokeDescription(path, 0, durationMs), reply)
    }

    private fun swipe(ax: SkydiveWindows, command: JSONObject, reply: (JSONObject) -> Unit) {
        val x1 = command.optDouble("x1", command.optDouble("from_x", Double.NaN))
        val y1 = command.optDouble("y1", command.optDouble("from_y", Double.NaN))
        val x2 = command.optDouble("x2", command.optDouble("to_x", Double.NaN))
        val y2 = command.optDouble("y2", command.optDouble("to_y", Double.NaN))
        if (!x1.isFinite() || !y1.isFinite() || !x2.isFinite() || !y2.isFinite())
            return fail(reply, "invalid_coordinates")
        if (!inside(ax, x1, y1) || !inside(ax, x2, y2)) return fail(reply, "coordinates_outside_screen")
        val duration = command.optLong("duration_ms", 300L).coerceIn(50L, 5000L)
        AiHubCursor.path(ax, x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration)
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        gesture(ax, StrokeDescription(path, 0, duration), reply)
    }

    /**
     * Scrolls the page. `direction` names where the content goes: "down" shows lower content
     * (the finger swipes toward the top of the screen) and "up" shows earlier content.
     */
    private fun scroll(ax: SkydiveWindows, command: JSONObject, reply: (JSONObject) -> Unit) {
        val metrics = ax.resources.displayMetrics
        val w = metrics.widthPixels.toFloat()
        val h = metrics.heightPixels.toFloat()
        val direction = command.optString("direction", "down").trim().lowercase()
        val fraction = command.optDouble("fraction", 0.5).takeIf { it.isFinite() }?.coerceIn(0.1, 0.85) ?: 0.5
        val cx = command.optDouble("x", w / 2.0).takeIf { it.isFinite() }?.toFloat() ?: (w / 2f)
        val cy = command.optDouble("y", h / 2.0).takeIf { it.isFinite() }?.toFloat() ?: (h / 2f)
        val dx = w * fraction.toFloat() / 2f
        val dy = h * fraction.toFloat() / 2f
        val (sx, sy, ex, ey) = when (direction) {
            "down" -> Quad(cx, cy + dy, cx, cy - dy)
            "up" -> Quad(cx, cy - dy, cx, cy + dy)
            "left" -> Quad(cx + dx, cy, cx - dx, cy)
            "right" -> Quad(cx - dx, cy, cx + dx, cy)
            else -> return fail(reply, "invalid_direction")
        }
        val x1 = sx.coerceIn(2f, w - 3f)
        val y1 = sy.coerceIn(2f, h - 3f)
        val x2 = ex.coerceIn(2f, w - 3f)
        val y2 = ey.coerceIn(2f, h - 3f)
        val duration = command.optLong("duration_ms", 350L).coerceIn(100L, 2000L)
        AiHubCursor.path(ax, x1, y1, x2, y2, duration)
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        gesture(ax, StrokeDescription(path, 0, duration), reply)
    }

    private data class Quad(val sx: Float, val sy: Float, val ex: Float, val ey: Float)

    private fun global(ax: SkydiveWindows, action: Int, reply: (JSONObject) -> Unit) {
        val performed = try { ax.performGlobalAction(action) } catch (_: Exception) { false }
        if (performed) ok(reply) else fail(reply, "global_action_failed")
    }

    private fun openApp(ax: SkydiveWindows, command: JSONObject, reply: (JSONObject) -> Unit) {
        val pkg = command.optString("package").trim().ifEmpty { command.optString("app").trim() }
        if (!pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))) return fail(reply, "invalid_package")
        val intent = try { ax.packageManager.getLaunchIntentForPackage(pkg) } catch (_: Exception) { null }
        if (intent == null) return fail(reply, "app_not_found")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val started = try {
            ax.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
        if (!started) return fail(reply, "launch_failed")
        ok(reply, JSONObject().put("package", pkg))
    }

    private fun type(ax: SkydiveWindows, command: JSONObject, reply: (JSONObject) -> Unit) {
        val text = command.optString("text", "")
        if (text.length > 8192) return fail(reply, "text_too_long")
        val clear = command.optBoolean("clear", false)
        val enter = command.optBoolean("enter", false)
        val node = ax.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: ax.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return fail(reply, "no_focused_field")
        if (!node.isEditable) return fail(reply, "not_editable")
        if (node.isPassword || SkydiveEditor.sensitive(node.inputType)) return fail(reply, "password_field_blocked")

        val existing = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        var selStart = minOf(node.textSelectionStart, node.textSelectionEnd)
        var selEnd = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (selStart < 0 || selStart > existing.length) selStart = existing.length
        if (selEnd < 0 || selEnd > existing.length) selEnd = existing.length
        if (selEnd < selStart) selEnd = selStart
        val start = if (clear) 0 else selStart
        val end = if (clear) existing.length else selEnd
        val expected = existing.substring(0, start) + text + existing.substring(end)

        var method = "accessibility"
        var applied = try {
            node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expected)
            })
        } catch (_: Exception) {
            false
        }
        if (!applied && Build.VERSION.SDK_INT >= 33) {
            // Some editors (WebView, Compose) reject ACTION_SET_TEXT. Try the active IME connection.
            val ime = ax.inputMethod
            val info = ime?.currentInputEditorInfo
            val connection = if (ime != null && ime.currentInputStarted && info != null &&
                info.packageName == node.packageName?.toString() && !SkydiveEditor.sensitive(info.inputType))
                ime.currentInputConnection else null
            if (connection != null) {
                try {
                    if (clear) {
                        connection.deleteSurroundingText(start, existing.length - end)
                    }
                    connection.commitText(text, 1, null)
                    method = "ime"
                    applied = true
                } catch (_: Exception) {
                    applied = false
                }
            }
        }
        if (!applied) return fail(reply, "type_failed")

        var enterOk = false
        if (enter) {
            enterOk = try {
                node.refresh()
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } catch (_: Exception) {
                false
            }
        }
        ok(reply, JSONObject()
            .put("method", method)
            .put("chars", text.length)
            .put("entered", enterOk))
    }

    private fun screenshot(ax: SkydiveWindows, command: JSONObject, reply: (JSONObject) -> Unit) {
        val quality = command.optInt("quality", 60).coerceIn(20, 95)
        val maxSide = command.optInt("max_side", 1080).coerceIn(320, 2400)
        try {
            ax.takeScreenshot(Display.DEFAULT_DISPLAY, ax.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        try {
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            val software = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            if (software == null) {
                                fail(reply, "screenshot_decode_failed")
                                return
                            }
                            val scaled = scale(software, maxSide)
                            val bytes = ByteArrayOutputStream().use { out ->
                                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                                out.toByteArray()
                            }
                            val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            ok(reply, JSONObject()
                                .put("mime", "image/jpeg")
                                .put("width", scaled.width)
                                .put("height", scaled.height)
                                .put("bytes", bytes.size)
                                .put("ts", System.currentTimeMillis())
                                .put("data", encoded))
                        } catch (_: Exception) {
                            fail(reply, "screenshot_encode_failed")
                        } finally {
                            try { buffer.close() } catch (_: Exception) {}
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        fail(reply, "screenshot_failed:$errorCode")
                    }
                })
        } catch (_: Exception) {
            fail(reply, "screenshot_unavailable")
        }
    }

    private fun scale(source: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= maxSide) return source
        val ratio = maxSide.toFloat() / longest
        val width = maxOf(1, (source.width * ratio).toInt())
        val height = maxOf(1, (source.height * ratio).toInt())
        return Bitmap.createScaledBitmap(source, width, height, true)
    }

    private fun inside(ax: SkydiveWindows, x: Double, y: Double): Boolean {
        val metrics = ax.resources.displayMetrics
        return x >= 0.0 && y >= 0.0 && x < metrics.widthPixels && y < metrics.heightPixels
    }

    private fun gesture(ax: SkydiveWindows, stroke: StrokeDescription, reply: (JSONObject) -> Unit) {
        val description = GestureDescription.Builder().addStroke(stroke).build()
        val accepted = try {
            ax.dispatchGesture(description, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) = ok(reply)
                override fun onCancelled(gestureDescription: GestureDescription) = fail(reply, "gesture_cancelled")
            }, main)
        } catch (_: Exception) {
            false
        }
        if (!accepted) fail(reply, "gesture_rejected")
    }
}
