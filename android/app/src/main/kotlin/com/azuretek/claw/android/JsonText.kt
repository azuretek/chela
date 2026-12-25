package com.azuretek.claw.android

/**
 * JSON text written the way JavaScript's JSON.stringify writes it.
 *
 * The install statements this client hands a page are compared byte for byte with the
 * golden cases in core/fixtures, which core's own modules produce with JSON.stringify.
 * org.json cannot be used for that: the JVM test classpath carries the reference
 * org.json, whose objects do not keep their keys in insertion order, so the same code
 * would write different bytes in a test and on a phone. Building the text here keeps
 * one encoder for both, with the key order the caller states.
 */
object JsonText {
    /** A string literal, escaped as JSON.stringify escapes it. */
    fun quote(text: String): String {
        val out = StringBuilder("\"")
        for (ch in text) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch < ' ') out.append(String.format("\\u%04x", ch.code)) else out.append(ch)
            }
        }
        return out.append('"').toString()
    }

    /** A JSON array of strings, in the order given. */
    fun strings(values: List<String>): String = values.joinToString(",", "[", "]") { quote(it) }

    /** A JSON object from already-encoded values, in the order given. */
    fun obj(entries: List<Pair<String, String>>): String =
        entries.joinToString(",", "{", "}") { quote(it.first) + ":" + it.second }
}
