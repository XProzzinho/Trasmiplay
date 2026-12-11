package com.geanalves.transmiplay

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * YouTube tocando também no celular ("Este celular"), escondido e no mesmo relógio das TVs.
 * Usa o mesmo player da TV (yt.html), só que sem imagem: só o som sai.
 */
object PhoneYt {
    private const val TOLERANCE = 450L
    private val ui = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var pageReady = false
    private var pending: String? = null
    private var loadedSession = -1
    private var loadedId = ""

    private var state = -1          // -1 nada, 0 acabou, 1 tocando, 2 pausado, 3 carregando, 5 pronto
    private var pos = 0L
    private var posAt = 0L
    private var playingSince = 0L
    private var lastStamp = 0L
    private val diffs = ArrayDeque<Long>()
    private var correctAfter = 0L
    private var holdUntil = 0L
    private var seekCooldown = 0L
    private var startScheduled = false
    var error: String? = null; private set

    /** o WebView precisa estar numa tela pra tocar: fica 1 pixel escondido na tela principal */
    fun attach(root: ViewGroup) {
        val w = web ?: create(root.context.applicationContext).also { web = it }
        (w.parent as? ViewGroup)?.removeView(w)
        root.addView(w, 0, FrameLayout.LayoutParams(2, 2))
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * WebView que não "percebe" que o app foi minimizado: assim o YouTube continua tocando
     * com o app em segundo plano (o serviço da transmissão mantém o app vivo).
     */
    private class BackgroundWebView(ctx: Context) : WebView(ctx) {
        override fun onWindowVisibilityChanged(visibility: Int) {
            if (visibility != View.GONE) super.onWindowVisibilityChanged(View.VISIBLE)
        }
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, View.VISIBLE)
        }
    }

    private fun create(ctx: Context): WebView = BackgroundWebView(ctx).apply {
        alpha = 0.01f
        isFocusable = false
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        webChromeClient = WebChromeClient()
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                pageReady = true
                pending?.let { evaluateJavascript("load('$it')", null) }
                pending = null
            }
        }
        addJavascriptInterface(Bridge(), "Android")
    }

    private fun js(s: String) { web?.evaluateJavascript(s, null) }

    fun stop() {
        if (loadedSession == -1) return
        js("stopVideo()")
        loadedSession = -1; loadedId = ""; state = -1; startScheduled = false
        ui.removeCallbacks(startRun)
    }

    private val startRun = Runnable { startScheduled = false; js("play()") }

    /** chamado pelo PhoneSpeaker a cada 50 ms quando está tocando um vídeo do YouTube */
    fun sync(cur: Hub.Item, adj: Int) {
        val w = web ?: return
        val now = SystemClock.elapsedRealtime()
        if (loadedSession != Hub.sessionId || loadedId != cur.url) {
            loadedSession = Hub.sessionId; loadedId = cur.url
            state = -1; pos = 0; playingSince = 0; diffs.clear(); correctAfter = 0; holdUntil = 0; error = null
            startScheduled = false; ui.removeCallbacks(startRun)
            if (w.url == null) {
                val html = w.context.assets.open("yt.html").bufferedReader().readText()
                w.loadDataWithBaseURL("https://com.geanalves.transmiplay", html, "text/html", "utf-8", null)
            }
            val id = cur.url.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
            if (pageReady) js("load('$id')") else pending = id
            return
        }
        val clock = Hub.now() - adj
        val est = if (state == 1) pos + (now - posAt) else pos

        if (!Hub.playing) {
            ui.removeCallbacks(startRun); startScheduled = false
            if (state == 1 || state == 3) js("pause()")
            playingSince = 0
            if (abs(est - Hub.basePos) > 1000 && now > seekCooldown && state != -1) { js("seek(${Hub.basePos})"); seekCooldown = now + 1500 }
            return
        }
        if (clock < Hub.baseAt) {
            if (state == 1 && !startScheduled) js("pause()")
            playingSince = 0
            if (abs(est - Hub.basePos) > 400 && now > seekCooldown && state != -1) { js("seek(${Hub.basePos})"); seekCooldown = now + 800 }
            val wait = Hub.baseAt - clock
            if (wait < 300 && !startScheduled) { startScheduled = true; ui.postDelayed(startRun, wait) }
            return
        }
        if (startScheduled || state == 0) return
        val target = Hub.basePos + (clock - Hub.baseAt)
        if (state != 1) {
            if (now < holdUntil) return
            playingSince = 0
            if (state != 3 && now > seekCooldown) {
                if (abs(est - target) > 2500) js("seek(${target + 1200}); play()") else js("play()")
                seekCooldown = now + 2500
            }
            return
        }
        if (playingSince == 0L) { playingSince = now; diffs.clear() }
        // mesma correção da TV: junta medidas, usa a do meio e só corrige diferença grande
        if (posAt != lastStamp) {
            lastStamp = posAt
            diffs.addLast(est - target)
            while (diffs.size > 20) diffs.removeFirst()
        }
        if (now - playingSince < 5000 || now < correctAfter || diffs.size < 15) return
        val diff = diffs.sorted()[diffs.size / 2]
        when {
            diff < -TOLERANCE && now > seekCooldown -> {
                js("seek(${target + 1500})")
                seekCooldown = now + 20_000; correctAfter = now + 8000; diffs.clear()
            }
            diff > TOLERANCE -> {
                js("pause()")
                val hold = diff.coerceAtMost(4000)
                holdUntil = now + hold
                ui.postDelayed({ if (Hub.playing && loadedSession == Hub.sessionId) js("play()") }, hold)
                correctAfter = now + diff + 20_000; diffs.clear()
            }
        }
    }

    private class Bridge {
        @JavascriptInterface
        fun onState(st: Int, posMs: Double, durMs: Double) {
            val t = SystemClock.elapsedRealtime()
            ui.post { state = st; pos = posMs.toLong(); posAt = t }
        }
        @JavascriptInterface fun onPrimed() {}
        @JavascriptInterface fun onRates(json: String) {}
        @JavascriptInterface
        fun onError(code: String) {
            ui.post {
                error = when (code) {
                    "101", "150", "152", "153" -> "Esse vídeo não deixa tocar fora do YouTube"
                    else -> "O YouTube não deixou tocar aqui (erro $code)"
                }
                Hub.notifyUi()
            }
        }
    }
}
