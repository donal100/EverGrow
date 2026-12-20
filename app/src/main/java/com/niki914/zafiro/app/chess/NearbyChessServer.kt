package com.niki914.zafiro.app.chess

import fi.iki.elonen.NanoHTTPD
import org.mozilla.javascript.Context
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal enum class NearbyTitle(val key: String, val title: String) {
    CHESS("chess", "Chess"), DRAUGHTS("draughts", "English draughts"),
    CONNECT4("connect4", "Connect 4"), SCHOTTEN("schotten", "Schotten Totten"),
}

internal class NearbyGame(
    source: String, val title: NearbyTitle = NearbyTitle.CHESS, val stoneSprite: ByteArray? = null,
) {
    val white = UUID.randomUUID().toString()
    val black = UUID.randomUUID().toString()
    val together = UUID.randomUUID().toString()
    private val scope: Scriptable
    private val dispatch: Function
    init {
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            scope = cx.initSafeStandardObjects()
            cx.evaluateString(scope, source, "chess.js", 1, null)
            dispatch = if (title != NearbyTitle.CHESS) {
                cx.evaluateString(scope, "makeNearbyRules('${title.key}')", "nearby-game", 1, null) as Function
            } else cx.evaluateString(scope, """
                (function () {
                  var board = new Chess(), rev = 0, last = null;
                  return function (side, op, expected, uci) {
                    var error = null;
                    if (op === 'new') {
                      if (rev !== expected) error = 'Board changed. Try again.';
                      else { board.reset(); ++rev; last = null; }
                    } else if (op === 'move') {
                      if (rev !== expected) error = 'Board changed. Try again.';
                      else if (board.game_over()) error = 'Game over.';
                      else if (side !== 'both' && side !== board.turn()) error = 'Not your turn.';
                      else {
                        var move = {from:uci.slice(0,2), to:uci.slice(2,4)};
                        if (uci.length === 5) move.promotion = uci[4];
                        var played = board.move(move);
                        if (!played) error = 'Illegal move.';
                        else { last = uci; ++rev; }
                      }
                    }
                    var result = board.in_checkmate() ? (board.turn() === 'w' ? 'Black wins by checkmate' : 'White wins by checkmate') :
                       board.in_stalemate() ? 'Draw by stalemate' : board.in_threefold_repetition() ? 'Draw by repetition' :
                       board.insufficient_material() ? 'Draw by insufficient material' : board.in_draw() ? 'Draw by 50-move rule' : null;
                    var legal = [];
                    if (!result && (side === 'both' || side === board.turn())) {
                      legal = board.moves({verbose:true}).map(function(m){return m.from+m.to+(m.promotion || '');});
                    }
                    return JSON.stringify({fen:board.fen(), rev:rev, last:last, side:side, turn:board.turn(),
                       check:board.in_check(), result:result, legal:legal, error:error});
                  };
                })()
            """.trimIndent(), "nearby-rules", 1, null) as Function
        } finally { Context.exit() }
    }
    @Synchronized fun state(side: String, op: String, rev: Int = -1, move: String = ""): String {
        val cx = Context.enter()
        try {
            cx.optimizationLevel = -1
            return Context.toString(dispatch.call(cx, scope, scope, arrayOf<Any>(side, op, rev, move)))
        } finally { Context.exit() }
    }
}

internal class NearbyChessServer(
    private val address: String, private val game: NearbyGame, private val guest: Boolean,
    private val assets: Map<String, Pair<String, String>>,
) : NanoHTTPD(address, 0) {
    // Refuse excess connections instead of creating unbounded threads on a shared radio.
    private val pool = ThreadPoolExecutor(8, 8, 15, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(8))
    private val clients = mutableSetOf<ClientHandler>()
    private var closed = false
    init {
        setAsyncRunner(object : AsyncRunner {
            override fun exec(client: ClientHandler) {
                synchronized(clients) {
                    if (closed) { client.close(); return }
                    clients.add(client)
                    try { pool.execute(client) } catch (_: RejectedExecutionException) {
                        clients.remove(client); client.close()
                    }
                }
            }
            override fun closed(client: ClientHandler) { synchronized(clients) { clients.remove(client) } }
            override fun closeAll() {
                val active = synchronized(clients) { closed = true; clients.toList().also { clients.clear() } }
                active.forEach { it.close() }
                pool.shutdownNow()
            }
        })
    }
    private val MOVE = Regex("[a-z0-9-]{1,16}")
    val origin get() = "http://$address:$listeningPort"
    fun link(token: String) = "$origin/$token/"
    private fun reply(status: Response.Status, mime: String, data: String): Response =
        secure(newFixedLengthResponse(status, mime, data))

    private fun secure(response: Response): Response = response.apply {
            addHeader("Cache-Control", "no-store")
            addHeader("Referrer-Policy", "no-referrer")
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
            closeConnection(true)
        }
    override fun serve(session: IHTTPSession): Response {
        fun missing() = reply(Response.Status.NOT_FOUND, "text/plain", "Game not found")
        if (session.headers["host"] != "$address:$listeningPort") return missing()
        val parts = session.uri.split('/')
        if (parts.size != 3) return missing()
        val side = when {
            guest && parts[1] == game.black -> "b"
            !guest && parts[1] == game.white -> "w"
            !guest && parts[1] == game.together -> "both"
            else -> return missing()
        }
        val route = parts[2]
        if (session.method == Method.GET) {
            if (route == "stones.png") {
                val png = game.stoneSprite ?: return missing()
                return secure(newFixedLengthResponse(Response.Status.OK, "image/png", png.inputStream(), png.size.toLong()))
            }
            if (route == "state") return reply(Response.Status.OK, "application/json", game.state(side, "state"))
            val (mime, body) = assets[route] ?: return missing()
            return reply(Response.Status.OK, mime, body)
        }
        val canMutate = when (route) {
            "move" -> true
            "new" -> side != "b"
            "reveal" -> side == "both" && game.title == NearbyTitle.SCHOTTEN
            else -> false
        }
        if (session.method != Method.POST || !canMutate) return missing()
        if (session.headers["x-nearby-chess"] != "1" || session.headers.containsKey("transfer-encoding") ||
            session.headers["content-length"] !in listOf(null, "0") ||
            session.headers["origin"]?.let { it != origin } == true) return missing()
        val args = session.parameters
        val rev = args["rev"]?.singleOrNull()?.toIntOrNull()?.takeIf { it >= 0 } ?: return missing()
        val move = args["uci"]?.singleOrNull().orEmpty()
        if (route == "move" && !MOVE.matches(move)) return missing()
        return reply(Response.Status.OK, "application/json", game.state(side, route, rev, move))
    }
}
