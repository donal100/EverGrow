package com.niki914.zafiro.app.chess

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.niki914.zafiro.chat.agentic.python.PyRuntime
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/**
 * One screen for everything chess.
 *
 * Header: ◀ ▶ switch between the daily games where it is the user's move, ⟳ refetches the
 * list, tapping the title shows the list. Middle: the board of the selected game, tap a
 * piece and a destination to try a move — a simulation, nothing is sent to chess.com.
 * Back / Forward replay recorded positions; Engine plays for whoever is to move.
 * Why asks the coach about the last move whoever played it, Widget runs
 * the full analysis and repaints the home-screen widget.
 */
class ChessPickerActivity : Activity() {

    private lateinit var root: LinearLayout
    private lateinit var headerTitle: TextView
    private lateinit var holder: FrameLayout
    private lateinit var statusView: TextView
    private lateinit var coachModelView: TextView
    private lateinit var coachScroll: ScrollView
    private lateinit var coachView: TextView
    private lateinit var askInput: EditText
    private val ui = Handler(Looper.getMainLooper())

    private var busy = false
    private var resetting = false
    private var games: List<Game> = emptyList()
    private var index = 0
    private var showingList = false
    private var boardView: ChessBoardView? = null
    private var lastPayload: JSONObject? = null
    private var explainBusy = false
    private var simMe = "white"
    private val LLM_MODEL = "qwen"   // "kimi" also wired up in chess_llm_move.py
    private var checksView: TextView? = null
    private var checksOn = true
    private val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
    private var simFen = ""
    private val sims = HashMap<String, SimState>()
    /** Opponents seen so far — needed to find games that are waiting on them. */
    private val known = LinkedHashSet<String>()

    private data class Game(
        val id: String,
        val opponent: String,
        val colour: String,
        val plies: Int,
        val last: String,
        val waiting: Boolean = false,
    )

    private data class ForwardStep(val fen: String, val move: String)

    private data class ReplayAnchor(val historySize: Int, val moveCount: Int)

