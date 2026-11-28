package app.offlineai.chat

import app.offlineai.chat.data.Claude
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** Claude, online: Anthropic's library runs on the phone, and its answers turn into words for the chat. */
class ClaudeTest {
    @Test
    fun turnsAlternateAndEndWithYours() {
        val t = Claude.merged(listOf(
            Claude.Turn("assistant", "Hi! I'm Nyx."),  // a greeting: before your first message, left out
            Claude.Turn("user", "one"),
            Claude.Turn("user", "two"),  // a reply failed in between: joined
            Claude.Turn("assistant", "three"),
            Claude.Turn("user", "four"),
            Claude.Turn("assistant", ""),  // the reply being written: no words yet
        ))
        assertEquals(listOf("user", "assistant", "user"), t.map { it.role })
        assertEquals("one\n\ntwo", t[0].text)
        assertEquals("four", t.last().text)
    }

    @Test
    fun aWrongKeyIsSaidPlainly() {
        // a made-up key: the library builds and sends the request on the phone, and Anthropic turns
        // it away (or there is no network): never a crash, never a library error message
        val r = Claude.reply("sk-ant-not-a-real-key", Claude.DEFAULT_MODEL, "Be brief.",
            listOf(Claude.Turn("user", "Say hi.")), hard = false, cancelled = AtomicBoolean(false)) { _, _ -> }
        assertFalse(r.ok)
        assertTrue(r.error, r.error.startsWith("Claude did not accept the API key") || r.error.startsWith("Could not reach Claude"))
    }
}
