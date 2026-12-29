package surf.comma.android.performance

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import surf.comma.android.R

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w360dp-h740dp-xxhdpi")
class FrameRecorderTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().apply { setTheme(R.style.Theme_Chat) }
    private fun ms(value: Double) = (value * 1_000_000).toLong()

    @Before fun start() {
        FrameRecorder.clear()
        FrameScene.reset()
    }

    @After fun stop() {
        FrameRecorder.set(false, activity)
        FrameRecorder.clear()
    }

    private fun frame(scene: FrameScene, total: Double, scrolling: Boolean = false) =
        FrameRecorder.add(scene, scrolling, ms(total), ms(8.33), ms(total / 2), ms(total / 4), ms(total / 8))

    @Test fun aSceneTellsItsLateFramesAndItsSlowestOnes() {
        repeat(95) { frame(FrameScene.CHAT, 4.0) }
        repeat(4) { frame(FrameScene.CHAT, 12.0) }
        frame(FrameScene.CHAT, 900.0)
        val frames = FrameRecorder.report().lines.single().frames
        assertEquals(100, frames.frames)
        assertEquals(5f, frames.latePercent, 0.01f)
        assertEquals(4f, frames.p50, 0.3f)
        assertEquals(12f, frames.p99, 0.3f)
        assertEquals(900f, frames.worst, 0.1f)
        assertEquals("only what stood for more than 700 ms", 1, frames.frozen)
    }

    @Test fun scrollingIsToldApartFromTheSameSceneStandingStill() {
        frame(FrameScene.PICKER, 5.0)
        frame(FrameScene.PICKER, 7.0, scrolling = true)
        assertEquals(listOf(false, true), FrameRecorder.report().lines.map { it.scrolling })
        val table = FrameRecorder.text(activity)
        assertTrue(table, table.lines().any { it.startsWith("| picker scroll | 1 | 0.0 |") })
    }

    @Test fun whatLiesOverThePageNamesTheFrameUntilItsClosingEnds() {
        FrameScene.page(FrameScene.HOME)
        val sheet = FrameScene.Cover(FrameScene.DIALOG)
        val menu = View(activity).also { FrameScene.follow(it, FrameScene.MENU) }
        sheet.set(true)
        sheet.set(true)
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root.addView(menu)
        assertEquals(FrameScene.MENU, FrameScene.current)
        root.removeView(menu)
        assertEquals(FrameScene.DIALOG, FrameScene.current)
        sheet.set(false)
        assertEquals(FrameScene.HOME, FrameScene.current)
    }

    @Test fun aRecordingLeftOnGoesOnInTheNextProcess() {
        FrameRecorder.set(true, activity)
        assertTrue(FrameRecorder.on)
        FrameRecorder.set(false, activity)
        assertEquals(false, FrameRecorder.on)
        FrameRecorder.install(activity.application)
        assertEquals("off stays off", false, FrameRecorder.on)
    }
}
