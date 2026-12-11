package com.geanalves.transmiplay

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * IA de música: a pessoa fala ou escreve o pedido ("toca Evidências do Chitãozinho"),
 * a IA entende o que é a música, procura no YouTube e põe pra tocar nas TVs.
 * Funciona sem chave de API.
 */
object MusicAi {
    data class Found(val id: String, val title: String, val channel: String, val durMs: Long)

    private val FILLER = listOf(
        "ia", "jarvis", "ei", "oi", "olá", "ola", "por favor", "por gentileza", "pra mim", "para mim", "pra nós", "pra gente",
        "toca", "toque", "tocar", "coloca", "coloque", "colocar", "põe", "poe", "põem", "bota", "bote", "botar",
        "manda", "mande", "solta", "solte", "quero ouvir", "quero escutar", "eu quero", "quero", "queria", "procura", "procure",
        "pesquisa", "pesquise", "a música", "a musica", "uma música", "uma musica", "música", "musica", "o som", "som", "aí", "ai", "agora",
    )

    /** tira as palavras de pedido e deixa só o nome da música/cantor */
    fun clean(raw: String): String {
        var s = " " + raw.lowercase().replace(Regex("[!?.,;:]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        var changed = true
        while (changed) {
            changed = false
            for (f in FILLER.sortedByDescending { it.length }) {
                val p = " $f "
                if (s.startsWith(p)) { s = " " + s.removePrefix(p); changed = true }
                if (s.endsWith(p)) { s = s.removeSuffix(p) + " "; changed = true }
            }
        }
        // "evidências do chitãozinho" -> "evidências chitãozinho" fica melhor na busca
        s = s.replace(Regex(" (do|da|de|dos|das) (?=\\S)"), " ").replace(Regex("\\s+"), " ").trim()
        return s.ifBlank { raw.trim() }
    }

    /** procura no YouTube e devolve as melhores opções (sem ao vivo, sem vídeo enorme) */
    fun search(query: String, max: Int = 5): List<Found> {
        val c = URL("https://www.youtube.com/results?hl=pt-BR&gl=BR&search_query=" + URLEncoder.encode(query, "UTF-8"))
            .openConnection() as HttpURLConnection
        c.connectTimeout = 7000; c.readTimeout = 9000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
        c.setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
        c.setRequestProperty("Cookie", "CONSENT=YES+1; SOCS=CAI")
        val html = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        return parse(html).take(max)
    }

    fun parse(html: String): List<Found> {
        val start = html.indexOf("ytInitialData").let { if (it < 0) return emptyList() else html.indexOf('{', it) }
        val end = html.indexOf(";</script>", start)
        if (start < 0 || end < 0) return emptyList()
        val root = try { JSONObject(html.substring(start, end)) } catch (_: Exception) { return emptyList() }
        val out = mutableListOf<Found>()
        walk(root, out)
        return out.distinctBy { it.id }
    }

    private fun walk(node: Any?, out: MutableList<Found>) {
        when (node) {
            is JSONObject -> {
                node.optJSONObject("videoRenderer")?.let { v -> toFound(v)?.let { out += it } }
                val keys = node.keys()
                while (keys.hasNext()) { val k = keys.next(); if (k != "videoRenderer") walk(node.opt(k), out) }
            }
            is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), out)
        }
    }

    private fun toFound(v: JSONObject): Found? {
        val id = v.optString("videoId").takeIf { it.length == 11 } ?: return null
        val title = v.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
            ?: v.optJSONObject("title")?.optString("simpleText") ?: return null
        val len = v.optJSONObject("lengthText")?.optString("simpleText") ?: return null // sem duração = ao vivo
        val ms = len.split(':').fold(0L) { acc, p -> acc * 60 + (p.toLongOrNull() ?: 0) } * 1000
        if (ms <= 0 || ms > 15 * 60_000) return null // pula vídeo de horas (coletâneas)
        val ch = v.optJSONObject("ownerText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
        return Found(id, title, ch, ms)
    }

    /** entende o pedido e acha a melhor música (null se não achou) */
    fun find(raw: String): Found? {
        val q = clean(raw)
        if (q.isBlank()) return null
        return search(q).firstOrNull() ?: search("$q música").firstOrNull()
    }

    fun toItem(f: Found, by: String? = null) = Hub.Item("youtube", f.id, f.title.take(80), durMs = f.durMs, by = by)
}
