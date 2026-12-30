package inc.`fun`.joyride.aihub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AiHubConfigTest {
    @Test fun acceptsWssAndHttpsAndAddsWebSocketPath() {
        assertEquals("wss://hub.example.ts.net:9443/ws",
            AiHubConfig.normalizeUrl("wss://hub.example.ts.net:9443"))
        assertEquals("wss://hub.example.ts.net:9443/ws",
            AiHubConfig.normalizeUrl("  https://hub.example.ts.net:9443/  "))
        assertEquals("wss://hub.example.ts.net/custom/path",
            AiHubConfig.normalizeUrl("wss://hub.example.ts.net/custom/path"))
    }

    @Test fun refusesCleartextAndGarbage() {
        assertNull(AiHubConfig.normalizeUrl("ws://hub.example.ts.net/ws"))
        assertNull(AiHubConfig.normalizeUrl("http://hub.example.ts.net/ws"))
        assertNull(AiHubConfig.normalizeUrl(""))
        assertNull(AiHubConfig.normalizeUrl("not a url"))
    }
}
