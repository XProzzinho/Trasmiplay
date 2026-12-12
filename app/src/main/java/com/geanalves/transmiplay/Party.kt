package com.geanalves.transmiplay

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Modo festa: os amigos abrem uma página no celular deles (mesmo Wi-Fi, pelo QR code)
 * e põem links ou músicas do próprio celular na fila.
 */
object Party {
    private const val MAX_UPLOAD = 150L * 1024 * 1024
    private fun prefs() = Hub.app.getSharedPreferences("transmiplay", Context.MODE_PRIVATE)

    // festa ligada por padrão: o QR já aparece na tela inicial do Simul TV
    // ("party_on2": quem tinha encerrado a festa numa versão antiga volta com ela ligada)
    val on: Boolean get() = prefs().getBoolean("party_on2", true) && Hub.centralTv() == null

    // ---------------------------------------------------------------- festa da TV central

    /** manda um ajuste pra festa da TV central */
    fun tvCfg(j: JSONObject) { Hub.centralTv()?.send(j.put("t", "tvpartycfg")) }

    /** põe um vídeo do YouTube na fila da festa da TV central (pelo endereço dela) */
    fun requestOnTv(videoId: String, by: String?): String? {
        val tv = Hub.centralTv() ?: return "Nenhuma TV com a festa ligada"
        val url = tv.party?.optString("url")?.takeIf { it.startsWith("http") } ?: return "A TV ainda não mandou o endereço da festa"
        return try {
            val c = java.net.URL("$url/link").openConnection() as java.net.HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 4000; c.readTimeout = 15000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            val pin = tv.party?.optString("pin") ?: ""
            val body = "u=" + java.net.URLEncoder.encode("https://youtu.be/$videoId", "UTF-8") +
                "&n=" + java.net.URLEncoder.encode(by ?: "", "UTF-8") + "&pin=" + pin
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code in 200..299) null else (try { JSONObject(txt).optString("erro") } catch (_: Exception) { "" }).ifBlank { "A TV não aceitou (erro $code)" }
        } catch (_: Exception) { "Não consegui falar com a TV" }
    }
    /** grupo de TVs que recebe as músicas da festa */
    val group: String get() = prefs().getString("party_group", null)?.takeIf { it in Hub.groups } ?: Hub.active.group
    @Volatile var added = 0; private set

    /** estilos da tela de festa na TV: chave, nome, descrição */
    val STYLES = listOf(
        Triple("luzes", "Show de luzes", "Palco escuro, luzes coloridas e confete"),
        Triple("neon", "Neon roxo", "Laser roxo e ciano, bordas brilhando"),
        Triple("laser", "Laser verde", "Estilo balada eletrônica, painel de DJ"),
        Triple("claro", "Claro", "Branco e azul, igual ao app"),
    )
    val style: String get() = prefs().getString("party_style", "luzes") ?: "luzes"
    fun setStyle(s: String) {
        prefs().edit().putString("party_style", s).apply()
        Thread { try { pushToTvs() } catch (_: Exception) {} }.start()
        Hub.notifyUi()
    }

    /** amostra de cor de cada estilo (pros botões de escolher) */
    fun swatch(key: String, r: Float): android.graphics.drawable.GradientDrawable {
        val c = when (key) {
            "neon" -> intArrayOf(0xFF0B0418.toInt(), 0xFFA855F7.toInt(), 0xFF22D3EE.toInt())
            "laser" -> intArrayOf(0xFF030805.toInt(), 0xFF16A34A.toInt(), 0xFF4ADE80.toInt())
            "claro" -> intArrayOf(0xFFF7FAFE.toInt(), 0xFFDBEAFE.toInt(), 0xFF2563EB.toInt())
            else -> intArrayOf(0xFF050816.toInt(), 0xFFEC4899.toInt(), 0xFF3B82F6.toInt())
        }
        return android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR, c).apply { cornerRadius = r }
    }

    fun setOn(v: Boolean) {
        prefs().edit().putBoolean("party_on2", v).putString("party_group", Hub.active.group).apply()
        if (!v) dir().listFiles()?.forEach { f -> if (Hub.allSessions().none { it.current?.url?.endsWith(f.name) == true }) f.delete() }
        Hub.notifyUi()
    }

    fun url(): String? = Hub.localIp()?.let { "http://$it:${Proto.HTTP_PORT}/festa" }

    // ---------------------------------------------------------------- ajustes da festa

    /** DJ automático: quando a fila acaba, escolhe a próxima sozinho */
    var autoDj: Boolean
        get() = prefs().getBoolean("party_auto", true)
        set(v) { prefs().edit().putBoolean("party_auto", v).apply(); Hub.notifyUi() }
    /** quantas músicas cada pessoa pode ter na fila ao mesmo tempo */
    var limit: Int
        get() = prefs().getInt("party_limit", 3)
        set(v) { prefs().edit().putInt("party_limit", v.coerceIn(1, 20)).apply(); Hub.notifyUi() }
    /** senha do dono da festa (pular, tirar, subir música pela página) */
    val pin: String get() = prefs().getString("party_pin", null) ?: (1000 + java.util.Random().nextInt(9000)).toString().also {
        prefs().edit().putString("party_pin", it).apply()
    }
    fun newPin() { prefs().edit().putString("party_pin", (1000 + java.util.Random().nextInt(9000)).toString()).apply(); Hub.notifyUi() }

    // ---------------------------------------------------------------- quem pediu, repetidas e ranking

    private val who = java.util.WeakHashMap<Hub.Item, String>()          // quem mandou cada música (nome ou celular)
    private val played = LinkedHashMap<String, Long>()                     // música -> quando tocou
    private val people = LinkedHashMap<String, Int>()                      // nome -> quantas pediu (na festa de hoje)
    private val bestLiked = LinkedHashMap<String, Int>()                   // música -> mais curtidas que teve
    private const val REPEAT_MS = 45 * 60_000L

    private fun keyOf(it: Hub.Item) = if (it.kind == "youtube") "yt:${it.url}" else it.url

    fun notePlayed(item: Hub.Item) = synchronized(played) {
        played[keyOf(item)] = System.currentTimeMillis()
        if (played.size > 200) played.remove(played.keys.first())
    }

    /** confere se pode pôr na fila: limite por pessoa e sem música repetida (null = pode) */
    private fun guard(item: Hub.Item, id: String, admin: Boolean): String? {
        val s = Hub.sessionFor(group)
        val k = keyOf(item)
        if (s.current?.let { keyOf(it) } == k) return "Essa está tocando agora! 🎶"
        if (s.queue.any { keyOf(it) == k }) return "Essa já está na fila 😉"
        if (admin) return null
        val last = synchronized(played) { played[k] }
        if (last != null && System.currentTimeMillis() - last < REPEAT_MS) return "Essa tocou agora há pouco. Escolhe outra!"
        val mine = s.queue.count { q -> synchronized(who) { who[q] } == id }
        if (mine >= limit) return "Você já tem $mine música${if (mine == 1) "" else "s"} na fila. Espera uma tocar pra pedir outra!"
        return null
    }

    private fun idOf(by: String?, ip: String) = by?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "ip:$ip"

    /** põe o pedido na fila (depois de conferir), guarda quem pediu e conta no ranking */
    private fun addRequest(item: Hub.Item, by: String?, ip: String, admin: Boolean): String? {
        guard(item, idOf(by, ip), admin)?.let { return it }
        synchronized(who) { who[item] = idOf(by, ip) }
        if (by != null) synchronized(people) { people[by] = (people[by] ?: 0) + 1 }
        Hub.enqueueIn(group, item)
        justAdded(item)
        return null
    }

    // ---------------------------------------------------------------- DJ automático

    @Volatile private var autoBusy = false
    @Volatile private var autoFor = -1

    /** a fila vai acabar: escolhe uma música parecida ou das mais tocadas */
    fun autoNext(cur: Hub.Item) {
        if (autoBusy || autoFor == cur.qid) return
        autoBusy = true; autoFor = cur.qid
        Thread {
            try {
                val s = Hub.sessionFor(group)
                val skip = HashSet<String>().apply {
                    synchronized(played) { played.filterValues { System.currentTimeMillis() - it < REPEAT_MS }.keys.forEach { add(it) } }
                    s.queue.forEach { add(keyOf(it)) }; add(keyOf(cur))
                }
                var pick: Hub.Item? = null
                // metade das vezes: das mais tocadas da casa
                val top = Library.mostPlayed(60).map { it.song }.filter { it.kind == "youtube" && "yt:${it.url}" !in skip }
                if (top.size >= 5 && Math.random() < 0.5) pick = top.take(15).random().toItem()
                // senão: parecida com a que está tocando (mesmo cantor)
                if (pick == null) {
                    val artist = DjIa.speakable(cur.title).substringBefore(" - ").substringBefore(" | ").trim()
                        .split(' ').take(4).joinToString(" ")
                    val found = try { MusicAi.search("$artist música", 10) } catch (_: Exception) { emptyList() }
                    found.filter { "yt:${it.id}" !in skip && !it.title.equals(cur.title, true) }.take(5).randomOrNull()?.let {
                        pick = Hub.Item("youtube", it.id, it.title.take(80), durMs = it.durMs, thumb = MusicAi.cover(it.id), by = Hub.AUTO_DJ)
                    }
                }
                if (pick == null && top.isNotEmpty()) pick = top.random().toItem()
                pick?.let { p ->
                    val item = if (p.auto) p else p.copy(by = Hub.AUTO_DJ)
                    if (Hub.sessionFor(group).queue.isEmpty()) Hub.enqueueIn(group, item)
                }
            } catch (_: Exception) {
            } finally { autoBusy = false }
        }.start()
    }

    // ---------------------------------------------------------------- ranking da festa (aparece na TV)

    private fun rankJson(): JSONObject {
        val ppl = synchronized(people) { people.entries.sortedByDescending { it.value }.take(3) }
        val songs = synchronized(bestLiked) { bestLiked.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(3) }
        return JSONObject()
            .put("people", JSONArray().apply { ppl.forEach { put(JSONObject().put("n", it.key).put("c", it.value)) } })
            .put("songs", JSONArray().apply { songs.forEach { put(JSONObject().put("t", it.key).put("l", it.value)) } })
    }

    private fun dir() = File(Hub.app.cacheDir, "festa").apply { mkdirs() }

    fun fileUri(name: String): Uri? {
        val n = java.net.URLDecoder.decode(name, "UTF-8")
        if (n.contains('/') || n.startsWith(".")) return null
        val f = File(dir(), n)
        return if (f.exists()) Uri.fromFile(f) else null
    }

    fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/mpeg"
    }

    private fun param(q: String, name: String): String? =
        q.split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.let { java.net.URLDecoder.decode(it, "UTF-8") }

    private fun send(out: OutputStream, status: String, mime: String, body: ByteArray) {
        out.write(("HTTP/1.1 $status\r\nContent-Type: $mime\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body); out.flush()
    }

    private fun json(out: OutputStream, j: JSONObject, status: String = "200 OK") =
        send(out, status, "application/json; charset=utf-8", j.toString().toByteArray())

    fun handle(out: OutputStream, method: String, path: String, query: String, inp: InputStream, bodyLen: Long, ip: String = "") {
        // a festa agora é da TV: quem abrir a página do celular vai pra página da TV
        val tvUrl = Hub.centralTv()?.party?.optString("url")?.takeIf { it.startsWith("http") }
        if (tvUrl != null) {
            if (path == "/festa" || path == "/festa/") {
                out.write(("HTTP/1.1 302 Found\r\nLocation: $tvUrl\r\nContent-Length: 0\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
                out.flush(); return
            }
            json(out, JSONObject().put("on", false).put("moved", tvUrl).put("erro", "A festa agora fica na TV. Abrindo a página dela…"), "409 Conflict")
            return
        }
        if (path == "/festa" || path == "/festa/") {
            val html = Hub.app.assets.open("festa.html").use { it.readBytes() }
            send(out, "200 OK", "text/html; charset=utf-8", html)
            return
        }
        if (!on) { json(out, JSONObject().put("on", false).put("erro", "O modo festa está desligado no celular."), "403 Forbidden"); return }
        when (path) {
            "/festa/estado" -> {
                val s = Hub.sessionFor(group)
                val me = param(query, "v") ?: ""
                val q = JSONArray()
                s.queue.forEach {
                    q.put(JSONObject().put("title", it.title).put("by", it.by ?: "").put("thumb", thumbOf(it))
                        .put("q", it.qid).put("likes", it.likes).put("liked", me.isNotEmpty() && me in it.voters).put("auto", it.auto))
                }
                json(out, JSONObject().put("on", true).put("group", group).put("host", Hub.deviceName()).put("limit", limit).put("locked", Hub.tvLock)
                    .put("now", s.current?.let { JSONObject().put("title", it.title).put("by", it.by ?: "").put("playing", s.playing).put("thumb", thumbOf(it)) })
                    .put("queue", q))
            }
            "/festa/link" -> {
                if (method != "POST") { json(out, JSONObject().put("erro", "use POST"), "405 Method Not Allowed"); return }
                val body = readBody(inp, bodyLen.coerceAtMost(8192))
                val url = param(body, "u")?.trim() ?: ""
                val by = param(body, "n")?.trim()?.take(30)?.ifBlank { null }
                if (!url.startsWith("http")) { json(out, JSONObject().put("erro", "Cole um link que comece com http"), "400 Bad Request"); return }
                val yt = Hub.youtubeId(url)
                val item = if (yt != null) Hub.Item("youtube", yt, Hub.youtubeTitle(yt) ?: "YouTube", by = by, thumb = MusicAi.cover(yt))
                else Hub.Item("media", url, Uri.parse(url).lastPathSegment?.take(60) ?: url, by = by,
                    mime = if (url.substringBefore('?').endsWith(".m3u8")) "m3u8" else null)
                addRequest(item, by, ip, param(body, "pin") == pin)?.let { e -> json(out, JSONObject().put("erro", e), "409 Conflict"); return }
                json(out, JSONObject().put("ok", true).put("title", item.title))
            }
            "/festa/ia" -> {
                if (method != "POST") { json(out, JSONObject().put("erro", "use POST"), "405 Method Not Allowed"); return }
                val body = readBody(inp, bodyLen.coerceAtMost(4096))
                val pedido = param(body, "q")?.trim()?.take(120) ?: ""
                val by = param(body, "n")?.trim()?.take(30)?.ifBlank { null }
                val id = param(body, "id")?.trim() ?: ""
                if (id.isNotEmpty()) {
                    // a pessoa escolheu uma da lista
                    val f = MusicAi.byId(id)
                    if (f == null) { json(out, JSONObject().put("erro", "Essa sumiu da lista. Pesquisa de novo."), "404 Not Found"); return }
                    val item = MusicAi.toItem(f, by)
                    addRequest(item, by, ip, param(body, "pin") == pin)?.let { e -> json(out, JSONObject().put("erro", e), "409 Conflict"); return }
                    json(out, JSONObject().put("ok", true).put("title", f.title).put("canal", f.channel))
                    return
                }
                if (pedido.isBlank()) { json(out, JSONObject().put("erro", "Fala qual música você quer"), "400 Bad Request"); return }
                val list = try { MusicAi.findAll(pedido) } catch (_: Exception) { emptyList() }
                if (list.isEmpty()) { json(out, JSONObject().put("erro", "Não achei essa música. Tenta com o nome do cantor junto."), "404 Not Found"); return }
                val arr = org.json.JSONArray()
                list.forEach { f ->
                    arr.put(JSONObject().put("id", f.id).put("title", f.title).put("canal", f.channel)
                        .put("dur", MusicAi.minutes(f.durMs)).put("capa", MusicAi.cover(f.id)))
                }
                json(out, JSONObject().put("ok", true).put("lista", arr))
            }
            "/festa/enviar" -> {
                if (method != "POST") { json(out, JSONObject().put("erro", "use POST"), "405 Method Not Allowed"); return }
                if (bodyLen <= 0 || bodyLen > MAX_UPLOAD) { json(out, JSONObject().put("erro", "Arquivo grande demais (máximo 150 MB)"), "413 Payload Too Large"); return }
                val orig = param(query, "nome") ?: "musica.mp3"
                val ext = orig.substringAfterLast('.', "mp3").lowercase().take(5)
                if (ext !in listOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav", "mp4", "m4v", "webm", "mkv", "mov")) {
                    json(out, JSONObject().put("erro", "Só músicas e vídeos (mp3, m4a, mp4...)"), "415 Unsupported Media Type"); return
                }
                val by = param(query, "por")?.trim()?.take(30)?.ifBlank { null }
                val admin = param(query, "pin") == pin
                val mine = Hub.sessionFor(group).queue.count { q -> synchronized(who) { who[q] } == idOf(by, ip) }
                if (!admin && mine >= limit) {
                    json(out, JSONObject().put("erro", "Você já tem $mine músicas na fila. Espera uma tocar pra mandar outra!"), "409 Conflict"); return
                }
                val f = File(dir(), "f${System.currentTimeMillis()}.$ext")
                f.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var left = bodyLen
                    while (left > 0) {
                        val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        o.write(buf, 0, n); left -= n
                    }
                    if (left > 0) { f.delete(); json(out, JSONObject().put("erro", "O envio parou no meio"), "400 Bad Request"); return }
                }
                val title = orig.substringBeforeLast('.').replace('_', ' ').take(60)
                val item = Hub.Item("media", "file://" + f.absolutePath, title, by = by)
                addRequest(item, by, ip, true)?.let { e -> f.delete(); json(out, JSONObject().put("erro", e), "409 Conflict"); return }
                json(out, JSONObject().put("ok", true).put("title", title))
            }
            "/festa/curtir" -> {
                if (method != "POST") { json(out, JSONObject().put("erro", "use POST"), "405 Method Not Allowed"); return }
                val body = readBody(inp, bodyLen.coerceAtMost(1024))
                val qid = param(body, "q")?.toIntOrNull() ?: -1
                val v = param(body, "v")?.take(40)?.ifBlank { null } ?: "ip:$ip"
                val item = Hub.sessionFor(group).queue.firstOrNull { it.qid == qid }
                if (item == null) { json(out, JSONObject().put("erro", "Essa já saiu da fila"), "404 Not Found"); return }
                val liked = if (v in item.voters) { item.voters.remove(v); false } else { item.voters.add(v); true }
                synchronized(bestLiked) { val k = DjIa.speakable(item.title); bestLiked[k] = maxOf(bestLiked[k] ?: 0, item.likes) }
                Hub.likeReorder(group)
                Thread { Thread.sleep(300); try { pushToTvs() } catch (_: Exception) {} }.start()
                json(out, JSONObject().put("ok", true).put("liked", liked).put("likes", item.likes))
            }
            "/festa/dono" -> {
                if (method != "POST") { json(out, JSONObject().put("erro", "use POST"), "405 Method Not Allowed"); return }
                val body = readBody(inp, bodyLen.coerceAtMost(1024))
                if (param(body, "pin") != pin) { Thread.sleep(800); json(out, JSONObject().put("erro", "Senha errada"), "403 Forbidden"); return }
                val a = param(body, "a") ?: "check"
                when (a) {
                    "check" -> {}
                    "lock" -> Hub.setTvLock(true)
                    "unlock" -> Hub.setTvLock(false)
                    else -> Hub.partyAction(group, a, param(body, "q")?.toIntOrNull() ?: -1)
                }
                Thread { Thread.sleep(400); try { pushToTvs() } catch (_: Exception) {} }.start()
                json(out, JSONObject().put("ok", true))
            }
            else -> json(out, JSONObject().put("erro", "não achei"), "404 Not Found")
        }
        Hub.notifyUi()
    }

    private const val GUESS_MS = 210_000L // duração chutada quando ainda não se sabe (3:30)
    @Volatile private var sentOn = false
    /** último pedido (as TVs mostram a lista na hora, com ele destacado) */
    @Volatile private var lastItem: Hub.Item? = null
    @Volatile private var seq = 0

    private fun justAdded(item: Hub.Item) {
        added++; seq++; lastItem = item
        // mostra logo nas TVs (sem esperar os 2 s)
        Thread { Thread.sleep(300); try { pushToTvs() } catch (_: Exception) {} }.start()
    }

    /** manda pras TVs da festa a fila com quem pediu e quando cada uma toca */
    /** capa da música (YouTube); vazio se não tiver */
    private fun thumbOf(it: Hub.Item): String =
        (it.thumb ?: if (it.kind == "youtube") "https://i.ytimg.com/vi/${it.url}/mqdefault.jpg" else "").replace("hqdefault", "mqdefault")

    fun pushToTvs() {
        if (!on) {
            if (sentOn) { sentOn = false; Hub.sendToAll(JSONObject().put("t", "party").put("on", false)) }
            return
        }
        sentOn = true
        val g = group
        val s = Hub.sessionFor(g)
        val cur = s.current
        var t = if (cur != null) {
            val d = cur.durMs.takeIf { it > 0 } ?: GUESS_MS
            (d - s.position()).coerceAtLeast(0)
        } else 0L
        val items = JSONArray()
        val last = lastItem
        var newIdx = -1
        var newIn = 0L
        s.queue.forEachIndexed { i, it ->
            if (it === last) { newIdx = i; newIn = t }
            if (i < 8) items.put(JSONObject().put("title", it.title).put("by", it.by ?: "").put("in", t)
                .put("thumb", thumbOf(it)).put("likes", it.likes))
            t += it.durMs.takeIf { d -> d > 0 } ?: GUESS_MS
        }
        val playingNew = last != null && cur === last
        val total = t
        val news = last?.let {
            JSONObject().put("seq", seq).put("title", it.title).put("by", it.by ?: "")
                .put("idx", newIdx).put("in", newIn).put("now", playingNew)
        }
        Hub.sendToGroup(g, JSONObject().put("t", "party").put("on", true).put("url", url() ?: "").put("new", news).put("style", style)
            .put("now", cur?.let { JSONObject().put("title", it.title).put("by", it.by ?: "").put("likes", it.likes)
                .put("pos", s.position()).put("dur", it.durMs).put("playing", s.playing) })
            .put("items", items).put("count", s.queue.size).put("left", total).put("rank", rankJson())
            // nada tocando (e sem espelhar tela/caixinha): a TV mostra o QR grande no meio
            .put("idle", !Hub.live && (cur == null || (!s.playing && s.endedHandled))))
    }

    private fun readBody(inp: InputStream, len: Long): String {
        val b = ByteArray(len.toInt())
        var got = 0
        while (got < b.size) { val n = inp.read(b, got, b.size - got); if (n <= 0) break; got += n }
        return String(b, 0, got)
    }
}