    private class SimState(
        var fen: String,
        val history: MutableList<String> = ArrayList(),
        /** "you played e4", "opponent played Bf6", "engine replied Nh4" */
        val moves: MutableList<String> = ArrayList(),
        val forward: MutableList<ForwardStep> = ArrayList(),
        var replayAnchor: ReplayAnchor? = null,
    ) {
        fun discardForward() {
            forward.clear()
            replayAnchor = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor(BG)))
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(BG))
            setPadding(dp(6), dp(6), dp(6), dp(4))
        }
        setContentView(root)
        buildSkeleton()
        if (restoreState()) {
            headerTitle.text = headerForIndex()
            currentGame()?.let { openSim(it) }
            refreshGamesQuietly()
        } else {
            reloadGames()
        }
    }

    // ------------------------------------------------------------------ ui --

    private fun buildSkeleton() {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(button("\u25c0") { switchGame(-1) })
        headerTitle = label("Loading\u2026", 15f, TEXT).apply {
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 1
            gravity = Gravity.CENTER
            setOnClickListener { toggleList() }
        }
        header.addView(headerTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("\u25b6") { switchGame(1) })
        header.addView(button("\u27f3") { reloadGames() })
        header.addView(button("Nearby") { startActivity(android.content.Intent(this, NearbyChessActivity::class.java)) })
        root.addView(header)

        holder = FrameLayout(this)
        root.addView(holder, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        statusView = label("", 13f, TEXT)
        root.addView(statusView)
        coachModelView = label("", 12f, MUTED).apply { visibility = View.GONE }
        root.addView(coachModelView)
        coachView = label("", 13f, COACH)
        coachScroll = object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val maxHeight = dp(128)
                val height = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) {
                    maxHeight
                } else {
                    minOf(maxHeight, View.MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            }
        }.apply {
            visibility = View.GONE
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            addView(coachView, FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        root.addView(coachScroll)

        val askRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        askInput = EditText(this).apply {
            hint = "Ask about this position\u2026"
            setSingleLine(true)
            setTextColor(Color.parseColor(TEXT))
            setHintTextColor(Color.parseColor(MUTED))
            textSize = 14f
            setBackgroundColor(Color.parseColor("#2A2A2A"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        askRow.addView(askInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        askRow.addView(button("\u27a4") { sendQuestion() })
        askRow.addView(button("LLM Help") { sendQuestion(strategy = true) })
        root.addView(askRow)

        val bar1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun boardAction(title: String, action: () -> Unit) {
            bar1.addView(button(title, action).apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
            })
        }
        boardAction("Back") { backMove() }
        boardAction("Forward") { forwardMove() }
        boardAction("Engine") { nextReply() }
        boardAction("Why") { explainCurrent() }
        boardAction("LLM") { llmReply() }
        root.addView(bar1)

        val bar2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        checksView = button("\u2713 Checks") { toggleChecksToggle() }
        bar2.addView(checksView)
        Thread {
            val cs = runCatching { py("chess_pick.checks_status()") }.getOrNull()
            val on = cs?.optBoolean("checks", true) ?: true
            ui.post { checksView?.text = if (on) "\u2713 Checks" else "\u2717 Checks"; checksOn = on }
        }.start()
        bar2.addView(button("\u21ba Reset") { currentGame()?.let { resetSim(it) } })
        bar2.addView(button("\u2421 Clear") { confirmClearCache() })
        bar2.addView(button("\u2715 Close") { finish() })
        root.addView(bar2)
    }

    private var coachModel: String? = null

    private fun setCoachOutput(text: String, model: String? = null) {
        coachModel = model?.takeUnless { it.isBlank() }
        coachModelView.text = coachModel?.let { "Model: $it" }.orEmpty()
        coachModelView.visibility = if (coachModel == null) View.GONE else View.VISIBLE
        coachView.text = text
        coachScroll.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        coachScroll.scrollTo(0, 0)
    }

    private fun showCoachResult(outcome: Result<JSONObject>, prefix: String = "") {
        val r = outcome.getOrNull()
        if (r == null || !r.optBoolean("ok")) {
            setCoachOutput("Coach: " + (r?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
        } else {
            setCoachOutput(prefix + r.optString("text"), r.optString("model"))
        }
    }

    override fun onPause() {
        super.onPause()
        saveState()
    }

    private fun label(text: String, size: Float, color: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(Color.parseColor(color))
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun button(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(Color.parseColor(TEXT))
            setPadding(dp(10), dp(9), dp(10), dp(9))
            setOnClickListener { onClick() }
        }

    private fun setStatus(text: String) {
        statusView.text = text
        // a message must never be swallowed by the game list
        if (text.isNotBlank()) statusView.visibility = View.VISIBLE
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun fmtOdds(v: Double): String =
        if (v.isNaN()) "\u2014" else v.roundToInt().toString() + "%"

    private fun fmtLoss(v: Double): String =
        if (v.isNaN()) "" else " (" + String.format("%.1f", v) + "% lost)"

    private fun turnOf(fen: String): String =
        if ((fen.split(" ").getOrNull(1) ?: "w") == "w") "white" else "black"

    // ---------------------------------------------------------- persistence --

    private val stateFile: File get() = File(File(filesDir, "chess"), "picker_state.json")

    /** Everything needed to come back exactly where the user left off. */
    private fun saveState() {
        try {
            val o = JSONObject()
            o.put("index", index)
            o.put("simMe", simMe)
            o.put("checks", checksOn)
            o.put("fen", simFen)
            o.put("status", statusView.text.toString())
            o.put("coach", coachView.text.toString())
            o.put("coachModel", coachModel.orEmpty())
            val arr = org.json.JSONArray()
            for (g in games) arr.put(JSONObject().apply {
                put("id", g.id)
                put("opponent", g.opponent)
                put("colour", g.colour)
                put("plies", g.plies)
                put("last", g.last)
                put("waiting", g.waiting)
            })
            o.put("games", arr)
            o.put("known", org.json.JSONArray(known.toList()))
            val simsObj = JSONObject()
            for ((id, st) in sims) simsObj.put(id, JSONObject().apply {
                put("fen", st.fen)
                val h = org.json.JSONArray()
                for (f in st.history) h.put(f)
                put("history", h)
                val mv = org.json.JSONArray()
                for (m in st.moves) mv.put(m)
                put("moves", mv)
                val forward = org.json.JSONArray()
                for (step in st.forward) forward.put(JSONObject().apply {
                    put("fen", step.fen)
                    put("move", step.move)
                })
                put("forward", forward)
                st.replayAnchor?.let {
                    put("replayHistorySize", it.historySize)
                    put("replayMoveCount", it.moveCount)
                }
            })
            o.put("sims", simsObj)
            stateFile.parentFile?.mkdirs()
            stateFile.writeText(o.toString())
        } catch (_: Throwable) {
        }
    }

    private fun restoreState(): Boolean {
        return try {
            val f = stateFile
            if (!f.exists()) return false
            val o = JSONObject(f.readText())
            val kn = o.optJSONArray("known")
            if (kn != null) for (i in 0 until kn.length()) known.add(kn.optString(i))
            val arr = o.optJSONArray("games") ?: return false
            val list = ArrayList<Game>()
            for (i in 0 until arr.length()) {
                val g = arr.optJSONObject(i) ?: continue
                list.add(
                    Game(
                        g.optString("id"), g.optString("opponent"), g.optString("colour"),
                        g.optInt("plies"), g.optString("last"), g.optBoolean("waiting", false)
                    )
                )
            }
            if (list.isEmpty()) return false
            games = list
            index = o.optInt("index", 0).coerceIn(0, games.size - 1)
            simMe = o.optString("simMe", games[index].colour)
            simFen = o.optString("fen", "")
            checksOn = o.optBoolean("checks", true)
            val simsObj = o.optJSONObject("sims") ?: JSONObject()
            sims.clear()
            for (id in simsObj.keys()) {
                val s = simsObj.optJSONObject(id) ?: continue
                val hist = ArrayList<String>()
                val h = s.optJSONArray("history")
                if (h != null) for (i in 0 until h.length()) hist.add(h.optString(i))
                val log = ArrayList<String>()
                val mv = s.optJSONArray("moves")
                if (mv != null) for (i in 0 until mv.length()) log.add(mv.optString(i))
                val forward = ArrayList<ForwardStep>()
                val fwd = s.optJSONArray("forward")
                if (fwd != null) for (i in 0 until fwd.length()) {
                    val step = fwd.optJSONObject(i) ?: continue
                    val fen = step.optString("fen")
                    if (fen.isNotBlank()) forward.add(ForwardStep(fen, step.optString("move")))
                }
                val historySize = s.optInt("replayHistorySize", -1)
                val moveCount = s.optInt("replayMoveCount", -1)
                val anchor = if (historySize in hist.indices && moveCount in 0..log.size &&
                    forward.lastOrNull()?.move?.startsWith("Archive: ") == true
                ) ReplayAnchor(historySize, moveCount) else null
                sims[id] = SimState(s.optString("fen"), hist, log, forward, anchor)
            }
            statusView.text = "" // rebuilt by openSim: never come back to an old error
            setCoachOutput(o.optString("coach"), o.optString("coachModel"))
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun headerForIndex(): String {
        val g = games.getOrNull(index) ?: return "No games"
        return "vs " + g.opponent + " \u00b7 " + g.colour + " \u00b7 " + (index + 1) + "/" + games.size
    }

    // --------------------------------------------------------------- games --

    private fun currentGame(): Game? = games.getOrNull(index)

    private fun reloadGames() {
        if (resetting) return
        setStatus("Looking for your games\u2026")
        setCoachOutput("")
        Thread {
            val loaded: List<Game>? = try {
                idsToMove().mapNotNull { id -> runCatching { details(id) }.getOrNull() }
            } catch (t: Throwable) {
                null
            }
            ui.post {
                when {
                    loaded.isNullOrEmpty() -> {
                        if (boardView == null) {
                            showingList = true
                            renderList()
                        }
                        setStatus(if (loaded == null) "Couldn't reach chess.com" else "No games waiting on you")
                    }
                    else -> {
                        known.addAll(loaded.map { it.opponent })
                        val keep = games.firstOrNull { it.id == ADHOC }
                        games = if (keep != null) listOf(keep) + loaded else loaded
                        if (index >= games.size) index = 0
                        openSim(games[index])
                        fetchWaiting()
                    }
                }
            }
        }.start()
    }

    /** Refetches the game list without touching the simulation in progress. */
    private fun refreshGamesQuietly() {
        Thread {
            val loaded: List<Game>? = try {
                idsToMove().mapNotNull { id -> runCatching { details(id) }.getOrNull() }
            } catch (t: Throwable) {
                null
            }
            if (loaded == null || loaded.isEmpty()) return@Thread
            ui.post {
                val current = games.getOrNull(index)
                val keep = games.firstOrNull { it.id == ADHOC }
                val base = if (keep != null) listOf(keep) + loaded.filter { it.id != ADHOC } else loaded
                // a game waiting on the opponent is not in the to-move list: keep it on screen
                games = if (current != null && base.none { it.id == current.id }) base + current else base
                known.addAll(loaded.map { it.opponent })
                val same = games.indexOfFirst { it.id == current?.id }
                index = if (same >= 0) same else 0
                if (!showingList) headerTitle.text = headerForIndex()
                saveState()
                // games where the opponent has the move are only visible through their feeds
                fetchWaiting()
            }
        }.start()
    }

    /** Games where it is the opponent's move: found through their own to-move feeds. */
    private fun fetchWaiting() {
        val names = known.toList()
        if (names.isEmpty()) return
        Thread {
            val outcome = runCatching {
                val b64 = android.util.Base64.encodeToString(
                    org.json.JSONArray(names).toString().toByteArray(), android.util.Base64.NO_WRAP
                )
                py("chess_pick.waiting('" + b64 + "')")
            }
            val r = outcome.getOrNull() ?: return@Thread
            val arr = r.optJSONArray("games") ?: return@Thread
            val extra = ArrayList<Game>()
            for (i in 0 until arr.length()) {
                val g = arr.optJSONObject(i) ?: continue
                extra.add(
                    Game(
                        g.optString("id"), g.optString("opponent"), g.optString("colour"),
                        g.optInt("plies"), g.optString("last"), true
                    )
                )
            }
            if (extra.isEmpty()) return@Thread
            ui.post {
                val have = games.map { it.id }.toSet()
                val merged = games + extra.filter { it.id !in have }
                if (merged.size != games.size) {
                    known.addAll(extra.map { it.opponent })
                    games = merged
                    if (showingList) renderList()
                    if (games.isNotEmpty() && !showingList) headerTitle.text = headerForIndex()
                    saveState()
                }
            }
        }.start()
    }

    private fun switchGame(delta: Int) {
        if (resetting) return
        if (games.isEmpty()) return
        index = (index + delta + games.size) % games.size
        showingList = false
        // a different game starts from the real position, never from a cached simulation
        if (games[index].id != ADHOC) sims.remove(games[index].id)
        openSim(games[index])
        saveState()
    }

    private fun toggleList() {
        if (busy || explainBusy || resetting) return
        showingList = games.isEmpty() || !showingList
        if (showingList) renderList() else currentGame()?.let { openSim(it) }
    }

    private fun renderList() {
        holder.removeAllViews()
        boardView = null
        // the status line belongs to the board, not to the game list
        statusView.visibility = View.GONE
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        column.addView(label("Your move \u00b7 " + games.size + " \u00b7 tap to switch", 13f, "#9FD08A"))
        for ((i, g) in games.withIndex()) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
            }
            val suffix = if (g.waiting) " \u00b7 their move" else ""
            if (g.id == ADHOC) {
                box.addView(label("Ad-hoc \u00b7 you are " + g.colour, 16f, TEXT))
                box.addView(label("your own position \u00b7 tap to open", 12f, MUTED))
            } else {
                box.addView(label(g.opponent + " \u00b7 you are " + g.colour + suffix, 16f, TEXT))
                box.addView(label("ply " + g.plies + " \u00b7 last " + g.last, 12f, MUTED))
            }
            box.setOnClickListener {
                if (resetting) return@setOnClickListener
                if (g.id != ADHOC && games.getOrNull(index)?.id != g.id) sims.remove(g.id)
                index = i
                showingList = false
                openSim(g)
            }
            column.addView(box)
            column.addView(View(this).apply {
                setBackgroundColor(Color.parseColor("#332A2A2A"))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
            })
        }
        val adhoc = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }
        adhoc.addView(label("\uff0b Ad-hoc position", 16f, "#9FD08A"))
        adhoc.addView(label("paste a FEN \u00b7 photo read \u00b7 puzzle", 12f, MUTED))
        adhoc.setOnClickListener { fenDialog() }
        column.addView(adhoc)
        val archive = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(12))
        }
        archive.addView(label("Previous games", 16f, "#9FD08A"))
        archive.addView(label("browse Chess.com games · choose a move to practice", 12f, MUTED))
        archive.setOnClickListener { if (!busy && !explainBusy) browseArchives() }
        column.addView(archive)

        holder.addView(ScrollView(this).apply { addView(column) })
        headerTitle.text = if (games.isEmpty()) "Games" else "Games \u00b7 tap to go back"
    }

    private data class ArchiveGame(val title: String, val pgn: String, val side: String)

    private val archiveRoot get() = "https://api.chess.com/pub/player/${ME.lowercase(java.util.Locale.ROOT)}/games"

    private fun browseArchives(): Unit = archiveRequest("Loading game archive…", {
        val months = JSONObject(http("$archiveRoot/archives")).getJSONArray("archives")
        (0 until months.length()).mapNotNull { i ->
            months.optString(i).substringAfterLast("/games/", "")
                .takeIf { it.matches(Regex("[0-9]{4}/(0[1-9]|1[0-2])")) }
        }.distinct().sortedDescending()
    }) { months ->
        chooseArchiveItem("Previous games · choose a month", months) { i -> browseArchiveMonth(months[i]) }
    }

    private fun browseArchiveMonth(month: String): Unit = archiveRequest("Loading $month…", {
        val entries = JSONObject(http("$archiveRoot/$month")).getJSONArray("games")
        val dates = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        (0 until entries.length()).mapNotNull { i -> entries.optJSONObject(i) }
            .sortedByDescending { it.optLong("end_time") }
            .mapNotNull { game ->
                val pgn = game.optString("pgn")
                if (game.optString("rules") != "chess" || pgn.isBlank()) return@mapNotNull null
                val white = game.optJSONObject("white")?.optString("username").orEmpty()
                val black = game.optJSONObject("black")?.optString("username").orEmpty()
                val side = when {
                    white.equals(ME, ignoreCase = true) -> "white"
                    black.equals(ME, ignoreCase = true) -> "black"
                    else -> return@mapNotNull null
                }
                val opponent = if (side == "white") black else white
                val date = dates.format(java.util.Date(game.optLong("end_time") * 1000L))
                ArchiveGame("$opponent · $side\n$date · ${game.optString("time_class")}", pgn, side)
            }
    }) { gamesInMonth ->
        chooseArchiveItem("$month · choose a game", gamesInMonth.map { it.title }, { browseArchives() }) { i ->
            browseArchiveMoves(month, gamesInMonth[i])
        }
    }

    private fun browseArchiveMoves(month: String, game: ArchiveGame): Unit = archiveRequest("Reading game moves…", {
        val b64 = android.util.Base64.encodeToString(game.pgn.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        pyOnce("archive_positions('$b64')", ARCHIVE_PY).getJSONArray("positions")
    }) { positions ->
        val labels = (0 until positions.length()).map { positions.getJSONArray(it).getString(0) }
        chooseArchiveItem("Choose the position after a move", labels, { browseArchiveMonth(month) }) { i ->
            val fen = positions.getJSONArray(i).getString(1)
            val dialog = AlertDialog.Builder(this)
                .setTitle("Practice this position?")
                .setMessage(labels[i] + " · " + turnOf(fen).replaceFirstChar { it.uppercase() } +
                    " to move. You play " + game.side + ". This replaces your current Ad-hoc board.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Open board") { _, _ ->
                    if (!busy && !explainBusy) {
                        val continuation = (positions.length() - 1 downTo (i + 1)).map { j ->
                            ForwardStep(positions.getJSONArray(j).getString(1), "Archive: " + labels[j])
                        }
                        openArchivePosition(fen, game.side, continuation)
                    }
                }
            dialog.show()
        }
    }

    private fun openArchivePosition(fen: String, side: String, continuation: List<ForwardStep>) {
        games = listOf(Game(ADHOC, "Ad-hoc", side, 0, "—")) + games.filter { it.id != ADHOC }
        index = 0
        simMe = side
        simFen = fen
        sims[ADHOC] = SimState(fen, forward = continuation.toMutableList())
        showingList = false
        lastPayload = null
        setCoachOutput("")
        showBoard()
        headerTitle.text = "Ad-hoc · $side"
        setStatus("Archived position · simulation only")
        saveState()
    }

    private fun chooseArchiveItem(
        title: String, items: List<String>, back: (() -> Unit)? = null, select: (Int) -> Unit
    ) {
        val dialog = AlertDialog.Builder(this).setTitle(title)
        if (items.isEmpty()) dialog.setMessage("No standard games available here.")
        else dialog.setItems(items.toTypedArray()) { _, i -> select(i) }
        dialog.setNegativeButton(if (back == null) "Close" else "Back") { _, _ -> back?.invoke() }
        dialog.show()
    }

    private fun <T> archiveRequest(title: String, request: () -> T, done: (T) -> Unit) {
        val progress = AlertDialog.Builder(this).setMessage(title).setNegativeButton("Cancel", null).show()
        Thread {
            val result = runCatching { request() }
            ui.post {
                if (isFinishing || isDestroyed || !progress.isShowing) return@post
                progress.dismiss()
                result.onSuccess(done).onFailure {
                    AlertDialog.Builder(this).setTitle("Couldn't open game archive")
                        .setMessage("Chess.com or the game reader didn't return a usable result. Try again.")
                        .setPositiveButton("OK", null).show()
                }
            }
        }.start()
    }

    private fun idsToMove(): List<String> {
        val body = http("https://api.chess.com/pub/player/" + ME + "/games/to-move")
        val arr = JSONObject(body).optJSONArray("games") ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val url = arr.optJSONObject(i)?.optString("url").orEmpty()
            val id = url.substringAfterLast("/")
            if (id.isNotBlank()) out.add(id)
        }
        return out
    }

    private fun details(id: String): Game {
        val game = JSONObject(http("https://www.chess.com/callback/daily/game/" + id)).getJSONObject("game")
        val h = game.getJSONObject("pgnHeaders")
        val white = h.optString("White")
        val black = h.optString("Black")
        val meWhite = white.equals(ME, true)
        return Game(
            id = id,
            opponent = if (meWhite) black else white,
            colour = if (meWhite) "white" else "black",
            plies = game.optInt("plyCount"),
            last = squares(game.optString("lastMove")),
        )
    }

    private fun http(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 12000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Evergrow)")
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun squares(code: String): String =
        if (code.length < 2) "\u2014" else sqName(code[0]) + sqName(code[1])

    private fun sqName(ch: Char): String {
        val i = SQUARES.indexOf(ch)
        if (i < 0) return "?"
        return "" + ('a' + i % 8) + ('1' + i / 8)
    }

    // ----------------------------------------------------------- simulation --

    private fun openSim(game: Game) {
        if (game.id == ADHOC) {
            val cached = sims[ADHOC]
            if (cached != null && cached.fen.isNotBlank()) {
                simMe = game.colour
                simFen = cached.fen
                headerTitle.text = "Ad-hoc \u00b7 " + game.colour
                showBoard()
                setStatus("Position \u00b7 taps are simulation only")
                saveState()
                return
            }
            // nothing loaded: start a fresh game rather than an empty board
            sims[ADHOC] = SimState(START_FEN)
            simMe = game.colour
            simFen = START_FEN
            showingList = false
            headerTitle.text = "Ad-hoc \u00b7 " + game.colour
            showBoard()
            setStatus("New game \u00b7 you are " + game.colour + " \u00b7 tap \u265e LLM for its reply")
            saveState()
            return
        }
        headerTitle.text = "vs " + game.opponent + " \u00b7 " + game.colour +
                " \u00b7 " + (index + 1) + "/" + games.size
        setCoachOutput("")
        lastPayload = null

        val cached = sims[game.id]
        if (cached != null) {
            simMe = game.colour
            simFen = cached.fen
            showBoard()
            setStatus("Your move \u00b7 simulation only \u00b7 " + headerForIndex())
            saveState()
            return
        }

        setStatus("Opening " + game.opponent + "\u2026")
        busy = true
        Thread {
            val outcome = runCatching { py("chess_pick.sim_start('" + game.id + "')") }
            ui.post {
                busy = false
                val st = outcome.getOrNull()
                if (st == null || !st.optBoolean("ok")) {
                    setStatus("Couldn't open " + game.opponent + ": " +
                            (st?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
                    return@post
                }
                simMe = st.optString("me", game.colour)
                simFen = st.optString("fen")
                sims[game.id] = SimState(simFen)
                showBoard()
                setStatus("Your move \u00b7 " + fmtOdds(st.optDouble("odds", Double.NaN)) +
                        " odds \u00b7 best " + st.optString("best"))
                saveState()
            }
        }.start()
    }

    /** Kept for the cached case: the odds come back with every rated move instead. */
    private fun oddsFromBoard(): Double = Double.NaN

    private fun showBoard() {
        statusView.visibility = View.VISIBLE
        val bv: ChessBoardView = boardView ?: run {
            val fresh = ChessBoardView(this)
            fresh.onMove = { from, to -> playMove(from, to, fresh) }
            holder.removeAllViews()
            holder.addView(fresh, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
            ).apply { gravity = Gravity.CENTER })
            boardView = fresh
            fresh
        }
        bv.flip = simMe == "black"
        bv.board = BoardPainter.parseFen(simFen)
        bv.turn = turnOf(simFen)
        bv.enabledTaps = true
        bv.from = null
        bv.to = null
        bv.invalidate()
    }

    /** Cached engine evaluations and the widget line are separate from the saved picker session. */
    private fun confirmClearCache() {
        if (busy || explainBusy || resetting) return
        AlertDialog.Builder(this)
            .setTitle("Clear chess cache?")
            .setMessage("Clears cached engine evaluations and the widget line. Your board and replay are kept.")
            .setPositiveButton("Clear") { _, _ -> clearCache() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearCache() {
        val dir = File(filesDir, "chess")
        val files = listOf("eval_cache.json", "line.json").map { File(dir, it) }
        val failed = files.filter { it.exists() }.map { runCatching { it.delete() }.getOrDefault(false) }.any { !it }
        if (boardView == null) {
            showingList = true
            renderList()
        }
        setStatus(if (failed) "Some chess cache files could not be cleared" else "Chess cache cleared")
        saveState()
        runCatching { ChessWidgetProvider.refresh(this) }
    }

    private fun resetSim(game: Game) {
        if (busy || explainBusy) return
        val session = sims[game.id]
        if (game.id == ADHOC) {
            val startFen = session?.history?.firstOrNull() ?: session?.fen ?: START_FEN
            applyResetPosition(game, startFen, "Simulation reset locally")
            return
        }

        // Keep the old board, undo history and coach output until Chess.com returns a position.
        busy = true
        resetting = true
        setStatus("Resyncing " + game.opponent + " with Chess.com\u2026")
        Thread {
            val outcome = runCatching { py("chess_pick.sim_sync('" + game.id + "')") }
            ui.post {
                busy = false
                resetting = false
                if (isFinishing || isDestroyed || currentGame()?.id != game.id || sims[game.id] !== session) return@post
                val r = outcome.getOrNull()
                val fen = r?.optString("fen").orEmpty()
                if (r == null || !r.optBoolean("ok") || fen.isBlank()) {
                    val reason = r?.optString("error", "No position returned")
                        ?: outcome.exceptionOrNull()?.message ?: "No position returned"
                    val keep = if (session != null) "Saved board kept. " else ""
                    setStatus("Could not resync. " + keep + reason)
                    return@post
                }
                applyResetPosition(game, fen, "Synced with Chess.com")
            }
        }.start()
    }

    private fun applyResetPosition(game: Game, fen: String, status: String) {
        sims[game.id] = SimState(fen)
        simMe = game.colour
        simFen = fen
        lastPayload = null
        showingList = false
        if (boardView?.parent !== holder) boardView = null
        setCoachOutput("")
        showBoard()
        val turn = if (turnOf(fen) == "white") "White to move" else "Black to move"
        setStatus(status + " \u00b7 " + turn)
        saveState()
    }

    private fun playMove(from: String, to: String, bv: ChessBoardView) {
        val game = currentGame() ?: return
        if (busy) return
        val fenArg = simFen
        busy = true
        bv.enabledTaps = false
        setCoachOutput("")
        setStatus((if (checksOn) "Checking " else "astra is thinking") + " " + from + "\u2192" + to + "\u2026")
        Thread {
            val outcome = runCatching {
                py("chess_pick.sim_move('" + fenArg + "','" + from + "','" + to + "','" + simMe + "')")
            }
            ui.post {
                busy = false
                val r = outcome.getOrNull()
                if (r == null || !r.optBoolean("ok")) {
                    bv.enabledTaps = true
                    setStatus("Not played: " + (r?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
                    return@post
                }
                val nextFen = r.optString("fen", r.optString("reply_fen"))
                if (nextFen.isNotBlank() && nextFen != fenArg) {
                    sims[game.id]?.history?.add(fenArg)
                    sims[game.id]?.discardForward()
                    simFen = nextFen
                    sims[game.id]?.fen = nextFen
                }
                bv.flip = simMe == "black"
                bv.board = BoardPainter.parseFen(simFen)
                bv.turn = r.optString("turn", simMe)
                // the last move actually played on the board is the LLM's reply when there is one
                val replyUci = r.optString("reply_uci", "")
                if (replyUci.length >= 4) {
                    bv.from = BoardPainter.sq(replyUci.substring(0, 2))
                    bv.to = BoardPainter.sq(replyUci.substring(2, 4))
                } else {
                    bv.from = BoardPainter.sq(from)
                    bv.to = BoardPainter.sq(to)
                }
                val over = r.optBoolean("checkmate") || r.optBoolean("stalemate") || r.optBoolean("forfeit")
                // either colour's move is fine from here: the board follows the side to move
                bv.enabledTaps = !over
                val san = r.optString("san")
                val mark = r.optString("mark")
                val labelText = r.optString("label")
                val lossPct = r.optDouble("loss_pct", Double.NaN)
                val tail = when {
                    r.optBoolean("checkmate") -> " \u00b7 checkmate"
                    r.optBoolean("stalemate") -> " \u00b7 stalemate"
                    r.optString("reply").isNotBlank() -> " \u00b7 your move"
                    r.optBoolean("forfeit") -> " \u00b7 Reset to play again"
                    else -> " \u00b7 move the other side, or tap \u265e LLM"
                }
                // checks off => the engine never ran, so there is no verdict and no odds
                val checked = r.optBoolean("checked", true)
                val ob = r.optDouble("odds_before", Double.NaN)
                val oa = r.optDouble("odds_after", Double.NaN)
                if (checked) {
                    setStatus(
                        san + mark + " \u00b7 " + labelText + fmtLoss(lossPct) + " \u00b7 " +
                                fmtOdds(ob) + " \u2192 " + fmtOdds(oa) + tail
                    )
                } else {
                    setStatus(san + tail)
                    // the bot owes us a move; the HTTP runs in Kotlin, never in the worker
                    if (r.optBoolean("needs_llm")) runLlmThenApply(fenArg, game.id)
                }
                lastPayload = org.json.JSONObject().apply {
                    put("fen_before", fenArg)
                    put("move", san)
                    put("best", r.optString("best_san", r.optString("best")))
                    put("label", labelText)
                    put("mark", mark)
                    put("checked", checked)
                    if (!lossPct.isNaN()) put("loss_pct", lossPct)
                    if (ob.isFinite()) put("odds_before", ob)
                    if (oa.isFinite()) put("odds_after", oa)
                    put("side", simMe)
                    put("mover", "you")
                }
                sims[game.id]?.moves?.add(
                    (if (turnOf(fenArg) == simMe) "you played " else "opponent played ") + san
                )
                saveState()
            }
        }.start()
    }

    private fun nextReply() {
        val game = currentGame() ?: return
        val bv = boardView ?: return
        if (busy) return
        if (simFen.isBlank()) {
            setStatus("Nothing to play")
            return
        }
        busy = true
        bv.enabledTaps = false
        setCoachOutput("")
        setStatus("Engine thinking\u2026")
        Thread {
            val outcome = runCatching { py("chess_pick.sim_play('" + simFen + "','" + simMe + "')") }
            ui.post {
                busy = false
                val r = outcome.getOrNull()
                if (r == null || !r.optBoolean("ok")) {
                    setStatus("Not played: " + (r?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
                    bv.enabledTaps = true
                    return@post
                }
                val fenBefore = simFen
                val nextFen = r.optString("fen")
                if (nextFen.isNotBlank() && nextFen != fenBefore) {
                    sims[game.id]?.let { state ->
                        if (state.forward.lastOrNull()?.move?.startsWith("Archive: ") == true) {
                            if (state.replayAnchor == null) {
                                state.replayAnchor = ReplayAnchor(state.history.size, state.moves.size)
                            }
                        } else {
                            state.discardForward()
                        }
                        state.history.add(fenBefore)
                    }
                    simFen = nextFen
                    sims[game.id]?.fen = nextFen
                }
                bv.flip = simMe == "black"
                bv.board = BoardPainter.parseFen(simFen)
                bv.turn = r.optString("turn", simMe)
                val uci = r.optString("uci")
                if (uci.length >= 4) {
                    bv.from = BoardPainter.sq(uci.substring(0, 2))
                    bv.to = BoardPainter.sq(uci.substring(2, 4))
                }
                val over = r.optBoolean("checkmate") || r.optBoolean("stalemate") || r.optBoolean("forfeit")
                bv.enabledTaps = !over
                val tail = when {
                    r.optBoolean("checkmate") -> " \u00b7 checkmate"
                    r.optBoolean("stalemate") -> " \u00b7 stalemate"
                    else -> ""
                }
                val who = (if (r.optBoolean("mine")) "engine played " + r.optString("san") + " for you"
                else "engine: " + r.optString("san"))
                setStatus(who + " \u00b7 " + fmtOdds(r.optDouble("odds", Double.NaN)) + " odds" + tail)
                lastPayload = org.json.JSONObject().apply {
                    put("fen_before", fenBefore)
                    put("move", r.optString("san"))
                    put("best", r.optString("best_san", r.optString("san")))
                    put("label", if (r.optBoolean("mine")) "engine move" else "engine reply")
                    put("mark", "")
                    put("loss_pct", 0)
                    val beforeOdds = r.optDouble("odds_before", Double.NaN)
                    val afterOdds = r.optDouble("odds", Double.NaN)
                    if (beforeOdds.isFinite()) put("odds_before", beforeOdds)
                    if (afterOdds.isFinite()) put("odds_after", afterOdds)
                    put("side", simMe)
                    put("mover", "engine")
                }
                sims[game.id]?.moves?.add(
                    if (r.optBoolean("mine")) "engine played " + r.optString("san") + " for you"
                    else "engine replied " + r.optString("san")
                )
                saveState()
            }
        }.start()
    }

    private fun backMove() {
        if (busy || explainBusy || boardView == null) return
        val state = currentGame()?.let { sims[it.id] } ?: return
        if (state.history.isEmpty()) {
            setStatus("Nothing to undo")
            return
        }
        val fen = state.history.removeAt(state.history.lastIndex)
        val anchor = state.replayAnchor
        if (anchor != null) {
            if (state.moves.size > anchor.moveCount) state.moves.removeAt(state.moves.lastIndex)
            if (state.history.size == anchor.historySize) state.replayAnchor = null
        } else {
            val move = if (state.moves.isEmpty()) "" else state.moves.removeAt(state.moves.lastIndex)
            state.forward.add(ForwardStep(simFen, move))
        }
        showHistoryPosition(state, fen, "Back")
    }

    private fun forwardMove() {
        if (busy || explainBusy || boardView == null) return
        val state = currentGame()?.let { sims[it.id] } ?: return
        if (state.forward.isEmpty()) {
            setStatus("No recorded move ahead")
            return
        }
        val replayFrom = state.replayAnchor?.let { anchor ->
            val fen = state.history[anchor.historySize]
            state.history.subList(anchor.historySize, state.history.size).clear()
            state.moves.subList(anchor.moveCount, state.moves.size).clear()
            state.replayAnchor = null
            fen
        } ?: simFen
        val step = state.forward.removeAt(state.forward.lastIndex)
        state.history.add(replayFrom)
        state.moves.add(step.move)
        showHistoryPosition(state, step.fen, step.move.ifBlank { "Forward" })
    }

    private fun showHistoryPosition(state: SimState, fen: String, label: String) {
        simFen = fen
        state.fen = fen
        setCoachOutput("")
        lastPayload = null
        showBoard()
        setStatus(label + " · " + turnOf(fen).replaceFirstChar { it.uppercase() } + " to move")
        saveState()
    }

    /** Ask about the position or request a practical plan with one tap. */
    private fun sendQuestion(strategy: Boolean = false) {
        val question = if (strategy) "What practical plan should I aim for in this position, and why?"
            else askInput.text.toString().trim()
        if (question.isEmpty()) return
        if (simFen.isBlank()) {
            setStatus("Open a game first")
            return
        }
        if (busy) return
        busy = true
        if (!strategy) askInput.setText("")
        val askedFen = simFen
        setCoachOutput("coach thinking\u2026")
        val payload = org.json.JSONObject().apply {
            put("fen", askedFen)
            put("side", simMe)
            put("question", question)
            put("strategy", strategy)
            val lp = lastPayload
            if (!strategy && lp != null && !lp.isNull("odds_after")) {
                val odds = lp.optDouble("odds_after", Double.NaN)
                if (odds.isFinite()) put("odds", odds)
            }
            if (!strategy && lp != null && lp.has("best")) put("best", lp.optString("best"))
            val log = currentGame()?.let { sims[it.id]?.moves } ?: emptyList<String>()
            if (log.isNotEmpty()) put("last_move", log.last())
            if (log.size > 1) put("recent", log.takeLast(4).joinToString(", "))
        }
        Thread {
            val b64 = android.util.Base64.encodeToString(
                payload.toString().toByteArray(), android.util.Base64.NO_WRAP
            )
            val outcome = runCatching { py("chess_pick.ask('" + b64 + "')") }
            ui.post {
                busy = false
                if (simFen != askedFen) {
                    if (coachView.text.toString() == "coach thinking\u2026") setCoachOutput("")
                    return@post
                }
                showCoachResult(outcome, if (strategy) "" else "you: " + question + "\n")
                saveState()
            }
        }.start()
    }

    // ------------------------------------------------------------- ad-hoc --

    /** Any position: paste a FEN (a photo read, a puzzle, a what-if) and analyse it. */
    private fun fenDialog() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = cm.primaryClip
        val clipText = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this).toString().trim()
        } else ""

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
        }
        val input = EditText(this).apply {
            hint = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
            minLines = 2
            setSingleLine(false)
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor(TEXT))
            setHintTextColor(Color.parseColor(MUTED))
            if (looksLikeFen(clipText)) setText(clipText)
        }
        val blackSide = android.widget.CheckBox(this).apply {
            text = "I play Black"
            setTextColor(Color.parseColor(TEXT))
        }
        val paste = button("\u2398 Paste from clipboard") {
            if (clipText.isNotEmpty()) {
                input.setText(clipText)
                input.setSelection(clipText.length)
            } else {
                setStatus("Clipboard is empty")
            }
        }
        box.addView(input)
        box.addView(paste)
        box.addView(blackSide)

        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("Ad-hoc position")
            .setView(box)
            .setPositiveButton("Load", null)
            .setNegativeButton("Cancel", null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val fen = input.text.toString().trim()
                if (!looksLikeFen(fen)) {
                    // keep the dialog open: the text is still there to fix
                    input.error = "Needs 8 rows, like 8/8/8/8/8/8/8/8 w - - 0 1"
                } else {
                    setStatus("")
                    dlg.dismiss()
                    loadFen(fen, if (blackSide.isChecked) "black" else "white")
                }
            }
        }
        dlg.show()
    }

    /** Cheap client-side gate so a stray string never reaches the engine as a position. */
    private fun looksLikeFen(text: String): Boolean {
        val parts = text.trim().split(Regex("\\s+"))
        if (parts.size < 2) return false
        val rows = parts[0].split("/")
        if (rows.size != 8) return false
        if (!rows.all { it.matches(Regex("[rnbqkpRNBQKP1-8]+")) }) return false
        return parts[1] == "w" || parts[1] == "b"
    }

    private fun loadFen(fen: String, me: String) {
        if (fen.isBlank()) {
            setStatus("Paste a FEN first")
            return
        }
        busy = true
        setStatus("Loading position\u2026")
        setCoachOutput("")
        lastPayload = null
        val payload = org.json.JSONObject().apply {
            put("fen", fen)
            put("me", me)
            put("label", "position")
        }
        Thread {
            val b64 = android.util.Base64.encodeToString(
                payload.toString().toByteArray(), android.util.Base64.NO_WRAP
            )
            val outcome = runCatching { py("chess_pick.adopt('" + b64 + "')") }
            ui.post {
                busy = false
                val r = outcome.getOrNull()
                if (r == null || !r.optBoolean("ok")) {
                    setStatus("Not loaded: " + (r?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
                    return@post
                }
                val game = Game(ADHOC, "Ad-hoc", me, 0, "\u2014")
                games = listOf(game) + games.filter { it.id != ADHOC }
                index = 0
                simMe = me
                simFen = r.optString("fen", fen)
                sims[ADHOC] = SimState(simFen)
                showBoard()
                headerTitle.text = "Ad-hoc \u00b7 " + me
                setStatus(
                    "Position \u00b7 " + fmtOdds(r.optDouble("odds", Double.NaN)) + " odds \u00b7 best " +
                            r.optString("best") + " \u00b7 " + r.optString("source")
                )
                ChessWidgetProvider.refresh(this)
                saveState()
            }
        }.start()
    }

    // ------------------------------------------------------- engine checks --

    private fun toggleChecksToggle() {
        Thread {
            val r = runCatching { py("chess_pick.toggle_checks()") }.getOrNull()
            ui.post {
                if (r == null || !r.optBoolean("ok")) {
                    setStatus("checks: " + (r?.optString("error") ?: "?"))
                    return@post
                }
                val on = r.optBoolean("checks", true)
                checksOn = on
                checksView?.text = if (on) "\u2713 Checks" else "\u2717 Checks"
                setStatus(if (on) "Engine checks on \u00b7 your moves are rated"
                          else "Engine checks off \u00b7 free play, your moves are not rated")
            }
        }.start()
    }

    // ------------------------------------------------------------- LLM move --

    /** The model that will actually answer: settings/chess_llm.json may point the
     *  "qwen" route at something else (e.g. openai/gpt-6.2-astra). */
    private fun driverName(): String = try {
        val f = java.io.File(filesDir, "settings/chess_llm.json")
        org.json.JSONObject(f.readText()).optString("driver", "qwen").ifBlank { "qwen" }
    } catch (e: Exception) {
        "qwen"
    }

    private fun llmReply() {
        val game = currentGame() ?: return
        if (boardView == null) return
        if (busy) return
        if (simFen.isBlank()) {
            setStatus("Nothing to play")
            return
        }
        runLlmThenApply(simFen, game.id)
    }

    /**
     * Ask the model for a move and put it on the board.
     *
     * The HTTP happens here, not in Python: Chaquopy kills the :python worker whenever a single
     * call blocks for about a minute, which is exactly how long a reasoning model takes on a
     * hard position. Python still decides the request shape and validates the reply.
     */
    private fun runLlmThenApply(fenBefore: String, gameId: String) {
        val bv = boardView ?: return
        busy = true
        bv.enabledTaps = false
        setStatus("LLM (" + driverName() + ") thinking\u2026")
        Thread {
            val started = System.currentTimeMillis()
            val outcome = runCatching {
                val r = askModel(simFen, simMe, LLM_MODEL)
                r?.put("seconds", (System.currentTimeMillis() - started) / 1000.0)
                r
            }
            ui.post {
                busy = false
                applyLlmOutcome(outcome.getOrNull(), outcome.exceptionOrNull()?.message, fenBefore, gameId)
            }
        }.start()
    }

    private fun applyLlmOutcome(r: JSONObject?, failure: String?, fenBefore: String, gameId: String) {
        val bv = boardView ?: return
        if (r == null || !r.optBoolean("ok")) {
            if (r != null && r.optBoolean("forfeit")) {
                // an illegal move is a loss, not a retry
                setStatus(r.optString("error", "LLM forfeits") + " \u00b7 GAME OVER")
                setCoachOutput("LLM lost on time-violation rules: it answered with \"" +
                    r.optString("raw", "?") + "\", which is not a legal move.")
                bv.enabledTaps = false
                saveState()
            } else {
                setStatus("LLM: " + (r?.optString("error") ?: failure ?: "?"))
                bv.enabledTaps = true
            }
            return
        }
        val nextFen = r.optString("fen_after")
        if (nextFen.isNotBlank() && nextFen != fenBefore) {
            sims[gameId]?.history?.add(fenBefore)
            sims[gameId]?.discardForward()
            sims[gameId]?.moves?.add("LLM played " + r.optString("san"))
            simFen = nextFen
            sims[gameId]?.fen = nextFen
        }
        bv.flip = simMe == "black"
        bv.board = BoardPainter.parseFen(simFen)
        bv.turn = r.optString("turn", simMe)
        val uci = r.optString("uci")
        if (uci.length >= 4) {
            bv.from = BoardPainter.sq(uci.substring(0, 2))
            bv.to = BoardPainter.sq(uci.substring(2, 4))
        }
        bv.enabledTaps = !(r.optBoolean("checkmate") || r.optBoolean("stalemate"))
        val tail = when {
            r.optBoolean("checkmate") -> " \u00b7 checkmate"
            r.optBoolean("stalemate") -> " \u00b7 stalemate"
            else -> ""
        }
        val secs = r.optDouble("seconds", 0.0)
        setStatus("LLM (" + r.optString("model") + ") played " + r.optString("san") +
            (if (secs > 0) " \u00b7 " + String.format("%.1f", secs) + "s" else "") + tail)
        saveState()
    }

    /** POST the request Python described, then hand the raw answer back to Python. */
    private fun askModel(fen: String, me: String, model: String): JSONObject? {
        val req = py("chess_pick.llm_request('" + fen + "','" + me + "','" + model + "',True)")
            ?: return null
        if (!req.optBoolean("ok")) return req
        if (req.optBoolean("shared_astra")) {
            return py("chess_pick.llm_play_shared('" + fen + "')")
        }
        val raw = try {
            postJsonLong(req.optString("url"), req.optJSONObject("headers"), req.optString("body"),
                readTimeoutMs = 300_000)
        } catch (e: Exception) {
            "{\"error\":{\"message\":\"" + (e.message ?: "network error").replace("\"", "'") + "\"}}"
        }
        val f = File(filesDir, "llm_last_response.json")
        try {
            f.writeText(raw)
        } catch (e: Exception) {
            return null
        }
        return py("chess_pick.llm_apply('" + fen + "','" + me + "','" + model + "','" + f.absolutePath + "')")
    }

    private fun postJsonLong(url: String, headers: JSONObject?, body: String,
                             connectTimeoutMs: Int = 30_000, readTimeoutMs: Int = 300_000): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "POST"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            headers?.keys()?.forEach { k -> conn.setRequestProperty(k, headers.optString(k)) }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            stream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    // --------------------------------------------------------------- coach --

    private fun explainCurrent() {
        val payload = lastPayload
        if (payload == null) {
            setStatus("Make a move first \u2014 Why explains the last one")
            return
        }
        if (explainBusy) return
        explainBusy = true
        setCoachOutput("coach thinking\u2026")
        val b64 = android.util.Base64.encodeToString(
            payload.toString().toByteArray(), android.util.Base64.NO_WRAP
        )
        Thread {
            val outcome = runCatching { py("chess_pick.explain('" + b64 + "')") }
            ui.post {
                explainBusy = false
                showCoachResult(outcome)
                saveState()
            }
        }.start()
    }

    // -------------------------------------------------------------- widget --

    private fun analyseForWidget(game: Game) {
        if (busy) return
        busy = true
        setStatus("Analysing " + game.opponent + " for the widget\u2026")
        Thread {
            val outcome = runCatching { py("chess_pick.main('analyse','" + game.id + "')") }
            ui.post {
                busy = false
                val r = outcome.getOrNull()
                if (r == null || !r.optBoolean("ok")) {
                    setStatus("Widget not updated: " + (r?.optString("error") ?: outcome.exceptionOrNull()?.message ?: "?"))
                    return@post
                }
                ChessWidgetProvider.refresh(this)
                Toast.makeText(
                    this,
                    r.optString("opponent") + " \u00b7 " + r.optString("source") + " " +
                            String.format("%+.2f", r.optDouble("eval", 0.0)),
                    Toast.LENGTH_SHORT
                ).show()
                setStatus("Widget updated \u00b7 " + r.optString("source") + " " +
                        String.format("%+.2f", r.optDouble("eval", 0.0)))
            }
        }.start()
    }

    // --------------------------------------------------------------- python --

    private fun py(expr: String): JSONObject {
        var last: Throwable? = null
        for (attempt in 0 until 2) {
            try {
                return pyOnce(expr)
            } catch (t: Throwable) {
                last = t
                if (attempt == 0) {
                    try {
                        Thread.sleep(700)
                        runBlocking { PyRuntime.warmUp() }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        throw last ?: IllegalStateException("python failed")
    }

    private fun pyOnce(expr: String, prelude: String? = null): JSONObject {
        val work = File(filesDir, "work").absolutePath
        val pylibs = File(filesDir, "pylibs").absolutePath
        val code = buildString {
            append("import sys, json\n")
            append("for p in ('").append(work).append("', '").append(pylibs).append("'):\n")
            append("    sys.path.insert(0, p)\n")
            if (prelude == null) append("import chess_pick\n") else append(prelude).append("\n")
            // no redirect_stdout: it replaces the worker stream and runtime.py then
            // dies on sys.stdout.unbind(); the RESULT marker is parsed by prefix anyway
            append("_res = ").append(expr).append("\n")
            append("print('RESULT' + json.dumps(_res, ensure_ascii=False))\n")
        }
        val out = runBlocking { PyRuntime.exec(code, CALL_TIMEOUT_MS) }.output
        val line = out.lineSequence().lastOrNull { it.startsWith("RESULT") }
            ?: throw IllegalStateException(out.trim().takeLast(200).ifBlank { "no output from the python worker" })
        return JSONObject(line.substring("RESULT".length))
    }

    private companion object {
        /** The ad-hoc position is a row in the list like any game, so it survives a refresh. */
        const val ADHOC = "adhoc"
        val ARCHIVE_PY = """
import base64, io, chess.pgn

def archive_positions(encoded):
    game = chess.pgn.read_game(io.StringIO(base64.b64decode(encoded).decode("utf-8")))
    if game is None or game.errors:
        raise ValueError("Unreadable PGN")
    board = game.board()
    if not board.is_valid() or board.chess960 or type(board).__name__ != "Board":
        raise ValueError("Unsupported starting position")
    positions = [["Starting position", board.fen()]]
    for move in game.mainline_moves():
        number = str(board.fullmove_number) + (". " if board.turn else "... ")
        label = number + board.san(move)
        board.push(move)
        positions.append([label, board.fen()])
    return {"positions": positions}
""".trimIndent()
        const val ME = "ConfirmableMotorcycle"
        const val CALL_TIMEOUT_MS = 120_000L
        const val SQUARES = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!?"
        const val BG = "#1B1B1B"
        const val TEXT = "#ECEAE6"
        const val MUTED = "#8A8782"
        const val COACH = "#BFD3A6"
    }
}
