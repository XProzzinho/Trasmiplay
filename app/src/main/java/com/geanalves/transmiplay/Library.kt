package com.geanalves.transmiplay

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * Playlists e "Mais tocadas": guarda as músicas que o usuário salva em listas
 * e conta quantas vezes cada música tocou.
 */
object Library {
    data class Song(
        val kind: String, val url: String, val title: String,
        val thumb: String? = null, val dur: Long = 0, val uri: String? = null, val mime: String? = null,
    ) {
        val key: String get() = uri ?: "$kind:$url"
        fun toJson(): JSONObject = JSONObject().put("kind", kind).put("url", url).put("title", title).put("dur", dur).apply {
            thumb?.let { put("thumb", it) }; uri?.let { put("uri", it) }; mime?.let { put("mime", it) }
        }
        fun toItem(): Hub.Item = Hub.Item(kind, url, title, uri = uri?.let { Uri.parse(it) }, durMs = dur, mime = mime,
            thumb = thumb ?: if (kind == "youtube") "https://i.ytimg.com/vi/$url/mqdefault.jpg" else null)

        companion object {
            fun from(j: JSONObject) = Song(
                j.optString("kind"), j.optString("url"), j.optString("title"),
                j.optString("thumb").ifBlank { null }, j.optLong("dur"),
                j.optString("uri").ifBlank { null }, j.optString("mime").ifBlank { null },
            )
            /** só dá pra guardar o que toca de novo sozinho: YouTube, música do celular e links diretos */
            fun from(it: Hub.Item): Song? {
                if (it.proxy || it.headers.isNotEmpty() || it.kind == "iptv") return null
                if (it.kind != "youtube" && it.kind != "media") return null
                return Song(it.kind, it.url, it.title, it.thumb, it.durMs, it.uri?.toString(), it.mime)
            }
        }
    }

    data class Playlist(val name: String, val songs: List<Song>)
    data class Played(val song: Song, val times: Int, val last: Long)

    private fun prefs() = Hub.app.getSharedPreferences("transmiplay", Context.MODE_PRIVATE)
    private val lock = Any()

    // ---------------------------------------------------------------- mais tocadas

    /** conta uma vez cada música que começou a tocar */
    fun count(item: Hub.Item) = synchronized(lock) {
        val s = Song.from(item) ?: return
        // conta música: YouTube, música do celular e as enviadas na festa (vídeos de site não)
        if (s.kind != "youtube" && s.uri == null && !s.url.startsWith("file:")) return
        if (s.url.startsWith("file:")) return // arquivo da festa some depois: não dá pra tocar de novo
        val all = statsJson()
        val o = all.optJSONObject(s.key) ?: JSONObject()
        o.put("song", s.toJson()).put("n", o.optInt("n") + 1).put("last", System.currentTimeMillis())
        all.put(s.key, o)
        // não deixa crescer pra sempre: guarda as 300 mais tocadas
        if (all.length() > 300) {
            val keep = played(all).take(250).map { it.song.key }.toSet()
            all.keys().asSequence().toList().filter { it !in keep }.forEach { all.remove(it) }
        }
        prefs().edit().putString("stats", all.toString()).apply()
    }

    private fun statsJson(): JSONObject = try { JSONObject(prefs().getString("stats", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }

    private fun played(all: JSONObject): List<Played> =
        all.keys().asSequence().mapNotNull { k ->
            all.optJSONObject(k)?.let { o -> o.optJSONObject("song")?.let { Played(Song.from(it), o.optInt("n"), o.optLong("last")) } }
        }.sortedWith(compareByDescending<Played> { it.times }.thenByDescending { it.last }).toList()

    fun mostPlayed(max: Int = 30): List<Played> = synchronized(lock) { played(statsJson()).take(max) }

    fun forgetPlayed(s: Song) = synchronized(lock) {
        val all = statsJson(); all.remove(s.key)
        prefs().edit().putString("stats", all.toString()).apply()
    }

    // ---------------------------------------------------------------- playlists

    private fun listsJson(): JSONArray = try { JSONArray(prefs().getString("playlists", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
    private fun save(a: JSONArray) = prefs().edit().putString("playlists", a.toString()).apply()

    fun playlists(): List<Playlist> = synchronized(lock) {
        val a = listsJson()
        (0 until a.length()).mapNotNull { i ->
            a.optJSONObject(i)?.let { o ->
                val s = o.optJSONArray("songs") ?: JSONArray()
                Playlist(o.optString("name"), (0 until s.length()).mapNotNull { k -> s.optJSONObject(k)?.let { Song.from(it) } })
            }
        }
    }

    fun playlist(name: String): Playlist? = playlists().firstOrNull { it.name == name }

    private fun edit(f: (JSONArray) -> Unit) = synchronized(lock) { val a = listsJson(); f(a); save(a) }
    private fun find(a: JSONArray, name: String): JSONObject? =
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("name") == name }

    /** cria a playlist; devolve false se já existe uma com esse nome */
    fun create(name: String): Boolean {
        var ok = false
        edit { a -> if (find(a, name) == null) { a.put(JSONObject().put("name", name).put("songs", JSONArray())); ok = true } }
        return ok
    }

    fun rename(old: String, new: String): Boolean {
        var ok = false
        edit { a -> if (find(a, new) == null) find(a, old)?.let { it.put("name", new); ok = true } }
        return ok
    }

    fun delete(name: String) = edit { a ->
        val i = (0 until a.length()).firstOrNull { a.optJSONObject(it)?.optString("name") == name } ?: return@edit
        a.remove(i)
    }

    /** põe a música na playlist; devolve false se ela já estava lá */
    fun add(name: String, s: Song): Boolean {
        var ok = false
        edit { a ->
            val p = find(a, name) ?: return@edit
            val songs = p.optJSONArray("songs") ?: JSONArray().also { p.put("songs", it) }
            if ((0 until songs.length()).none { songs.optJSONObject(it)?.let { o -> Song.from(o).key } == s.key }) {
                songs.put(s.toJson()); ok = true
            }
        }
        return ok
    }

    fun removeAt(name: String, index: Int) = edit { a ->
        val songs = find(a, name)?.optJSONArray("songs") ?: return@edit
        if (index in 0 until songs.length()) songs.remove(index)
    }

    // ---------------------------------------------------------------- tocar

    /** toca a lista: a primeira já começa e as outras vão pra fila (ou tudo pra fila) */
    fun play(songs: List<Song>, shuffle: Boolean = false, append: Boolean = false) {
        val l = (if (shuffle) songs.shuffled() else songs).map { it.toItem() }
        if (l.isEmpty()) return
        val g = if (Party.on) Party.group else null
        if (append) { l.forEach { if (g != null) Hub.enqueueIn(g, it) else Hub.enqueue(it) }; return }
        if (g == null) {
            Hub.clearQueue()
            Hub.playItem(l.first())
            l.drop(1).forEach { Hub.enqueue(it) }
        } else l.forEach { Hub.enqueueIn(g, it) }
    }
}
