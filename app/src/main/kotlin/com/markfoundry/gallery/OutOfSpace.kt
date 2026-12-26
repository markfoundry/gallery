package com.markfoundry.gallery

/**
 * What the words of a failure and of its causes say: a write that ran out of room (ENOSPC, a quota) as opposed to any other
 * failure. The same markers the backup target reads for a full drive; Android gives the errno only in the message.
 */
internal fun Throwable.isOutOfSpace(): Boolean {
    val text = generateSequence(this) { it.cause }.take(OUT_OF_SPACE_CAUSES).mapNotNull { it.message }.joinToString(" | ")
    return "ENOSPC" in text || "No space left" in text || "EDQUOT" in text
}

private const val OUT_OF_SPACE_CAUSES = 5
