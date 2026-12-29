package surf.comma.android.dynamicui

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** A widget's own state: flat keys, each a String, a Double, a Boolean or null. */
internal typealias ViewState = Map<String, Any?>

/**
 * The rules of a declarative widget (`payload.view`): its budget, its conditions, the arithmetic in `{…}` and what a
 * button does. It follows `clients/packages/chat-contract/src/dynamic-ui/viewTree.ts` and changes with it. Pure and
 * bounded: no expression can loop, grow or reach anything but the widget's own state.
 */
internal object ViewTree {
    /** The highest widget level this app draws; above it a widget shows its summary, never a part of itself. */
    const val LEVEL = 4
    private const val MAX_NODES = 500
    private const val MAX_DEPTH = 20
    private const val MAX_EXPRESSION = 128
    private const val MAX_OPERATIONS = 32
    private const val MAX_NESTING = 12
    private const val MAX_KEYS = 128
    private const val MAX_REQUEST = 4000
    private val KEY = Regex("[a-zA-Z_][a-zA-Z0-9_.]{0,63}")
    private val NUMBER = Regex("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?")

    /** The tree of [ui], when it is one this app draws whole. */
    fun of(ui: Any?): JSONObject? {
        val payload = ui as? JSONObject ?: return null
        val version = payload.opt("version") as? Int ?: return null
        val view = payload.optJSONObject("view") ?: return null
        return view.takeIf { version in 1..LEVEL && it.opt("type") is String && withinBudget(it) }
    }

    fun withinBudget(root: JSONObject): Boolean {
        var count = 0
        fun walk(node: Any?, depth: Int): Boolean {
            if (depth > MAX_DEPTH || node !is JSONObject || ++count > MAX_NODES) return false
            fun all(nodes: JSONArray?) = nodes == null || (0 until nodes.length()).all { walk(nodes.opt(it), depth + 1) }
            if (!all(node.optJSONArray("children")) || !all(node.optJSONArray("body"))) return false
            return node.opt("type") != "tabs" || node.optJSONArray("items").nodes().all { all(it.optJSONArray("body")) }
        }
        return walk(root, 0)
    }

    fun isKey(key: String?): Boolean = key != null && key != "__proto__" && KEY.matches(key)

    fun state(raw: Any?): ViewState {
        val json = raw as? JSONObject ?: return emptyMap()
        val result = LinkedHashMap<String, Any?>()
        for (key in json.keys()) {
            if (result.size >= MAX_KEYS) break
            if (isKey(key) && isScalar(json.get(key))) result[key] = scalar(json.get(key))
        }
        return result
    }

