package jp.vwe.editor

import org.json.JSONObject

/**
 * Rule engine for the MQTT monitor (spec item B10).
 *
 * A rule watches a topic pattern (MQTT wildcards + and #) and a
 * payload condition — always, contains, regex, or a JSON field
 * comparison — and marks matching messages in the log and in a
 * dedicated hits file. Receive-only: rules never send anything.
 * Matching mirrors tests/mqtt_test.py.
 */
object MonitorRules {

    data class Rule(
        var name: String,
        var topicPattern: String,
        var kind: String,          // always | contains | regex | json
        var text: String = "",     // contains / regex pattern
        var jsonField: String = "",
        var jsonOp: String = ">",
        var jsonValue: String = "",
        var enabled: Boolean = true
    )

    fun topicMatches(pattern: String, topic: String): Boolean {
        val pp = pattern.split("/")
        val tp = topic.split("/")
        for (i in pp.indices) {
            val p = pp[i]
            if (p == "#") return true
            if (i >= tp.size) return false
            if (p == "+") continue
            if (p != tp[i]) return false
        }
        return tp.size == pp.size
    }

    // Compiled patterns, kept across messages: a busy
    // broker delivers hundreds of messages a minute and
    // recompiling every rule's regex for each one was
    // pure waste (audit 2026-11-28). An invalid pattern
    // is cached as null and simply never matches.
    private val regexCache = HashMap<String, Regex?>()

    private fun compiledRegex(pattern: String): Regex? {
        synchronized(regexCache) {
            if (regexCache.containsKey(pattern)) return regexCache[pattern]
            val compiled = try {
                Regex(pattern)
            } catch (e: Exception) {
                null
            }
            if (regexCache.size > 64) regexCache.clear()
            regexCache[pattern] = compiled
            return compiled
        }
    }

    fun matches(rule: Rule, topic: String, payloadText: String): Boolean {
        if (!rule.enabled) return false
        if (!topicMatches(rule.topicPattern, topic)) return false
        return when (rule.kind) {
            "always" -> true
            "contains" -> payloadText.contains(rule.text)
            "regex" -> compiledRegex(rule.text)?.containsMatchIn(payloadText) ?: false
            "json" -> jsonMatches(rule, payloadText)
            else -> false
        }
    }

    private fun jsonMatches(rule: Rule, payloadText: String): Boolean {
        val root = try {
            JSONObject(payloadText)
        } catch (e: Exception) {
            return false
        }
        var cur: Any = root
        for (part in rule.jsonField.split(".")) {
            val obj = cur as? JSONObject ?: return false
            if (!obj.has(part)) return false
            cur = obj.get(part)
        }
        val target = rule.jsonValue.toDoubleOrNull()
        val actual = when (cur) {
            is Number -> cur.toDouble()
            is String -> cur.toDoubleOrNull()
            else -> null
        }
        if (target != null && actual != null) {
            return when (rule.jsonOp) {
                "=" -> actual == target
                "<" -> actual < target
                ">" -> actual > target
                "<=" -> actual <= target
                ">=" -> actual >= target
                "<>" -> actual != target
                else -> false
            }
        }
        return rule.jsonOp == "=" && cur.toString() == rule.jsonValue
    }

    fun describe(rule: Rule): String {
        val cond = when (rule.kind) {
            "always" -> "すべて"
            "contains" -> "「${rule.text}」を含む"
            "regex" -> "正規表現 ${rule.text}"
            "json" -> "${rule.jsonField} ${rule.jsonOp} ${rule.jsonValue}"
            else -> rule.kind
        }
        return "${rule.topicPattern} / $cond"
    }
}
