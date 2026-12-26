package surf.comma.android.entry

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import surf.comma.android.MainActivity

/** What another app shared into Comma: it goes into the composer's draft, and the person sends it or not. */
internal data class SharedContent(val text: String, val uris: List<Uri>) {
    companion object {
        /** The forwarded form of a share, which [MainActivity] takes. */
        const val ACTION = "surf.comma.android.action.SHARE_IN"

        /**
         * The text and files [intent] shares, or null when it shares nothing usable. A file must be a content URI of
         * another app: a file path, or a URI of one of Comma's own providers, would attach the app's private files.
         */
        fun of(intent: Intent?, packageName: String): SharedContent? {
            if (intent?.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, ACTION)) return null
            val streams = buildList {
                IntentCompat.getParcelableArrayListExtra(intent!!, Intent.EXTRA_STREAM, Uri::class.java)?.let(::addAll)
                    ?: IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::add)
            }
            val uris = streams.filter { it.scheme == ContentResolver.SCHEME_CONTENT && !own(it, packageName) }
                .take(MAX_FILES)
            val text = listOfNotNull(
                intent!!.getStringExtra(Intent.EXTRA_SUBJECT),
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
            ).map(String::trim).filter(String::isNotEmpty).distinct().joinToString("\n\n").take(MAX_TEXT)
            return if (text.isEmpty() && uris.isEmpty()) null else SharedContent(text, uris)
        }

        /** The authority may name a user (`0@authority`), which the resolver drops. */
        private fun own(uri: Uri, packageName: String): Boolean {
            val authority = uri.authority.orEmpty().substringAfterLast('@')
            return authority == packageName || authority.startsWith("$packageName.")
        }

        /** [share] as an intent for [MainActivity], with the read access that came with it. */
        fun forward(context: Context, share: Intent, content: SharedContent): Intent =
            Intent(context, MainActivity::class.java).setAction(ACTION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(Intent.EXTRA_TEXT, content.text)
                .apply {
                    if (content.uris.isEmpty()) return@apply
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(content.uris))
                    addFlags(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    clipData = ClipData.newRawUri(null, content.uris.first()).also { clip ->
                        content.uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    }
                }

        private const val MAX_FILES = 8
        private const val MAX_TEXT = 100_000
    }
}