    fun encode(state: ViewState): String = JSONObject().apply {
        state.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) }
    }.toString()

    private fun isScalar(value: Any?) = value == null || value == JSONObject.NULL || value is Boolean || value is String ||
        (value is Number && value.toDouble().isFinite())

    private fun scalar(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is Number -> value.toDouble()
        else -> value
    }

    fun format(value: Any?): String = when (value) {
        is Boolean -> value.toString()
        is Number -> format(value.toDouble())
        is String -> value
        else -> ""
    }

    /** A number without floating-point dust, as JavaScript writes it: 0.1 + 0.2 is 0.3, and -0 is 0. */
    fun format(number: Double): String {
        if (!number.isFinite() || number == 0.0) return "0"
        val clean = BigDecimal(number).round(MathContext(DIGITS)).stripTrailingZeros()
        val size = abs(clean.toDouble())
        if (size >= 1e-6 && size < 1e21) return clean.toPlainString()
        val digits = clean.unscaledValue().abs().toString()
        val exponent = digits.length - 1 - clean.scale()
        return (if (clean.signum() < 0) "-" else "") + digits.take(1) + (if (digits.length > 1) "." + digits.drop(1) else "") +
            "e" + (if (exponent < 0) "-" else "+") + abs(exponent)
    }

    fun number(value: Any?): Double = when (value) {
        is Number -> value.toDouble().takeIf(Double::isFinite) ?: 0.0
        is Boolean -> if (value) 1.0 else 0.0
        is String -> value.trim().takeIf(NUMBER::matches)?.toDoubleOrNull()?.takeIf(Double::isFinite) ?: 0.0
        else -> 0.0
    }

    fun truthy(value: Any?): Boolean = when (value) {
        is Boolean -> value
        is Number -> value.toDouble().let { it.isFinite() && it != 0.0 }
        is String -> value.isNotBlank()
        else -> false
    }

    /** `key`, `!key`, `key=value` or `key!=value`; no condition always holds. */
    fun holds(condition: String?, state: ViewState): Boolean {
        val text = condition?.trim() ?: return true
        if (text.isEmpty() || text.length > MAX_CONDITION) return true
        val differs = text.indexOf("!=")
        if (differs > 0) {
            val key = text.substring(0, differs).trim()
            return isKey(key) && format(state[key]) != text.substring(differs + 2).trim()
        }
        val equals = text.indexOf('=')
        if (equals > 0) {
            val key = text.substring(0, equals).trim()
            return isKey(key) && format(state[key]) == text.substring(equals + 1).trim()
        }
        if (text.startsWith("!")) return text.drop(1).trim().let { isKey(it) && !truthy(state[it]) }
        return isKey(text) && truthy(state[text])
    }

    /** [template] with each `{expression}` worked out; one that is not valid stays as it is written. */
    fun fill(template: String, state: ViewState): String {
        if ('{' !in template && '}' !in template) return template
        val out = StringBuilder()
        var at = 0
        while (at < template.length) {
            val char = template[at]
            if ((char == '{' || char == '}') && template.getOrNull(at + 1) == char) {
                out.append(char)
                at += 2
                continue
            }
            if (char == '{') {
                val end = template.indexOf('}', at + 1)
                val value = if (end > at + 1) expression(template.substring(at + 1, end), state) else null
                if (value != null) {
                    out.append(value)
                    at = end + 1
                    continue
                }
            }
            out.append(char)
            at++
        }
        return out.toString()
    }

    private fun expression(source: String, state: ViewState): String? {
        val text = source.trim()
        if (text.isEmpty() || text.length > MAX_EXPRESSION) return null
        if (isKey(text) && text in state) return format(state[text])
        return evaluate(text, state)?.let(::format)
    }

    /** A figure that may be a number, `"key"` or `"{expression}"`. */
    fun figure(value: Any?, state: ViewState): Double = when (value) {
        is Number -> value.toDouble().takeIf(Double::isFinite) ?: 0.0
        is String -> evaluate(value.trim().let { if (it.startsWith("{") && it.endsWith("}")) it.drop(1).dropLast(1).trim() else it }, state) ?: 0.0
        else -> 0.0
    }

    /** `+ - * /`, brackets, a leading minus, round, floor, ceil, abs, min and max; null when it is none of that. */
    fun evaluate(source: String, state: ViewState): Double? {
        val text = source.trim()
        if (text.isEmpty() || text.length > MAX_EXPRESSION) return null
        return runCatching { Reader(text, state).read() }.getOrNull()?.let { if (it.isFinite()) it else 0.0 }
    }

    private class Reader(private val text: String, private val state: ViewState) {
        private var at = 0
        private var operations = 0

        fun read(): Double {
            val value = sum(0)
            check(peek() == null)
            return value
        }

        private fun peek(): Char? {
            while (at < text.length && text[at] in " \t\n\r") at++
            return text.getOrNull(at)
        }

        private fun take(char: Char): Boolean = (peek() == char).also { if (it) at++ }
        private fun tick() = check(++operations <= MAX_OPERATIONS)
        private fun finite(value: Double) = if (value.isFinite()) value else 0.0

        private fun sum(depth: Int): Double {
            check(depth <= MAX_NESTING)
            var left = product(depth + 1)
            while (true) {
                left = if (take('+')) { tick(); finite(left + product(depth + 1)) }
                    else if (take('-')) { tick(); finite(left - product(depth + 1)) }
                    else return left
            }
        }

        private fun product(depth: Int): Double {
            check(depth <= MAX_NESTING)
            var left = signed(depth + 1)
            while (true) {
                left = if (take('*')) { tick(); finite(left * signed(depth + 1)) }
                    else if (take('/')) { tick(); signed(depth + 1).let { if (it == 0.0) 0.0 else finite(left / it) } }
                    else return left
            }
        }

        private fun signed(depth: Int): Double {
            check(depth <= MAX_NESTING)
            if (take('-')) { tick(); return finite(-signed(depth + 1)) }
            if (take('+')) { tick(); return signed(depth + 1) }
            return single(depth + 1)
        }

        private fun single(depth: Int): Double {
            check(depth <= MAX_NESTING)
            val first = checkNotNull(peek())
            if (take('(')) return sum(depth + 1).also { check(take(')')) }
            val start = at
            if (first.isDigit() || first == '.') {
                var dots = 0
                while (at < text.length && (text[at] in '0'..'9' || (text[at] == '.' && dots++ == 0))) at++
                return text.substring(start, at).toDouble()
            }
            check(first in 'a'..'z' || first in 'A'..'Z' || first == '_')
            while (at < text.length && (text[at] in 'a'..'z' || text[at] in 'A'..'Z' || text[at] in '0'..'9' || text[at] == '_' || text[at] == '.')) at++
            val name = text.substring(start, at)
            if (!take('(')) return number(state[name])
            tick()
            val values = ArrayList<Double>(2)
            if (peek() != ')') do { check(values.size < 2); values += sum(depth + 1) } while (take(','))
            check(take(')'))
            return apply(name, values)
        }

        private fun apply(name: String, values: List<Double>): Double {
            check(values.size == (if (name == "min" || name == "max") 2 else 1) || (name == "round" && values.size == 2))
            val value = values[0]
            return when (name) {
                "round" -> 10.0.pow(values.getOrElse(1) { 0.0 }.coerceIn(0.0, 6.0).toInt()).let { floor(value * it + 0.5) / it }
                "floor" -> floor(value)
                "ceil" -> ceil(value)
                "abs" -> abs(value)
                "min" -> min(value, values[1])
                "max" -> max(value, values[1])
                else -> error("no such function")
            }
        }
    }

    /** What a press did: the state after it, or words for the person to send, or a link for them to open. */
    class Outcome(val state: ViewState, val request: String? = null, val link: String? = null)

    fun act(action: JSONObject?, state: ViewState): Outcome {
        action ?: return Outcome(state)
        action.optJSONObject("set")?.let { set ->
            return Outcome(state + set.keys().asSequence().filter { isKey(it) && isScalar(set.get(it)) }.associateWith { scalar(set.get(it)) })
        }
        (action.opt("toggle") as? String)?.takeIf(::isKey)?.let { return Outcome(state + (it to !truthy(state[it]))) }
        (action.opt("inc") as? String)?.takeIf(::isKey)?.let { key ->
            val by = action.finite("by") ?: 1.0
            return Outcome(state + (key to step(number(state[key]), by, action.finite("min"), action.finite("max"))))
        }
        (action.opt("request") as? String)?.let { template ->
            return Outcome(state, request = fill(template, state).trim().take(MAX_REQUEST).ifEmpty { null })
        }
        (action.opt("openUrl") as? String)?.let { return Outcome(state, link = it.takeIf(DynamicUiEvent::isOpenableLink)) }
        return Outcome(state)
    }

    fun step(current: Double, by: Double, least: Double?, most: Double?): Double {
        var next = current + by
        least?.let { next = max(it, next) }
        most?.let { next = min(it, next) }
        return clean(if (next.isFinite()) next else current)
    }

    fun clean(value: Double): Double = if (value == 0.0 || !value.isFinite()) 0.0 else BigDecimal(value).round(MathContext(DIGITS)).toDouble()

    private const val DIGITS = 12
    private const val MAX_CONDITION = 80
    private const val CLOSE_SHARE = 0.65
    private const val FLOOR_SHARE = 0.4

    /** A chart's range: from zero, or from a little under the least when the values stand close together far above it. */
    fun domain(values: List<Double>): Pair<Double, Double> {
        val finite = values.filter(Double::isFinite)
        if (finite.isEmpty()) return 0.0 to 1.0
        val low = finite.min()
        val high = finite.max()
        var base = if (low < 0) low else 0.0
        if (low > 0 && high > low && low / high > CLOSE_SHARE) base = low - (high - low) * FLOOR_SHARE
        return clean(base) to clean(if (high > base) high else base + 1)
    }

    /** Round grid values in a range, about three of them. */
    fun ticks(base: Double, top: Double): List<Double> {
        val raw = (top - base) / 3
        val step = if (!raw.isFinite() || raw <= 0) 1.0 else 10.0.pow(floor(log10(raw))).let { power ->
            val share = raw / power
            power * when { share <= 1 -> 1.0; share <= 2 -> 2.0; share <= 2.5 -> 2.5; share <= 5 -> 5.0; else -> 10.0 }
        }
        val first = ceil(base / step)
        return (0 until 12).map { clean((first + it) * step) }.takeWhile { it <= top + step * 0.001 }
            .filter { it > base + step * 0.001 || (base == 0.0 && it == 0.0) }
    }

    /** The slope at each point of a smooth line that never passes its points. */
    fun slopes(points: List<Pair<Float, Float>>): FloatArray {
        val count = points.size
        if (count < 2) return FloatArray(count)
        val slope = FloatArray(count - 1) { (points[it + 1].first - points[it].first).let { dx ->
            if (dx == 0f) 0f else (points[it + 1].second - points[it].second) / dx } }
        val at = FloatArray(count) { when (it) {
            0 -> slope[0]
            count - 1 -> slope[count - 2]
            else -> if (slope[it - 1] * slope[it] <= 0) 0f else (slope[it - 1] + slope[it]) / 2f
        } }
        for (i in 0 until count - 1) {
            if (slope[i] == 0f) { at[i] = 0f; at[i + 1] = 0f; continue }
            val a = at[i] / slope[i]
            val b = at[i + 1] / slope[i]
            val size = a * a + b * b
            if (size > 9f) {
                val share = 3f / sqrt(size)
                at[i] = share * a * slope[i]
                at[i + 1] = share * b * slope[i]
            }
        }
        return at
    }
}

internal fun JSONArray?.nodes(): List<JSONObject> = this?.let { array -> (0 until array.length()).mapNotNull(array::optJSONObject) }.orEmpty()

internal fun JSONObject.finite(name: String): Double? = (opt(name) as? Number)?.toDouble()?.takeIf(Double::isFinite)

/** A text the author wrote; null when it is missing, empty or no text. */
internal fun JSONObject.words(name: String): String? = when (val value = opt(name)) {
    is String -> value.ifEmpty { null }
    is Number -> ViewTree.format(value.toDouble())
    else -> null
}
