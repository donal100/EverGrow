package com.niki914.zafiro.app.chess

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread

class NearbyChessActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var info: TextView
    private lateinit var games: Spinner
    private var titleChoice = NearbyTitle.CHESS
    private lateinit var share: Button
    private lateinit var nearby: Button
    private lateinit var samePhone: Button
    private lateinit var web: WebView
    private var local: NearbyChessServer? = null
    private var lan: NearbyChessServer? = null
    private var hotspot: WifiManager.LocalOnlyHotspotReservation? = null
    private var invite: AlertDialog? = null
    private var disposed = false
    private var started = false
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The live game and hotspot belong to this Activity, not to a background service.
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        setContentView(root)
        info = TextView(this).apply { setPadding(dp(12), dp(10), dp(12), dp(4)); text = "Nearby Games · no account or internet" }
        root.addView(info)
        games = Spinner(this).apply {
            adapter = ArrayAdapter(this@NearbyChessActivity, android.R.layout.simple_spinner_dropdown_item,
                NearbyTitle.entries.map { it.title })
            contentDescription = "Choose a game"
        }
        root.addView(games)
        nearby = button("Host nearby game") { requestHotspotPermission() }
        samePhone = button("Pass and play on this phone") { startGame(false) }
        share = button("Invite player · Wi-Fi and game QR codes") { showInvite() }
        share.visibility = android.view.View.GONE
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.setSupportMultipleWindows(false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
            }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun button(title: String, action: () -> Unit): Button = Button(this).also {
        it.text = title
        it.setOnClickListener { action() }
        root.addView(it)
    }
    private fun requestHotspotPermission() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (checkSelfPermission(permissions[0]) == PackageManager.PERMISSION_GRANTED) startGame(true)
        else requestPermissions(permissions, 61)
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 61 || disposed) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startGame(true)
        else info.text = "Wi-Fi permission is needed to host. Pass and play works without it."
    }

    private fun asset(name: String) = assets.open("nearby-chess/$name").bufferedReader().use { it.readText() }
    private fun startGame(remote: Boolean) {
        if (started || disposed) return
        started = true
        titleChoice = NearbyTitle.entries[games.selectedItemPosition.coerceAtLeast(0)]
        val selected = titleChoice
        games.visibility = android.view.View.GONE
        failed = false
        nearby.visibility = android.view.View.GONE
        samePhone.visibility = android.view.View.GONE
        info.text = if (remote) "Starting local Wi-Fi…" else "Starting pass and play…"
        thread(name = "nearby-chess-setup") {
            runCatching {
                val isChess = selected == NearbyTitle.CHESS
                // Optional personal artwork stays on the host, outside source and APKs.
                val stones = if (selected == NearbyTitle.SCHOTTEN) runCatching {
                    val sprite = java.io.File(filesDir, "downloads/schotten-stones.png")
                    if (sprite.length() in 24L..1_048_576L) sprite.readBytes().takeIf { bytes ->
                        bytes.size in 24..1_048_576 && bytes.copyOfRange(0, 8).contentEquals(
                            byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
                        )
                    } else null
                }.getOrNull() else null
                val game = NearbyGame(asset(if (isChess) "chess.js" else "games.js"), selected, stones)
                val pages = mapOf(
                    "" to ("text/html" to asset(if (isChess) "index.html" else "games.html")),
                    "board.js" to ("text/javascript" to asset(if (isChess) "board.js" else "games-ui.js")),
                    "board.css" to ("text/css" to asset(if (isChess) "board.css" else "games.css")),
                )
                val server = openServer("127.0.0.1", game, false, pages)
                val before = if (remote) wifiAddresses() else emptySet()
                ui.post {
                    if (disposed) { closeServer(server); return@post }
                    local = server
                    if (remote) startWifi(before, game, pages)
                    else { info.text = "Pass and play · take turns on this phone"; web.loadUrl(server.link(game.together)) }
                }
            }.onFailure { ui.post { if (!disposed) fail("Couldn’t start the local game.") } }
        }
    }

    private fun openServer(address: String, game: NearbyGame, guest: Boolean, pages: Map<String, Pair<String, String>>) =
        NearbyChessServer(address, game, guest, pages).apply {
            try { start(3500, true) } catch (e: Exception) { stop(); throw e }
        }

    private fun wifiAddresses(): Set<String> = runCatching {
        val all = NetworkInterface.getNetworkInterfaces() ?: return@runCatching emptySet()
        all.toList().filter { iface ->
            iface.isUp && iface.name.lowercase().let { name ->
                listOf("wlan", "swlan", "ap", "softap", "wifi").any { name.startsWith(it) }
            }
        }.flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }.toSet()
    }.getOrDefault(emptySet())

    private fun startWifi(before: Set<String>, game: NearbyGame, pages: Map<String, Pair<String, String>>) {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifi == null) { fail("This phone can’t create a local Wi-Fi network."); return }
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                    if (disposed || failed) { reservation.close(); return }
                    hotspot = reservation
                    thread(name = "nearby-chess-wifi") {
                        val server = runCatching {
                            // Bind only to the new hotspot interface, never home/airline Wi-Fi or mobile data.
                            for (attempt in 0 until 25) {
                                val ip = (wifiAddresses() - before).singleOrNull()
                                if (ip != null) return@runCatching openServer(ip, game, true, pages)
                                Thread.sleep(200)
                            }
                            error("Hotspot address unavailable")
                        }.getOrNull()
                        ui.post {
                            if (disposed || hotspot !== reservation || failed) { closeServer(server); return@post }
                            if (server == null) { fail("Couldn’t find the local Wi-Fi address. If you’re in airplane mode, turn Wi-Fi back on and retry."); return@post }
                            lan = server
                            guestLink = server.link(game.black)
                            share.visibility = android.view.View.VISIBLE
                            info.text = "${game.title.title} · keep this screen open"
                            web.loadUrl(local!!.link(game.white))
                            showInvite()
                        }
                    }
                }
                override fun onFailed(reason: Int) {
                    if (!disposed) fail("Local Wi-Fi couldn’t start ($reason). Turn Wi-Fi on and check that another hotspot isn’t running.")
                }
                override fun onStopped() { if (!disposed && hotspot != null) fail("The local Wi-Fi network stopped. Start a new nearby game to reconnect.") }
            }, ui)
        } catch (_: Exception) { fail("Android couldn’t start local Wi-Fi. Check Wi-Fi and app permissions.") }
    }

    private var guestLink: String? = null
    private fun showInvite() {
        val res = hotspot ?: return
        val url = guestLink ?: return
        val (ssid, password, sae) = if (Build.VERSION.SDK_INT >= 30) {
            val cfg = res.softApConfiguration ?: return
            Triple(cfg.ssid.orEmpty(), cfg.passphrase.orEmpty(), cfg.securityType == android.net.wifi.SoftApConfiguration.SECURITY_TYPE_WPA3_SAE)
        } else {
            @Suppress("DEPRECATION") val cfg = res.wifiConfiguration ?: return
            Triple(cfg.SSID.orEmpty(), cfg.preSharedKey.orEmpty(), false)
        }
        fun escape(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:").replace(",", "\\,").replace("\"", "\\\"")
        val wifiType = if (password.isEmpty()) "nopass" else if (sae) "SAE" else "WPA"
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(12)) }
        fun label(text: String) { body.addView(TextView(this).apply { this.text = text; setTextIsSelectable(true) }) }
        fun qr(text: String) {
            val size = 384
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
            body.addView(ImageView(this).apply {
                setImageBitmap(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(-1, dp(150)))
        }
        label("1 · Guest: scan to join Wi-Fi (or join in Settings)\nNetwork: $ssid\nPassword: $password")
        qr("WIFI:T:$wifiType;S:${escape(ssid)};P:${escape(password)};;")
        label("2 · Scan to open the board. If warned there’s no internet, stay connected.")
        qr(url)
        label(url)
        invite?.dismiss()
        invite = AlertDialog.Builder(this).setTitle("Invite a nearby player")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Back to board", null).show()
    }

    private fun closeServer(server: NearbyChessServer?) { if (server != null) thread(name = "nearby-chess-stop") { server.stop() } }
    private fun clearSession() {
        invite?.dismiss(); invite = null
        closeServer(lan); lan = null
        closeServer(local); local = null
        val res = hotspot; hotspot = null
        runCatching { res?.close() }
        guestLink = null
    }
    private fun fail(message: String) {
        failed = true
        clearSession()
        web.loadUrl("about:blank")
        started = false
        info.text = message
        games.visibility = android.view.View.VISIBLE
        nearby.visibility = android.view.View.VISIBLE
        samePhone.visibility = android.view.View.VISIBLE
        share.visibility = android.view.View.GONE
    }
    override fun onDestroy() {
        disposed = true
        clearSession()
        root.removeView(web)
        web.destroy()
        super.onDestroy()
    }
}
