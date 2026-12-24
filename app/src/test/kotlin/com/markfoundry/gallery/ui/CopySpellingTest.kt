package com.markfoundry.gallery.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One spelling on screen: the app says "Favorites" (the collection, "Add to Favorites"), so no string the user reads
 * says "favourite". Search keeps "favourite" and "favourites" as words it understands; those are keyword lists.
 */
class CopySpellingTest {
    private val main = File("src/main/kotlin/com/markfoundry/gallery")
    private val literal = Regex(""""([^"\\]|\\.)*"""")

    @Test
    fun theCopySaysFavorites() {
        val found = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            f.readLines().withIndex().flatMap { (i, raw) ->
                val line = raw.substringBefore("//")
                literal.findAll(line)
                    .filter { it.value.contains("avourite", ignoreCase = true) }
                    // Words Search accepts (a keyword list holds the plain word as one string literal).
                    .filterNot { it.value.trim('"').lowercase() in SEARCH_WORDS }
                    .map { "${f.relativeTo(main)}:${i + 1}: ${it.value}" }
                    .toList()
            }
        }.toList()
        assertTrue("Say \"Favorites\" on screen:\n" + found.joinToString("\n"), found.isEmpty())
    }

    private companion object {
        val SEARCH_WORDS = setOf("favourite", "favourites")
    }
}
