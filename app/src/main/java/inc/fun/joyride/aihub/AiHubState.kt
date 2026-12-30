package inc.`fun`.joyride.aihub

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Serializes the current phone screen into a bounded JSON tree for the AI Team Hub.
 *
 * The tree is plain data: package name, screen size and accessibility nodes with their screen
 * bounds and flags. Password fields never leave the phone; their text is replaced with bullets.
 */
object AiHubState {
    private const val MAX_DEPTH = 14
    private const val MAX_NODES = 260
    private const val MAX_TEXT = 240

    fun build(ax: AccessibilityService): JSONObject {
        val metrics = ax.resources.displayMetrics
        val out = JSONObject()
        out.put("type", "state")
        out.put("ts", System.currentTimeMillis())
        out.put("screen", JSONObject().put("width", metrics.widthPixels).put("height", metrics.heightPixels))
        val power = ax.getSystemService(PowerManager::class.java)
        out.put("screen_on", power?.isInteractive == true)

        val windows = try { ax.windows } catch (_: Exception) { emptyList() }
        val focused = windows.firstOrNull { it.isFocused }
        val active = windows.firstOrNull { it.isActive && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val chosen = active ?: focused
        var root: AccessibilityNodeInfo? = try { chosen?.root } catch (_: Exception) { null }
        if (root == null) root = try { ax.rootInActiveWindow } catch (_: Exception) { null }

        val pkg = root?.packageName?.toString().orEmpty()
        out.put("package", pkg)
        if (chosen != null) {
            out.put("window_id", chosen.id)
            out.put("window_type", chosen.type)
        }
        if (root != null) {
            val counter = IntArray(1)
            val tree = node(root, 0, counter)
            if (tree != null) out.put("tree", tree)
        }
        return out
    }

    private fun node(node: AccessibilityNodeInfo, depth: Int, counter: IntArray): JSONObject? {
        if (counter[0] >= MAX_NODES) return null
        val index = counter[0]++
        val out = JSONObject()
        out.put("i", index)
        out.put("class", (node.className?.toString().orEmpty()).substringAfterLast('.'))
        node.viewIdResourceName?.let { id -> out.put("id", id.substringAfterLast('/')) }
        val password = node.isPassword
        if (password) {
            if (!node.text.isNullOrEmpty()) out.put("text", "••••")
        } else {
            node.text?.toString()?.takeIf { it.isNotEmpty() }?.let { out.put("text", clip(it)) }
            node.hintText?.toString()?.takeIf { it.isNotEmpty() }?.let { out.put("hint", clip(it)) }
        }
        node.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { out.put("desc", clip(it)) }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        out.put("bounds", JSONArray().put(rect.left).put(rect.top).put(rect.right).put(rect.bottom))
        out.put("clickable", node.isClickable)
        out.put("long_clickable", node.isLongClickable)
        out.put("scrollable", node.isScrollable)
        out.put("editable", node.isEditable)
        out.put("checkable", node.isCheckable)
        out.put("checked", node.isChecked)
        out.put("selected", node.isSelected)
        out.put("focused", node.isFocused)
        out.put("enabled", node.isEnabled)
        out.put("visible", node.isVisibleToUser)
        if (password) out.put("password", true)
        if (depth < MAX_DEPTH) {
            val children = JSONArray()
            for (i in 0 until node.childCount) {
                if (counter[0] >= MAX_NODES) {
                    out.put("truncated", true)
                    break
                }
                val child = try { node.getChild(i) } catch (_: Exception) { null } ?: continue
                val childJson = node(child, depth + 1, counter) ?: break
                children.put(childJson)
            }
            if (children.length() > 0) out.put("children", children)
        } else if (node.childCount > 0) {
            out.put("truncated", true)
        }
        return out
    }

    private fun clip(value: String): String {
        val flat = value.replace('\n', ' ').trim()
        return if (flat.length > MAX_TEXT) flat.take(MAX_TEXT) + "…" else flat
    }
}
