package surf.comma.android.dynamicui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The same cases as `clients/packages/chat-contract/src/dynamic-ui/test/viewTree.test.ts`: both draw one contract. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewTreeTest {
    private fun state(vararg pairs: Pair<String, Any?>): ViewState = ViewTree.state(JSONObject(pairs.toMap()))
    private fun act(json: String, state: ViewState) = ViewTree.act(JSONObject(json), state)

    @Test fun `works out bounded arithmetic without floating-point dust`() {
        val state = state("servings" to 7, "price" to 0.1, "tax" to 0.2, "ratio" to 3)
        assertEquals(525.0, ViewTree.evaluate("servings * 75", state)!!, 0.0)
        assertEquals(175.0, ViewTree.evaluate("round(servings * 75 / ratio, 1)", state)!!, 0.0)
        assertEquals(3.0, ViewTree.evaluate("floor(7 / 2)", state)!!, 0.0)
        assertEquals(4.0, ViewTree.evaluate("ceil(7 / 2)", state)!!, 0.0)
        assertEquals(5.0, ViewTree.evaluate("min(servings, 5)", state)!!, 0.0)
        assertEquals(10.0, ViewTree.evaluate("max(servings, 10)", state)!!, 0.0)
        assertEquals(7.0, ViewTree.evaluate("abs(-servings)", state)!!, 0.0)
        assertEquals("0.3", ViewTree.format(ViewTree.evaluate("price + tax", state)!!))
    }

    @Test fun `refuses what is over budget or no expression, and divides by zero to zero`() {
        val state = state("x" to 10, "zero" to 0)
        assertEquals(0.0, ViewTree.evaluate("x / zero", state)!!, 0.0)
        assertEquals(0.0, ViewTree.evaluate("x / (1 - 1)", state)!!, 0.0)
        assertNull(ViewTree.evaluate("unknownFn(1)", state))
        assertNull(ViewTree.evaluate("1 + ".repeat(40) + "1", state))
        assertNull(ViewTree.evaluate("(".repeat(20) + "1" + ")".repeat(20), state))
    }

    @Test fun `fills templates and leaves what it cannot read as written`() {
        val state = state("servings" to 7, "city" to "Tokyo", "ok" to true, "n" to 3)
        assertEquals("{Bagels} for Tokyo: 525g flour (true)", ViewTree.fill("{{Bagels}} for {city}: {servings * 75}g flour ({ok})", state))
        assertEquals("Keep {unclosed and {bad()}", ViewTree.fill("Keep {unclosed and {bad()}", state))
        assertEquals("0.333333333333", ViewTree.fill("{1 / 3}", state))
        assertEquals("1.5", ViewTree.fill("{n * .5}", state))
        assertEquals("{round()}", ViewTree.fill("{round()}", state))
        assertEquals("2.35", ViewTree.fill("{round(2.345, 2)}", state))
        assertEquals("0", ViewTree.fill("{constructor}", state))
    }

    @Test fun `reads conditions`() {
        val state = state("show" to true, "count" to 0, "mode" to "metric", "empty" to "")
        val expected = mapOf(null to true, "show" to true, "!show" to false, "count" to false, "!count" to true, "mode=metric" to true,
            "mode!=imperial" to true, "mode=imperial" to false, "empty" to false, "constructor" to false, "!constructor" to true, "__proto__" to false)
        assertEquals(expected, expected.keys.associateWith { ViewTree.holds(it, state) })
    }

    @Test fun `a press changes the state within its bounds, proposes words, or names a safe link`() {
        val base = state("n" to 5, "open" to false)
        assertEquals(12.0, act("""{"inc":"n","by":10,"min":1,"max":12}""", base).state["n"])
        assertEquals(1.0, act("""{"inc":"n","by":-20,"min":1,"max":12}""", base).state["n"])
        assertEquals(true, act("""{"toggle":"open"}""", base).state["open"])
        assertEquals(mapOf("n" to 3.0, "open" to false, "label" to "ok"), act("""{"set":{"n":3,"label":"ok"}}""", base).state)
        assertEquals(base, act("""{"set":{"__proto__":null}}""", base).state)
        val request = act("""{"request":"Order {n} bagels"}""", base)
        assertEquals("Order 5 bagels" to base, request.request to request.state)
        assertEquals("https://example.test/a", act("""{"openUrl":"https://example.test/a"}""", base).link)
        assertNull(act("""{"openUrl":"javascript:alert(1)"}""", base).link)
        assertNull(act("""{"openUrl":"https://user:pass@example.test"}""", base).link)
    }

    @Test fun `draws only a whole tree it knows the level of`() {
        assertNotNull(ViewTree.of(JSONObject("""{"version":4,"view":{"type":"text","text":"hi"}}""")))
        assertNull(ViewTree.of(JSONObject("""{"version":5,"view":{"type":"text","text":"hi"}}""")))
        assertNull(ViewTree.of(JSONObject("""{"version":1,"html":"<p>hi</p>"}""")))
        var deep = """{"type":"text","text":"leaf"}"""
        repeat(22) { deep = """{"type":"stack","children":[$deep]}""" }
        assertFalse(ViewTree.withinBudget(JSONObject(deep)))
        assertFalse(ViewTree.withinBudget(JSONObject("""{"type":"stack","children":[${List(501) { """{"type":"divider"}""" }.joinToString()}]}""")))
    }

    @Test fun `keeps only plain values under valid keys`() {
        assertEquals(mapOf("ok" to 1.0), ViewTree.state(JSONObject("""{"ok":1,"bad key":2,"nested":{"a":1},"bagel-count":7,"__proto__":1}""")))
        assertEquals(mapOf("a" to null, "b" to "x"), ViewTree.state(JSONObject(ViewTree.encode(mapOf("a" to null, "b" to "x")))))
        assertEquals(40.0, ViewTree.figure("{n * 10}", state("n" to 4)), 0.0)
    }

    @Test fun `gives values close together a floor and round grid lines`() {
        val (base, top) = ViewTree.domain(listOf(11.9, 12.1, 12.2, 12.0, 12.8))
        assertTrue(base > 0 && base < 11.9)
        assertEquals(12.8, top, 0.0)
        assertTrue((12.8 - base) / (11.9 - base) > 2)
        assertEquals(0.0, ViewTree.domain(listOf(2.0, 9.0, 4.0)).first, 0.0)
        assertEquals(-3.0, ViewTree.domain(listOf(-3.0, 5.0)).first, 0.0)
        assertEquals(listOf(11.0, 11.5, 12.0), ViewTree.ticks(10.8, 12.2))
        assertEquals(listOf(0.0, 50.0, 100.0), ViewTree.ticks(0.0, 100.0))
    }
}
