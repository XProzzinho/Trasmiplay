package com.geanalves.transmiplay

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/**
 * DJ da Festa: a voz que responde no celular e anuncia nas TVs a música de agora e a próxima.
 * Com chave da ElevenLabs usa a voz escolhida; sem chave usa a voz do próprio aparelho.
 */
object DjIa {
    /** vozes da ElevenLabs boas pra locutor (todas falam português no modelo multilíngue) */
    val VOICES = listOf(
        Triple("nPczCjzI2devNBz1zQrb", "Brian", "Grave, jeito de locutor de rádio"),
        Triple("IKne3meq5aSn9XLyUdCD", "Charlie", "Animado e descontraído"),
        Triple("TX3LPaxmHKxFdv7VOQHJ", "Liam", "Jovem, cheio de energia"),
        Triple("bIHbv24MWmeRgasZH58o", "Will", "Leve e simpático"),
        Triple("pNInz6obpgDQGcFmaJgB", "Adam", "Grave e firme"),
        Triple("cgSgspJ2msm6clMCkdW9", "Jessica", "Feminina, animada"),
    )

    private fun prefs() = Hub.app.getSharedPreferences("transmiplay", Context.MODE_PRIVATE)
    var key: String
        get() = prefs().getString("dj_key", "") ?: ""
        set(v) = prefs().edit().putString("dj_key", v.trim()).apply()
    var voice: String
        get() = prefs().getString("dj_voice", VOICES[0].first) ?: VOICES[0].first
        set(v) = prefs().edit().putString("dj_voice", v).apply()
    var announce: Boolean
        get() = prefs().getBoolean("dj_announce", true)
        set(v) = prefs().edit().putBoolean("dj_announce", v).apply()
    val voiceName: String get() = VOICES.firstOrNull { it.first == voice }?.second ?: "Brian"

    /** avisa quem estiver mostrando o bonequinho (true = falando) */
    @Volatile var onTalk: ((Boolean) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private fun talk(v: Boolean) { main.post { onTalk?.invoke(v) } }

    // ---------------------------------------------------------------- texto

    /** tira "(Clipe Oficial)", "[Ao Vivo]", "| Canal" etc. pra falar bonito */
    fun speakable(title: String): String = title
        .replace(Regex("""\s*[\(\[][^\)\]]*[\)\]]"""), "")
        .substringBefore(" | ").substringBefore("｜")
        .replace(Regex("""\s+"""), " ").trim().ifBlank { title }

    fun announceText(now: Hub.Item, next: Hub.Item?): String {
        val t = speakable(now.title)
        val by = now.by?.let { ", pedido de $it" } ?: ""
        val start = listOf("Agora no som: $t$by!", "Bora, galera! Tocando $t$by!", "Solta o som! Vem aí $t$by!").random()
        val after = when {
            next != null -> " Depois dessa vem ${speakable(next.title)}" + (next.by?.let { ", de $it" } ?: "") + "."
            Party.on -> " A fila tá livre, pede a sua pelo QR Code!"
            else -> ""
        }
        return start + after
    }

    // ---------------------------------------------------------------- ElevenLabs

    private fun dir() = File(Hub.app.cacheDir, "dj").apply { mkdirs() }

    /** gera o áudio na ElevenLabs; null se não tem chave ou deu erro */
    fun eleven(text: String, k: String = key, v: String = voice): File? {
        if (k.isBlank()) return null
        return try {
            val c = URL("https://api.elevenlabs.io/v1/text-to-speech/$v?output_format=mp3_44100_128").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 8000; c.readTimeout = 20000
            c.setRequestProperty("xi-api-key", k)
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "audio/mpeg")
            val body = JSONObject().put("text", text).put("model_id", "eleven_multilingual_v2")
                .put("voice_settings", JSONObject().put("stability", 0.35).put("similarity_boost", 0.8)
                    .put("style", 0.55).put("use_speaker_boost", true))
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode !in 200..299) { lastError = "ElevenLabs respondeu ${c.responseCode}"; return null }
            val f = File(dir(), "d${System.currentTimeMillis()}.mp3")
            c.inputStream.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            dir().listFiles()?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.delete() }
            lastError = null
            f
        } catch (e: Exception) { lastError = "Sem conexão com a ElevenLabs"; null }
    }
    @Volatile var lastError: String? = null

    fun fileUri(name: String): Uri? {
        if (name.contains('/') || name.startsWith(".")) return null
        val f = File(dir(), name)
        return if (f.exists()) Uri.fromFile(f) else null
    }

    // ---------------------------------------------------------------- voz no celular

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(Hub.app) { st ->
            ttsReady = st == TextToSpeech.SUCCESS
            tts?.language = Locale("pt", "BR")
            tts?.setPitch(1.1f)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = talk(true)
                override fun onDone(id: String?) = talk(false)
                @Deprecated("Deprecated in Java") override fun onError(id: String?) = talk(false)
            })
        }
    }

    /** fala no celular (ElevenLabs se tiver chave, senão a voz do aparelho) */
    fun say(text: String, k: String = key, v: String = voice) {
        ensureTts()
        thread(isDaemon = true) {
            val f = eleven(text, k, v)
            main.post {
                stop()
                if (f != null) {
                    try {
                        player = MediaPlayer().apply {
                            setDataSource(f.absolutePath)
                            setOnCompletionListener { talk(false) }
                            setOnErrorListener { _, _, _ -> talk(false); true }
                            prepare(); start()
                        }
                        talk(true)
                        return@post
                    } catch (_: Exception) {}
                }
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "dj")
                else { talk(true); main.postDelayed({ talk(false) }, (text.length * 70L).coerceAtLeast(1500)) }
            }
        }
    }

    fun stop() {
        try { player?.stop(); player?.release() } catch (_: Exception) {}
        player = null
        try { tts?.stop() } catch (_: Exception) {}
        talk(false)
    }

    // ---------------------------------------------------------------- anúncio nas TVs

    /** chamado quando começa uma música num grupo: as TVs mostram o bonequinho e falam */
    fun announceOnTvs(group: String, now: Hub.Item, next: Hub.Item?) {
        if (!announce) return
        val musical = Party.on || now.by != null || now.uri != null || now.kind == "youtube"
        if (!musical) return
        val text = announceText(now, next)
        thread(isDaemon = true) {
            val f = eleven(text)
            val j = JSONObject().put("t", "dj").put("say", text)
                .put("now", speakable(now.title)).put("by", now.by ?: "")
                .put("next", next?.let { speakable(it.title) } ?: "")
            if (f != null) j.put("audio", "/dj/${f.name}")
            Hub.sendToGroup(group, j)
        }
    }
}
