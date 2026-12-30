package com.markfoundry.sealedbucket.oracle.net

/**
 * What the user types for a cloud destination, checked before anything is saved or any connection is made: the endpoint
 * host, the bucket and an optional folder prefix. Pure Kotlin, so every rule is unit tested.
 */
object BucketEndpoint {
    sealed interface Host {
        data class Ok(val host: String) : Host
        data object Empty : Host
        data object NotHttps : Host
        data object HasPortPathOrUser : Host
        data object NotAName : Host
        data object AnAddress : Host
    }

    /**
     * The host in [text]: a bare name (`s3.us-west-004.backblazeb2.com`) or one with `https://` before it and a slash after.
     * Refused: another scheme, a port, a path, a user name, spaces, an IP address (dotted or bracketed), `localhost`, a name with
     * no dot, and anything that is not a DNS name. The connection goes to exactly this host.
     */
    fun host(text: String): Host {
        var t = text.trim().lowercase()
        if (t.isEmpty()) return Host.Empty
        if (t.startsWith("https://")) {
            t = t.removePrefix("https://")
        } else if ("://" in t) {
            return Host.NotHttps
        }
        t = t.removeSuffix("/")
        if (t.isEmpty()) return Host.Empty
        if (t.any { it == ':' || it == '/' || it == '@' || it == '?' || it == '#' || it == '[' || it == ']' || it == '\\' }) return Host.HasPortPathOrUser
        if (t.length > 253 || t.any { !(it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.') }) return Host.NotAName
        val labels = t.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() || it.length > 63 || it.startsWith("-") || it.endsWith("-") }) return Host.NotAName
        // An address has a last label of digits only (1.2.3.4, 10.0.0.1); no top-level domain is all digits.
        if (labels.last().all { it in '0'..'9' }) return Host.AnAddress
        if (t == "localhost" || t.endsWith(".localhost")) return Host.NotAName
        return Host.Ok(t)
    }

    /** The bucket name as S3, R2 and B2 accept it: 3 to 63 of `a-z 0-9 . -`, starting and ending with a letter or digit, no `..`, not an address. */
    fun bucket(text: String): String? {
        val t = text.trim()
        if (t.length !in 3..63 || t.any { !(it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.') }) return null
        if (!(t.first().isLetterOrDigit() && t.last().isLetterOrDigit()) || ".." in t) return null
        if (t.split('.').let { it.size == 4 && it.all { p -> p.isNotEmpty() && p.all(Char::isDigit) } }) return null
        return t
    }

    /** The folder prefix as it is put before every key: empty, or `name/` or `a/b/` (no leading slash, no `..`, no control character, 100 characters at most). Null when it cannot be one. */
    fun prefix(text: String): String? {
        val t = text.trim().trim('/')
        if (t.isEmpty()) return ""
        if (t.length > 100 || t.any { it.code < 32 || it.code == 127 || it == '\\' } || t.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return "$t/"
    }

    /** The region as the signature names it: letters, digits and dashes, 2 to 40 characters (`us-west-004`, `auto`, `eu-central-1`). */
    fun region(text: String): String? = text.trim().takeIf { it.length in 2..40 && it.all { c -> c in 'a'..'z' || c in '0'..'9' || c == '-' } }
}
