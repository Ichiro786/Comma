package surf.comma.android.entry

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import surf.comma.android.R

/** The share sheet's "Comma": hands what was shared to the chat and goes. It shows nothing of its own. */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val content = SharedContent.of(intent, packageName)
        if (content == null) Toast.makeText(this, R.string.share_in_nothing, Toast.LENGTH_SHORT).show()
        else startActivity(SharedContent.forward(this, intent, content))
        finish()
    }
}
