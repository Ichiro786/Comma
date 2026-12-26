package surf.comma.android.chat.live

import surf.comma.android.conversation.MessagePart
import surf.comma.android.conversation.TimelineEntry

/** The message being answered, as the composer shows it and the sent message quotes it. */
data class QuotedReply(
    val messageId: String?,
    /** Whether an Agent or another person wrote it, rather than the account. */
    val other: Boolean,
    /** Its words, cut to [MAX_CHARS]. */
    val text: String,
) {
    companion object {
        const val MAX_CHARS = 600

        /** [words] as a quote: trimmed, and cut where they run on. */
        fun textOf(words: String): String {
            val text = words.trim()
            return if (text.length <= MAX_CHARS) text else text.take(MAX_CHARS).trimEnd() + "…"
        }
    }
}

/**
 * Finds the message each of the person's messages quotes. The wire carries only the quoted words, so the latest earlier
 * message that holds them is the one; a quote of a message not among those loaded stays part of its own message.
 */
internal class QuoteSources(private val textOf: (TimelineEntry) -> String) {
    private class Source(val entry: TimelineEntry.Message, val letters: String, val plain: String)

    private val before = ArrayList<TimelineEntry.Message>()
    /** Filled only once something quotes: most conversations never need it. */
    private val sources = ArrayList<Source>()

    fun add(entry: TimelineEntry.Message) {
        before += entry
    }

    fun find(quote: String): TimelineEntry.Message? {
        for (index in sources.size until before.size) {
            val text = textOf(before[index])
            sources += Source(before[index], letters(text), text.trim())
        }
        val words = letters(quote).take(MATCH_CHARS)
        // Words in no script, such as an emoji alone, are compared as they are.
        if (words.isEmpty()) return sources.lastOrNull { it.plain == quote.trim() }?.entry
        // The whole message or its start, before one that only mentions the words.
        return (sources.lastOrNull { it.letters.startsWith(words) } ?: sources.lastOrNull { words.length >= MIN_INSIDE && words in it.letters })?.entry
    }

    private companion object {
        const val MATCH_CHARS = 120
        const val MIN_INSIDE = 12

        /** Only what is read: the marks of Markdown and the spacing differ between a message and its quote. */
        fun letters(text: String): String = buildString(text.length) {
            for (char in text) if (char.isLetterOrDigit()) append(char.lowercaseChar())
        }
    }
}

/** [entry] without the quote that leads its words; the entry itself when it says nothing else. */
internal fun withoutQuote(entry: TimelineEntry.Message): TimelineEntry.Message {
    val parts = entry.message.parts
    if (parts.size < 2 || parts.first() !is MessagePart.Text) return entry
    return entry.copy(message = entry.message.copy(parts = parts.drop(1)))
}
