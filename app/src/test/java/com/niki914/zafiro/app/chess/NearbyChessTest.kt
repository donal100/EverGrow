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

    private fun rules(title: NearbyTitle) = NearbyGame(checkNotNull(javaClass.getResource("/games.js")).readText(), title)

    @Test fun connectFourRecognizesFourDirections() {
        val games = listOf(
            listOf(0,0,1,1,2,2,3), listOf(0,1,0,1,0,1,0),
            listOf(0,1,1,2,5,2,2,3,5,3,6,3,3), listOf(6,5,5,4,1,4,4,3,1,3,0,3,3),
        )
        games.forEach { moves ->
            val g = rules(NearbyTitle.CONNECT4)
            val states = moves.mapIndexed { rev, column -> g.state(if (rev % 2 == 0) "w" else "b", "move", rev, column.toString()) }
            assertTrue(states.all { it.contains("\"error\":null") })
            assertTrue(states.last().contains("\"result\":\"Red wins\""))
        }
    }

    @Test fun draughtsRequiresCaptures() {
        val g = rules(NearbyTitle.DRAUGHTS)
        g.state("w", "move", 0, "42-35")
        g.state("b", "move", 1, "21-28")
        assertTrue(g.state("w", "state").contains("\"legal\":[\"35-21\"]"))
        assertTrue(g.state("w", "move", 2, "35-26").contains("Illegal move"))
        assertTrue(g.state("w", "move", 2, "35-21").contains("\"last\":[35,21]"))
    }

    @Test fun schottenOnlyReturnsTheRequestingPlayersHand() {
        val g = rules(NearbyTitle.SCHOTTEN)
        fun hand(json: String) = Regex("\"hand\":\\[([^]]*)]").find(json)?.groupValues?.get(1)?.split(',')
        val white = g.state("w", "state")
        val black = g.state("b", "state")
        assertEquals(6, hand(white)?.size)
        assertEquals(6, hand(black)?.size)
        assertTrue(hand(white)!!.intersect(hand(black)!!.toSet()).isEmpty())
        assertNull(hand(g.state("both", "state")))
        assertEquals(hand(white), hand(g.state("both", "reveal", 0)))
        val card = hand(white)!!.first()
        val after = g.state("both", "move", 0, "play-$card-0")
        assertTrue(after.contains("\"turn\":\"b\""))
        assertTrue(after.contains("\"deckCount\":41"))
        assertNull(hand(after))
        assertEquals(6, hand(g.state("w", "state"))?.size)
        assertEquals(hand(black), hand(g.state("both", "reveal", 1)))
    }

}
