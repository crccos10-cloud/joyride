# AI Team Hub mode (fork addition)

This fork keeps the original ChatGPT/Skydive flow intact and adds a second, user-configurable
backend: **AI Team Hub**. The phone connects out to a WebSocket endpoint that the user runs on
their own server, sends its accessibility UI tree, and executes small JSON commands with the
same `SkydiveWindows` AccessibilityService the Skydive mode already uses.

- The app is still MIT-licensed. Nothing in this fork is affiliated with OpenAI or fun.inc.
- **No server address, pairing token, password or private IP is compiled into the APK.** Both
  values are entered in the app's big-text "AI 팀 허브" screen and stored only in the app's
  private `SharedPreferences` (`aihub`).
- Only encrypted endpoints are accepted: `wss://...` (or `https://...`, mapped to `wss://`).
  Cleartext `ws://` / `http://` are refused and `android:usesCleartextTraffic` stays `false`.

## Using it on the phone

1. Install the debug APK from the GitHub Actions artifact (`joyride-aihub-debug-apk`). It shows
   up as **Joyride Dev** with the accessibility service **Joyride Controls (Dev)**.
2. Open the app → tap **"AI Team Hub로 시작 (ChatGPT 로그인 없이)"** on the sign-in screen
   (no ChatGPT account needed for this mode).
3. On the AI Team Hub screen:
   - tap **"접근성 권한 켜기"** and turn on **Joyride Controls (Dev)** in Android Settings;
   - enter the hub address (e.g. `wss://<hub-host>:9443/ws`) and the pairing token;
   - tap **"저장하고 연결"**.
   The big status box shows ● 연결됨 / ● 연결 중… / ● 재연결 중… / ● 연결 오류.

The connection lives inside the system-bound accessibility service, so it survives leaving the
app: the phone can be on any screen while the hub reads the UI tree and sends commands.

## Wire protocol

Transport: WebSocket over TLS. Auth header: `Authorization: Bearer <pairing-token>`.

### Phone → Hub

```json
{"type":"hello","role":"android-device","app":"joyride-aihub","version":"1.0","device":"Samsung SM-S911N","android":34,"ts":1767100000000}
```

```json
{"type":"state","ts":1767100000000,"screen":{"width":1080,"height":2340},"screen_on":true,
 "package":"com.android.settings","window_id":12,"window_type":1,
 "tree":{"i":0,"class":"FrameLayout","bounds":[0,0,1080,2340],"clickable":false,"children":[ ... ]}}
```

- The state tree is bounded: max depth 14, max 260 nodes, text clipped to 240 characters.
- Password fields never leave the phone (`"text":"••••"`, `"password":true`).
- State is pushed on connect, 350 ms after every command, and (throttled) on accessibility events.

```json
{"type":"result","id":"c-1","action":"tap","ok":true}
{"type":"result","id":"c-2","action":"screenshot","ok":true,"mime":"image/jpeg","width":720,"height":1560,"bytes":54123,"data":"/9j/4AAQ..."}
{"type":"result","id":"c-3","action":"type","ok":false,"error":"no_focused_field"}
```

### Hub → Phone

```json
{"type":"command","id":"c-1","action":"tap","x":540,"y":1200}
```

| action | fields | behaviour |
|---|---|---|
| `tap` | `x`, `y` (screen px) | dispatches a touch gesture |
| `long_press` | `x`, `y`, optional `duration_ms` (default 650) | long press gesture |
| `swipe` | `x1`,`y1`,`x2`,`y2`, optional `duration_ms` | straight swipe gesture |
| `scroll` | `direction` = `down`/`up`/`left`/`right` (where the content goes), optional `x`,`y`,`fraction` (default 0.5) | swipe from the anchor |
| `back` | — | `GLOBAL_ACTION_BACK` |
| `home` | — | `GLOBAL_ACTION_HOME` |
| `recents` | — | `GLOBAL_ACTION_RECENTS` |
| `notifications` | — | `GLOBAL_ACTION_NOTIFICATIONS` |
| `open_app` | `package` (e.g. `com.android.settings`) | launches the app's launcher activity |
| `type` | `text`, optional `clear` (default false), optional `enter` (default false) | edits the focused field; refuses password fields (`password_field_blocked`) |
| `screenshot` | optional `quality` (20–95, default 60), `max_side` (default 1080) | returns base64 JPEG via `AccessibilityService.takeScreenshot` |
| `get_state` | — | returns the current state object in `result.state` |

Other message types: `{"type":"ping"}` → `{"type":"pong"}`; `{"type":"request_state"}` returns
a `state` message; `{"type":"hello"}` returns the phone `hello`.

Errors are returned as `{"type":"result","id":"...","action":"...","ok":false,"error":"..."}`
with codes such as `unknown_action`, `invalid_coordinates`, `coordinates_outside_screen`,
`gesture_rejected`, `gesture_cancelled`, `invalid_direction`, `invalid_package`, `app_not_found`,
`launch_failed`, `no_focused_field`, `not_editable`, `password_field_blocked`, `type_failed`,
`screenshot_failed:<code>`, `accessibility_service_not_connected`.

## Safety notes

- The UI tree only contains what the AccessibilityService can see with `flagRetrieveInteractiveWindows`.
- The app's own UI (`inc.fun.joyride`) is included in the tree like any other window.
- Disconnecting from the app screen stops reconnect attempts until the user taps connect again
  or the accessibility service restarts.
- `wss://` is enforced; no plain-text fallback.
