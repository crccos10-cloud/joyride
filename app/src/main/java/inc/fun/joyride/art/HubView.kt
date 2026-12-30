package inc.`fun`.joyride.art

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import inc.`fun`.joyride.aihub.AiHub
import inc.`fun`.joyride.aihub.AiHubConfig

/**
 * Large-text settings screen for the AI Team Hub mode:
 * hub URL + pairing token inputs, connection status and the accessibility shortcut.
 */
internal class HubView(
    context: Context,
    private val onConnect: (String, String) -> String?,
    private val onOpenAccessibility: () -> Unit,
    private val onDisconnect: () -> Unit,
) : LinearLayout(context) {
    private val ink = 0xffe6e6e6.toInt()
    private val muted = 0xffa1a1a6.toInt()

    private val heading = context.title("AI 팀 허브").apply { textSize = 26f }
    private val intro = context.label(
        "서울 허브(AI 팀)가 이 휴대폰 화면을 읽고 탭·입력·스크롤을 실행하도록 연결합니다.",
        18, muted
    )
    private val statusText = TextView(context).apply {
        textSize = 24f
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = Typeface.create(Typeface.DEFAULT, 700, false)
        minimumHeight = context.dp(72)
        setPadding(context.dp(12), context.dp(16), context.dp(12), context.dp(16))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(18).toFloat()
            setColor(0xff1c1c22.toInt())
        }
    }
    private val statusDetail = context.label("", 18, muted).apply { minimumHeight = context.dp(30) }
    private val accessStatus = context.label("", 20, ink, 700).apply { minimumHeight = context.dp(40) }
    private val accessButton = context.pill("접근성 권한 켜기", false) { onOpenAccessibility() }.apply {
        textSize = 22f
        minimumHeight = context.dp(68)
    }
    private val urlInput = field("wss://<허브 주소>/ws", false)
    private val tokenInput = field("페어링 토큰", true)
    private val showToken = CheckBox(context).apply {
        text = "토큰 보이게"
        textSize = 18f
        setTextColor(ink)
        buttonTintList = ColorStateList.valueOf(0xff67b3ff.toInt())
        minimumHeight = context.dp(48)
        setOnCheckedChangeListener { _, checked ->
            tokenInput.transformationMethod = if (checked) null else PasswordTransformationMethod.getInstance()
        }
    }
    private val connectButton = context.pill("저장하고 연결", true) { submit() }.apply {
        textSize = 22f
        minimumHeight = context.dp(68)
    }
    private val disconnectButton = context.pill("연결 끊기", false) { onDisconnect() }.apply {
        textSize = 20f
        minimumHeight = context.dp(64)
    }
    private val notice = context.label("", 18, muted).apply { minimumHeight = context.dp(28) }
    private val privacy = context.label(
        "주소와 토큰은 이 휴대폰 앱 안에만 저장됩니다. 앱(APK)에는 아무 비밀값도 들어 있지 않습니다.",
        16, muted
    )

    init {
        orientation = VERTICAL
        setPagePadding(context.dp(4))
        addView(heading, MATCH_PARENT, WRAP_CONTENT)
        addView(intro, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
        addView(statusText, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(16) })
        addView(statusDetail, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(6) })
        addView(accessStatus, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(14) })
        addView(accessButton, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
        addView(section("허브 주소 (wss:// 주소)"))
        addView(urlInput, MATCH_PARENT, WRAP_CONTENT)
        addView(section("페어링 토큰"))
        addView(tokenInput, MATCH_PARENT, WRAP_CONTENT)
        addView(showToken, MATCH_PARENT, WRAP_CONTENT)
        addView(connectButton, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })
        addView(disconnectButton, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(10) })
        addView(notice, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(8) })
        addView(privacy, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = context.dp(12) })

        val cfg = AiHubConfig(context)
        urlInput.setText(cfg.url)
        tokenInput.setText(cfg.token)
    }

    private fun section(words: String) = context.label(words, 19, ink, 700).apply {
        gravity = Gravity.START
        setPadding(0, context.dp(18), 0, context.dp(6))
    }

    private fun field(hint: String, secret: Boolean): EditText = EditText(context).apply {
        textSize = 20f
        this.hint = hint
        setHintTextColor(0xff8a8a91.toInt())
        setTextColor(ink)
        isSingleLine = true
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        if (secret) transformationMethod = PasswordTransformationMethod.getInstance()
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(14).toFloat()
            setColor(0xff1b1b20.toInt())
            setStroke(context.dp(2), 0xff3c3c46.toInt())
        }
        setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))
        minimumHeight = context.dp(66)
    }

    private fun submit() {
        val url = urlInput.text?.toString().orEmpty().trim()
        val token = tokenInput.text?.toString().orEmpty().trim()
        if (url.isEmpty()) {
            showNotice("허브 주소를 입력해 주세요.", true)
            return
        }
        if (token.isEmpty()) {
            showNotice("페어링 토큰을 입력해 주세요.", true)
            return
        }
        val error = onConnect(url, token)
        if (error != null) {
            showNotice(error, true)
            return
        }
        val saved = AiHubConfig(context).url
        if (saved.isNotEmpty()) urlInput.setText(saved)
        showNotice("저장했어요. 연결 상태를 확인하세요.", false)
    }

    private fun showNotice(message: String, error: Boolean) {
        notice.text = message
        notice.setTextColor(if (error) 0xffff8d7a.toInt() else 0xff7fe0a0.toInt())
    }

    fun render(status: AiHub.Status, controlsEnabled: Boolean) {
        val (label, color, detail) = when (status.state) {
            AiHub.Status.State.CONNECTED ->
                Triple("● 연결됨", 0xff5ee08a.toInt(), status.detail.ifBlank { "허브가 보낸 명령을 기다리고 있어요." })
            AiHub.Status.State.CONNECTING -> Triple("● 연결 중…", 0xffffc857.toInt(), status.detail)
            AiHub.Status.State.RETRYING -> Triple("● 재연결 중…", 0xffffc857.toInt(), status.detail)
            AiHub.Status.State.ERROR -> Triple("● 연결 오류", 0xffff7b6b.toInt(), status.detail)
            AiHub.Status.State.IDLE -> Triple("● 연결 안 됨", 0xffb0b0b5.toInt(), status.detail)
        }
        statusText.text = label
        statusText.setTextColor(color)
        statusDetail.text = when {
            !controlsEnabled -> "접근성 서비스(Joyride Controls)를 켜야 연결할 수 있어요. 아래 버튼을 누르세요."
            detail.isNotBlank() -> detail
            else -> ""
        }
        if (controlsEnabled) {
            accessStatus.text = "접근성 서비스: 켜짐 ✓"
            accessStatus.setTextColor(0xff7fe0a0.toInt())
            accessButton.text = "접근성 설정 열기"
        } else {
            accessStatus.text = "접근성 서비스: 꺼짐 ✗"
            accessStatus.setTextColor(0xffff8d7a.toInt())
            accessButton.text = "접근성 권한 켜기"
        }
        val active = status.state == AiHub.Status.State.CONNECTED ||
            status.state == AiHub.Status.State.CONNECTING ||
            status.state == AiHub.Status.State.RETRYING
        disconnectButton.isEnabled = active
        disconnectButton.alpha = if (active) 1f else .5f
    }
}
