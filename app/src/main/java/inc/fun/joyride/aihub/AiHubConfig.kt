package inc.`fun`.joyride.aihub

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Local-only settings for the AI Team Hub connection.
 *
 * Nothing here is compiled into the APK: the hub address and pairing token are entered by the
 * user in the app and kept in the app's private SharedPreferences. The app only accepts
 * encrypted endpoints (wss:// or https://, mapped to wss://).
 */
class AiHubConfig(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("aihub", Context.MODE_PRIVATE)

    var url: String
        get() = prefs.getString(KEY_URL, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_URL, value.trim()).apply() }

    var token: String
        get() = prefs.getString(KEY_TOKEN, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_TOKEN, value.trim()).apply() }

    /** "chatgpt" keeps the original Skydive flow; "hub" starts directly on the AI Team Hub page. */
    var mode: String
        get() = prefs.getString(KEY_MODE, MODE_CHATGPT).orEmpty()
        set(value) { prefs.edit().putString(KEY_MODE, value).apply() }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).apply() }

    val configured get() = url.isNotBlank()

    companion object {
        const val MODE_CHATGPT = "chatgpt"
        const val MODE_HUB = "hub"
        private const val KEY_URL = "url"
        private const val KEY_TOKEN = "token"
        private const val KEY_MODE = "mode"
        private const val KEY_ENABLED = "enabled"

        /**
         * Accepts wss:// or https:// (mapped to wss://) and appends /ws when no path is given.
         * Cleartext ws:// and plain http:// are refused on purpose.
         */
        fun normalizeUrl(raw: String): String? {
            val text = raw.trim()
            if (text.isEmpty()) return null
            val https = when {
                text.startsWith("wss://", ignoreCase = true) -> "https://" + text.substring(6)
                text.startsWith("https://", ignoreCase = true) -> "https://" + text.substring(8)
                else -> return null
            }
            val parsed = https.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps || parsed.host.isBlank()) return null
            val builder = parsed.newBuilder()
            if (parsed.encodedPath.isEmpty() || parsed.encodedPath == "/") builder.encodedPath("/ws")
            val normalized = builder.build()
            return "wss://" + normalized.toString().removePrefix("https://")
        }
    }
}
