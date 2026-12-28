package surf.comma.android.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.descendants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import surf.comma.android.R
import surf.comma.android.chat.demo.ChatBubblesDemoActivity
import surf.comma.android.chat.render.ChatMessageCell
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.ui.widget.LiquidGlass
import surf.comma.android.ui.widget.Notice
import java.io.File
import java.util.concurrent.TimeUnit

/** What floats over a page: where it goes, how it is left, and pictures of it in `build/surfaces`. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "en-w402dp-h874dp-port-night-420dpi")
class FloatingSurfacesTest {
    // A spring handler left by an earlier test drives nothing here.
    @Before fun frames() = Class.forName("androidx.dynamicanimation.animation.AnimationHandler").getDeclaredField("sAnimatorHandler")
        .apply { isAccessible = true }.let { (it.get(null) as ThreadLocal<*>).remove() }

    @After fun restore() { LiquidGlass.enabled = false }

    private fun chat(glass: Boolean, block: (ComponentActivity, ChatMessageCell) -> Unit) {
        LiquidGlass.enabled = glass
        Robolectric.buildActivity(ChatBubblesDemoActivity::class.java, Intent().putExtra("night", true)).use { controller ->
            controller.setup().windowFocusChanged(true)
            settle()
            val activity = controller.get() as ComponentActivity
            val cell = (activity.window.decorView as ViewGroup).descendants.filterIsInstance<ChatMessageCell>()
                .filter { it.flightBounds(RectF()) && it.top > 0 }.first()
            block(activity, cell)
        }
    }

    @Test fun `the emoji panel stands beside the message, and back puts it away`() {
        for (glass in listOf(true, false)) chat(glass) { activity, cell ->
            val picked = ArrayList<String>()
            val anchor = MessageActionsPopup.emojiAnchor(cell, cell, "What it answers")
            val panel = EmojiPanel(activity, anchor) { picked += it }
            panel.show()
            settle()
            val field = panel.field
            assertTrue(field.isShown)
            shot(activity, "emoji-${kind(glass)}")
            // A bright message shines through the glass right under this line.
            assertReads(activity, text(activity, activity.getString(R.string.emoji_group_faces))!!)
            val card = generateSequence(field as View) { it.parent as? View }.first { it.accessibilityPaneTitle != null }
            val at = bounds(card)
            assertFalse("$at covers ${anchor.message}", RectF.intersects(at, anchor.message))
            // A finger at the edge takes the panel along; letting go there gives it back.
            val back = activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 400f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(300f, 400f, 0.8f, BackEventCompat.EDGE_LEFT))
            assertTrue(card.scaleX < 0.99f)
            back.dispatchOnBackCancelled()
            settle()
            assertEquals(1f, card.scaleX, 0.01f)
            back.onBackPressed()
            settle()
            assertNull("the panel is gone", field.parent?.let { field.takeIf { it.isAttachedToWindow } })
            assertFalse(activity.isFinishing)
            assertTrue(picked.isEmpty())
        }
    }

    @Test fun `a search with no match says so`() = chat(true) { activity, cell ->
        val panel = EmojiPanel(activity, MessageActionsPopup.emojiAnchor(cell, cell, "Hello")) {}
        panel.show()
        settle()
        panel.field.setText("no such emoji")
        settle()
        assertTrue(text(activity, activity.getString(R.string.emoji_none))!!.isShown)
        panel.field.setText("heart")
        settle()
        assertFalse(text(activity, activity.getString(R.string.emoji_none))!!.isShown)
        shot(activity, "emoji-search-glass")
        panel.dismiss()
        settle()
    }

    @Test fun `the message menu, a dialog and a notice lie over the chat on its glass`() = chat(true) { activity, cell ->
        cell.onLongPress = { MessageActionsPopup.show(cell, it, onReply = {}, reactions = ReactionChoice("❤️", {}, { _, _ -> })) }
        assertTrue(cell.performLongClick())
        settle()
        assertNotNull(text(activity, activity.getString(R.string.action_reply)))
        shot(activity, "message-menu-glass")
        text(activity, "Copy message")!!.performClick()
        settle()
        ConfirmDialog(activity, "Delete this chat?", "Its messages go from every device.", "Delete", destructive = true) {}.show()
        settle()
        shot(activity, "chat-dialog-glass")
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
        assertNull(activity.window.decorView.findViewById<View>(R.id.settings_dialog_confirm))
        Notice.show(activity, "Copied")
        settle(40)
        assertEquals(1f, text(activity, "Copied")!!.alpha, 0.01f)
        shot(activity, "notice-glass")
        settle(300)
        assertNull("it leaves by itself", activity.findViewById(R.id.notice))
    }

    @Test fun `the panel takes the side with room, and the foot when there is none`() {
        val screen = RectF(10f, 50f, 410f, 850f)
        fun place(top: Float, bottom: Float) = emojiPanelPlace(RectF(40f, top, 300f, bottom), screen, 360f, 370f, 250f, 8f)
        assertEquals(168f, place(100f, 160f).top)
        assertEquals(692f, place(700f, 800f).bottom)
        val tall = place(60f, 840f)
        assertEquals(850f, tall.bottom)
        assertEquals(250f, tall.height())
        assertTrue(screen.contains(place(400f, 500f)))
    }

    @Test fun `a hand takes a skin tone, and a face does not`() {
        assertEquals("👍🏽", EmojiTones.apply("👍", 3))
        assertEquals("✌🏻", EmojiTones.apply("✌️", 1))
        assertEquals("👩🏿‍🚀", EmojiTones.apply("👩‍🚀", 5))
        assertEquals("😀", EmojiTones.apply("😀", 3))
        assertEquals(6, EmojiTones.of("👋") { true }.size)
        assertTrue(EmojiTones.of("🍎") { true }.isEmpty())
    }

    @Test fun `the emoji used most come first, and the later of two used as often`() {
        val used = listOf("a", "b", "a", "c").fold(emptyList<Pair<String, Int>>()) { kept, emoji -> EmojiRecents.counted(kept, emoji) }
        assertEquals(listOf("a", "c", "b"), EmojiRecents.ranked(used))
    }

    /** [words] stand out from what the glass shows anywhere along their line. */
    private fun assertReads(activity: ComponentActivity, words: TextView) {
        val picture = picture(activity)
        val box = bounds(words)
        // Under the letters, inside the panel: nothing is written there.
        val y = box.bottom.toInt() - 2
        val lightest = (box.left.toInt() until box.right.toInt() step 4).map { picture.getPixel(it, y) }.maxOf(ColorUtils::calculateLuminance)
        val ink = ColorUtils.calculateLuminance(words.currentTextColor)
        val contrast = (ink + 0.05) / (lightest + 0.05)
        assertTrue("contrast $contrast", contrast >= 4.5)
    }

    private fun kind(glass: Boolean) = if (glass) "glass" else "solid"
    private fun text(activity: ComponentActivity, words: String) =
        (activity.window.decorView as ViewGroup).descendants.filterIsInstance<TextView>().firstOrNull { it.text.toString() == words }
    private fun bounds(view: View) = IntArray(2).also(view::getLocationInWindow)
        .let { RectF(it[0].toFloat(), it[1].toFloat(), it[0] + view.width.toFloat(), it[1] + view.height.toFloat()) }
    private fun settle(frames: Int = 70) = repeat(frames) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS); if (it % 8 == 0) Thread.sleep(4) }

    private fun picture(activity: ComponentActivity): Bitmap {
        val decor = activity.window.decorView
        val picture = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        var result = -1
        PixelCopy.request(activity.window, picture, { result = it }, Handler(Looper.getMainLooper()))
        ShadowLooper.idleMainLooper()
        assertEquals(PixelCopy.SUCCESS, result)
        return picture
    }

    private fun shot(activity: ComponentActivity, name: String) {
        val picture = picture(activity)
        File("build/surfaces").apply { mkdirs() }.resolve("$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
