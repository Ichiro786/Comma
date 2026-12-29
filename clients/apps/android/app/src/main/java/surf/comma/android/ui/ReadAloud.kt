package surf.comma.android.ui

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import surf.comma.android.R

/** Reads one message aloud with the device's speech engine; a new one replaces it. Main thread only. */
internal object ReadAloud {
    private var engine: TextToSpeech? = null

    /** The message being read, or null. */
    var reading: String? = null
        private set

    fun start(context: Context, text: String) {
        stop()
        val app = context.applicationContext
        reading = text
        var made: TextToSpeech? = null
        made = TextToSpeech(app) { status ->
            // The engine answers later: by then another message may be the one to read.
            val speaking = made?.takeIf { it === engine } ?: return@TextToSpeech
            if (status != TextToSpeech.SUCCESS) {
                Toast.makeText(app, R.string.read_aloud_unavailable, Toast.LENGTH_SHORT).show()
                stop()
                return@TextToSpeech
            }
            speaking.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String) = Unit
                override fun onDone(utteranceId: String) {
                    if (utteranceId == LAST) android.os.Handler(app.mainLooper).post { if (engine === speaking) stop() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String) = onDone(utteranceId)
            })
            val parts = chunks(text, TextToSpeech.getMaxSpeechInputLength())
            parts.forEachIndexed { index, part ->
                speaking.speak(part, TextToSpeech.QUEUE_ADD, null, if (index == parts.lastIndex) LAST else "part-$index")
            }
        }
        engine = made
    }

    fun stop() {
        engine?.let {
            it.stop()
            it.shutdown()
        }
        engine = null
        reading = null
    }

    /** [text] in pieces of at most [limit] characters, cut after a sentence or at a space where there is one. */
    internal fun chunks(text: String, limit: Int): List<String> {
        val parts = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > limit) {
            val window = rest.substring(0, limit)
            val cut = window.indexOfLast { it in ".!?。！？\n" }.takeIf { it > limit / 2 }?.plus(1)
                ?: window.lastIndexOf(' ').takeIf { it > 0 }
                ?: limit
            parts += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) parts += rest
        return parts
    }

    private const val LAST = "last"
}
