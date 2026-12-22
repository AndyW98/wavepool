package app.stillwater.ai.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KokoroVoicesTest {
    @Test fun `ids parse into readable labels`() {
        assertEquals("Michael · American English, male", parseKokoroVoice("am_michael").label)
        assertEquals("Heart · American English, female", parseKokoroVoice("af_heart").label)
        assertEquals("Emma · British English, female", parseKokoroVoice("bf_emma").label)
        assertEquals("Alpha · Spanish, female", parseKokoroVoice("ef_alpha").label)
        assertEquals("Dora · Brazilian Portuguese, female", parseKokoroVoice("pf_dora").label)
        assertEquals("Xiaobei · Mandarin, female", parseKokoroVoice("zf_xiaobei").label)
    }

    @Test fun `ids outside the scheme show as they are`() {
        assertEquals("custom", parseKokoroVoice("custom").label)
        assertEquals("qm_who", parseKokoroVoice("qm_who").label)
        assertEquals("am_", parseKokoroVoice("am_").label)
    }

    @Test fun `before the model loads the known list is offered, afterwards the model's own`() {
        assertEquals(KNOWN_KOKORO_VOICES.toSet(), voiceChoices(null).map { it.id }.toSet())
        assertEquals(KNOWN_KOKORO_VOICES.toSet(), voiceChoices(emptyList()).map { it.id }.toSet())
        assertEquals(listOf("af_bella", "am_adam"), voiceChoices(listOf("am_adam", "af_bella")).map { it.id })
        assertTrue(KNOWN_KOKORO_VOICES.contains(DEFAULT_KOKORO_VOICE))
    }
}
