package com.markfoundry.sealedbucket.oracle.backup.cloud

/**
 * Whether a text is JSON as RFC 8259 writes it, and nothing more lenient. **Android's `org.json` is lenient** where the library the unit tests run against is not (a number
 * with a leading zero is read as octal, `0x10` as hex, a bare word or a single-quoted string as a string, a key given twice keeps the last value, `;` and `=>` separate
 * keys and values, comments are skipped), so a line read there could mean something else than the same line read here. The index's lines and `repo.json` are looked at by
 * this first, so **both read exactly the same set of texts** (docs/CLOUD_BACKUP.md section 5): one that is not strict JSON is damaged, whatever `org.json` would have made of it.
 * Keys within one object must differ (a duplicate is damage, not "the last one wins"); **at most [MAX_DEPTH] levels of nesting** (the top-level object or array is level 1).
 */
@SealedBucketInternal
object StrictJson {
    const val MAX_DEPTH = 16

    fun isValid(text: String): Boolean = try {
        val p = Parser(text)
        p.skipSpace()
        p.value(0)
        p.skipSpace()
        p.atEnd()
    } catch (_: Bad) {
        false
    }

    private class Bad : Exception()

    private class Parser(private val s: String) {
        private var i = 0

        fun atEnd() = i == s.length

        fun skipSpace() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        private fun peek(): Char = if (i < s.length) s[i] else throw Bad()

        private fun expect(c: Char) {
            if (peek() != c) throw Bad()
            i++
        }

        /** [depth] is the number of containers this value sits in (0 at the top); an object or an array is one more level, and more than [MAX_DEPTH] levels are refused. */
        fun value(depth: Int) {
            when (peek()) {
                '{' -> obj(depth)
                '[' -> array(depth)
                '"' -> string()
                't' -> word("true")
                'f' -> word("false")
                'n' -> word("null")
                else -> number()
            }
        }

        private fun word(w: String) {
            if (!s.startsWith(w, i)) throw Bad()
            i += w.length
        }

        private fun obj(depth: Int) {
            if (depth + 1 > MAX_DEPTH) throw Bad()
            expect('{')
            skipSpace()
            val keys = HashSet<String>()
            if (peek() == '}') {
                i++
                return
            }
            while (true) {
                skipSpace()
                if (peek() != '"') throw Bad()
                if (!keys.add(string())) throw Bad()
                skipSpace()
                expect(':')
                skipSpace()
                value(depth + 1)
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return
                    }
                    else -> throw Bad()
                }
            }
        }

        private fun array(depth: Int) {
            if (depth + 1 > MAX_DEPTH) throw Bad()
            expect('[')
            skipSpace()
            if (peek() == ']') {
                i++
                return
            }
            while (true) {
                skipSpace()
                value(depth + 1)
                skipSpace()
                when (peek()) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return
                    }
                    else -> throw Bad()
                }
            }
        }

        /** A string; the text it holds (escapes resolved) is what a key is compared by. */
        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val c = peek()
                i++
                when {
                    c == '"' -> return out.toString()
                    c < ' ' -> throw Bad()
                    c != '\\' -> out.append(c)
                    else -> {
                        when (val e = peek()) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (i + 5 > s.length) throw Bad()
                                val hex = s.substring(i + 1, i + 5)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw Bad()
                                out.append(hex.toInt(16).toChar())
                                i += 4
                            }
                            else -> throw Bad()
                        }
                        i++
                    }
                }
            }
        }

        /** `-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?` and nothing else: no leading zero, no `+`, no `.5`, no `5.`, no hex. */
        private fun number() {
            if (peek() == '-') i++
            when (peek()) {
                '0' -> i++
                in '1'..'9' -> digits()
                else -> throw Bad()
            }
            if (i < s.length && s[i] == '.') {
                i++
                if (peek() !in '0'..'9') throw Bad()
                digits()
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (peek() !in '0'..'9') throw Bad()
                digits()
            }
        }

        private fun digits() {
            while (i < s.length && s[i] in '0'..'9') i++
        }
    }
}
