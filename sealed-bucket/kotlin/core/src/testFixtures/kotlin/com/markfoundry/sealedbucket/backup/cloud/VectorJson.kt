package com.markfoundry.sealedbucket.backup.cloud

/**
 * The vectors' JSON: two spaces of indent, keys in the order given, a list of objects one object a line, and every character outside printable ASCII
 * escaped, so the bytes are the same from every JDK and no editor can change a letter's normal form. A fixture, so the vector writers of
 * this module and of a host app's tests share it.
 */
object VectorJson {
    fun write(v: Any?, indent: String = ""): String = when (v) {
        null -> "null"
        is String -> quote(v)
        is Number, is Boolean -> v.toString()
        is Map<*, *> -> v.entries.joinToString(",\n", "{\n", "\n$indent}") { "$indent  ${quote(it.key as String)}: ${write(it.value, "$indent  ")}" }
        is List<*> ->
            if (v.any { it is Map<*, *> }) v.joinToString(",\n$indent  ", "[\n$indent  ", "\n$indent]") { write(it, "$indent  ") }
            else v.joinToString(", ", "[", "]") { write(it, indent) }
        else -> error("not JSON: $v")
    }

    private fun quote(text: String): String = text.fold(StringBuilder("\"")) { b, c ->
        when {
            c == '"' || c == '\\' -> b.append('\\').append(c)
            c < ' ' || c > '~' -> b.append("\\u%04x".format(c.code))
            else -> b.append(c)
        }
    }.append('"').toString()
}
