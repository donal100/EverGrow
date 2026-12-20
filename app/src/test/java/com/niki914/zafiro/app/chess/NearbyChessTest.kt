package com.niki914.zafiro.app.chess

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class NearbyChessTest {
    private fun game() = NearbyGame(checkNotNull(javaClass.getResource("/chess.js")).readText())

    @Test fun turnsIllegalMovesStaleRequestsAndMate() {
        val g = game()
        assertTrue(g.state("w", "state").contains("\"f2f3\""))
        assertTrue(g.state("b", "move", 0, "e7e5").contains("Not your turn"))
        assertTrue(g.state("w", "move", 0, "f2f5").contains("Illegal move"))
        assertTrue(g.state("w", "move", 0, "f2f3").contains("\"rev\":1"))
        assertTrue(g.state("b", "move", 0, "e7e5").contains("Board changed"))
        assertTrue(g.state("b", "move", 1, "e7e5").contains("\"rev\":2"))
        g.state("w", "move", 2, "g2g4")
        assertTrue(g.state("b", "move", 3, "d8h4").contains("Black wins by checkmate"))
        assertTrue(g.state("w", "new", 4).contains("\"rev\":5"))
        assertTrue(g.state("both", "move", 5, "e2e4").contains("\"rev\":6"))
        assertTrue(g.state("both", "move", 6, "e7e5").contains("\"rev\":7"))
    }

    @Test fun separateBrowsersSyncAndCannotImpersonateEachOther() {
        val g = game()
        val pages = mapOf("" to ("text/html" to "Nearby Chess"))
        val host = NearbyChessServer("127.0.0.1", g, false, pages)
        val guest = NearbyChessServer("127.0.0.1", g, true, pages)
        host.start(2500, true)
        try {
            guest.start(2500, true)
            fun request(url: String, post: Boolean = false, header: Boolean = true): Pair<Int, String> {
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 2500; c.readTimeout = 2500
                    if (post) { c.requestMethod = "POST"; if (header) c.setRequestProperty("X-Nearby-Chess", "1") }
                    val code = c.responseCode
                    return code to (if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else "")
                } finally { c.disconnect() }
            }
            val w = host.link(g.white); val b = guest.link(g.black)
            assertEquals(200 to "Nearby Chess", request(w))
            assertEquals(200 to "Nearby Chess", request(b))
            assertEquals(404, request(guest.link(g.white)+"state").first)
            assertEquals(404, request(host.link(g.black)+"state").first)
            assertEquals(404, request(b+"new?rev=0", true).first)
            assertEquals(404, request(w+"move?rev=0&uci=e2e4", true, false).first)
            assertTrue(request(w+"move?rev=0&uci=e2e4", true).second.contains("\"rev\":1"))
            assertTrue(request(b+"state").second.contains("\"last\":\"e2e4\""))
            assertTrue(request(b+"move?rev=1&uci=c7c5", true).second.contains("\"rev\":2"))
            assertTrue(request(w+"state").second.contains("\"last\":\"c7c5\""))
        } finally { guest.stop(); host.stop() }
    }
}
