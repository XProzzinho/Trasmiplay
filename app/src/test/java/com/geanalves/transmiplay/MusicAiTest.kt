package com.geanalves.transmiplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MusicAiTest {
    @Test fun limpaPedido() {
        assertEquals("evidências chitãozinho", MusicAi.clean("Toca Evidências do Chitãozinho por favor"))
        assertEquals("ana castela", MusicAi.clean("DJ IA, coloca a música Ana Castela"))
    }

    @Test fun leVersaoDeCelular() {
        val html = "<script>var ytInitialData = '\\x7b\\x22contents\\x22:\\x7b\\x22videoRenderer\\x22:\\x7b\\x22videoId\\x22:\\x22ePjtnSPFWK8\\x22," +
            "\\x22title\\x22:\\x7b\\x22runs\\x22:[\\x7b\\x22text\\x22:\\x22Evid\\u00eancias\\x22\\x7d]\\x7d," +
            "\\x22lengthText\\x22:\\x7b\\x22simpleText\\x22:\\x224:41\\x22\\x7d\\x7d\\x7d\\x7d';</script>"
        val r = MusicAi.parse(html)
        assertEquals("ePjtnSPFWK8", r.firstOrNull()?.id)
        assertEquals("Evidências", r.first().title)
    }

    /** busca de verdade no YouTube (pula se não tiver internet) */
    @Test fun buscaDeVerdade() {
        val r = try { MusicAi.search("evidências chitãozinho") } catch (e: Exception) { assumeTrue("sem internet", false); return }
        println("Achou: " + r.take(3).joinToString { "${it.title} (${it.id})" })
        assertTrue("não achou nada", r.isNotEmpty())
        assertTrue(r.first().title.contains("Evid", ignoreCase = true))
    }
}
