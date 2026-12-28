package surf.comma.android.dynamicui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import surf.comma.android.BuildConfig
import surf.comma.android.R
import surf.comma.android.auth.AuthGraph
import surf.comma.android.chat.render.PreparedChatMessage
import surf.comma.android.ui.MessageActionsPopup
import surf.comma.android.workspace.WorkspaceGraph

/**
 * The widgets on one chat page: each is read once and drawn once, and its views come back with its row. Only a row on
 * the page reads the core; [KEPT] widgets stay ready to show, and the oldest go first.
 */
internal class DynamicUiCards(
    private val scope: CoroutineScope,
    private val modelOf: (DynamicUiTarget) -> DynamicUiModel?,
    private val page: Page,
) {
    /** What the page does for its widgets. */
    interface Page {
        /** The widget's own sheet, for one that only its runtime draws. */
        fun open(target: DynamicUiTarget)
        /** Words for the person to look over and send. */
        fun propose(text: String)
        /** Whether the page has a composer that takes them. */
        val proposes: Boolean
        fun confirm(link: String)
        /** The menu of the card, each action with its name. */
        fun actions(item: PreparedChatMessage): List<Pair<String, () -> Unit>>
    }

    private val widgets = object : LruCache<String, Widget>(KEPT) {
        override fun entryRemoved(evicted: Boolean, key: String, old: Widget, next: Widget?) = old.settle()
    }

    fun widget(target: DynamicUiTarget): Widget? {
        val model = modelOf(target) ?: return null
        return widgets.get(model.stateKey) ?: Widget(model).also { widgets.put(model.stateKey, it) }
    }

    fun open(target: DynamicUiTarget) = page.open(target)

    /** Whether a press on a summary leads anywhere on this page. */
    val opens: Boolean get() = page.proposes

    fun actions(item: PreparedChatMessage?): List<Pair<String, () -> Unit>> = item?.let(page::actions).orEmpty()

    inner class Widget(private val model: DynamicUiModel) : ViewTreeHost {
        /** A tall card was opened to its whole height. */
        var whole = false
        private var view: ViewTreeView? = null
        private val later = Handler(Looper.getMainLooper())
        private var unsaved: ViewState? = null

        /** Its views; null while it is not read, or when it is not one this app draws. */
        fun view(context: Context): ViewTreeView? {
            view?.let { return it }
            val now = model.state.value
            if (!now.stateLoaded) return null
            val ui = now.ui as? JSONObject ?: return null
            val tree = ViewTree.of(ui) ?: return null
            // What the person left it at goes over what the author gave it.
            val start = ViewTree.state(ui.opt("state")) + ViewTree.state(now.savedState)
            return ViewTreeView(context, tree, start, this).also { view = it }
        }

        /** Reads the widget while its row is on the page, and calls [ready] when there may be more to show. */
        fun read(ready: () -> Unit): Job = scope.launch {
            model.start()
            try {
                model.state.collect { if (view == null && it.stateLoaded && it.ui != null) ready() }
            } finally {
                model.pause()
            }
        }

        /** A drag changes the state many times a second; the last one is saved once the hand rests. */
        override fun changed(state: ViewState) {
            unsaved = state
            later.removeCallbacksAndMessages(null)
            later.postDelayed(::settle, SETTLE_MS)
        }

        fun settle() {
            later.removeCallbacksAndMessages(null)
            val text = ViewTree.encode(unsaved ?: return)
            unsaved = null
            if (text.toByteArray().size <= DynamicUiEvent.MAX_SAVED_BYTES) model.receive(DynamicUiEvent.Save("state", text))
        }

        override val proposes get() = page.proposes
        override fun propose(text: String) = page.propose(text)
        override fun open(link: String) = page.confirm(link)
    }

    companion object {
        private const val KEPT = 32
        private const val SETTLE_MS = 160L

        /** The widgets of a page on [activity]; [propose] and [reply] are the page's own, null where it has none. */
        fun of(activity: ComponentActivity, beforeOpen: () -> Unit = {}, propose: ((String) -> Unit)?, reply: ((PreparedChatMessage) -> Unit)? = null): DynamicUiCards =
            DynamicUiCards(activity.lifecycleScope, { target -> model(activity, target) }, object : Page {
                override val proposes = propose != null
                override fun open(target: DynamicUiTarget) {
                    propose ?: return
                    beforeOpen()
                    DynamicUiSheet.open(activity, target, propose)
                }
                override fun propose(text: String) { propose?.invoke(text) }
                override fun confirm(link: String) = LinkDialog(activity, link, open = { openLink(activity, link) }).show()
                override fun actions(item: PreparedChatMessage) = listOfNotNull(
                    reply?.let { activity.getString(R.string.action_reply) to { it(item) } },
                    activity.getString(R.string.action_copy_message) to { MessageActionsPopup.copyMessage(activity, item.message.text) },
                )
            })

        /** The reader of [target] in the current account and Workspace; nothing without them. */
        fun model(activity: ComponentActivity, target: DynamicUiTarget): DynamicUiModel? {
            val core = AuthGraph.core(activity) ?: return null
            val workspaces = WorkspaceGraph.get(activity)
            val workspace = workspaces.workspace ?: return null
            val account = workspaces.accountId ?: return null
            return DynamicUiModel(core, target, workspace.groupId,
                DynamicUiModel.stateKey(surf.comma.android.server.Servers.current(activity).api, account, workspace.id, target.id),
                { workspaces.workspace?.id == workspace.id && workspaces.accountId == account }, activity.lifecycleScope)
        }
    }
}
