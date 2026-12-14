package app.offlineai.chat

import app.offlineai.chat.data.Gemini
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** Gemini, online: the request goes out from the phone, and Google's answers turn into words for the chat. */
class GeminiTest {
    @Test
    fun turnsAlternateAndEndWithYours() {
        val t = Gemini.merged(listOf(
            Gemini.Turn("assistant", "Hi! I'm Nyx."),  // a greeting: before your first message, left out
            Gemini.Turn("user", "one"),
            Gemini.Turn("user", "two"),  // a reply failed in between: joined
            Gemini.Turn("assistant", "three"),
            Gemini.Turn("user", "four"),
            Gemini.Turn("assistant", ""),  // the reply being written: no words yet
        ))
        assertEquals(listOf("user", "assistant", "user"), t.map { it.role })
        assertEquals("one\n\ntwo", t[0].text)
    }

    @Test
    fun aWrongKeyIsSaidPlainly() {
        // a made-up key: Google turns it away (or there is no network): never a crash
        val r = Gemini.reply("AIza-not-a-real-key-000000000000000000", Gemini.DEFAULT_MODEL, "Be brief.",
            listOf(Gemini.Turn("user", "Say hi.")), hard = false, cancelled = AtomicBoolean(false)) { _, _ -> }
        assertFalse(r.ok)
        assertTrue(r.error, r.error.startsWith("Google did not accept the API key") || r.error.startsWith("Could not reach Gemini"))
    }
}
