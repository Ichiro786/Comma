package surf.comma.android.conversation

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MessageReactionsTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("reactions_test", Context.MODE_PRIVATE)
    private val reactions = MessageReactions(prefs)
    private fun react(id: String, emoji: String?, account: String = "a") = reactions.set(account, "c", id, emoji, true, "words")

    @Test fun `one reaction a message, kept for its account and conversation, across a restart`() {
        react("m1", "👍"); react("m1", "🎉")
        assertEquals("🎉", MessageReactions(prefs).of("a", "c").getValue("m1").emoji)
        assertTrue(reactions.of("b", "c").isEmpty())
        assertTrue(reactions.of("a", "other").isEmpty())
    }

    @Test fun `the Agent hears each change once, and nothing of one taken back before it heard`() {
        react("m1", "👍"); react("m2", "🎉"); react("m2", null)
        val first = reactions.untold("a", "c")
        assertEquals(listOf("m1"), first.map { it.messageId })
        // Changed while the message was on its way: the change is still to be told.
        react("m1", "👎")
        reactions.markTold("a", "c", first)
        assertEquals("👎", reactions.untold("a", "c").single().emoji)
        reactions.markTold("a", "c", reactions.untold("a", "c"))
        react("m1", null)
        assertEquals(null, reactions.untold("a", "c").single().emoji)
        reactions.markTold("a", "c", reactions.untold("a", "c"))
        assertTrue(reactions.of("a", "c").isEmpty())
    }

    @Test fun `a conversation keeps its latest five hundred`() {
        for (index in 1..520) react("m$index", "👍")
        assertEquals(500, MessageReactions(prefs).of("a", "c").size)
        assertEquals("m520", MessageReactions(prefs).of("a", "c").keys.last())
    }
}
