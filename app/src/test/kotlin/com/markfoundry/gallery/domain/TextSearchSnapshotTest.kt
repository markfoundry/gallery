package com.markfoundry.gallery.domain

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSearchSnapshotTest {
    private fun snapshot(vararg rows: Pair<Long, String>) = TextSnapshot(rows.map { it.first }.toLongArray(), rows.map { TextNorm.fold(it.second) }.toTypedArray())

    @Test
    fun findsEveryRowWithAllTheWords() {
        val s = snapshot(1L to "Wi-Fi password: hunter2", 2L to "Boarding pass gate B12", 3L to "Shopping list: milk, eggs")
        assertEquals(listOf(1L, 2L), s.search(listOf("pass")).map { it.id }.sorted())
        assertEquals(listOf(3L), s.search(listOf("milk", "eggs")).map { it.id })
        assertTrue(s.search(listOf("zebra")).isEmpty())
        assertTrue(s.search(emptyList()).isEmpty())
    }

    @Test
    fun wholeWordsComeFirstThenEarlierMatchesThenNewerPhotos() {
        val s = snapshot(
            1L to "xxxxxxxxxxxxxxxxxxxx password",
            2L to "password",
            3L to "passwords and more",
            4L to "password reset",
        )
        // 2 and 4 are whole words at position 0 (newer id first); 1 is a whole word later; 3 is a prefix only.
        assertEquals(listOf(4L, 2L, 1L, 3L), s.search(listOf("password")).map { it.id })
    }

    @Test
    fun theAllowedFilterAndTheCapApply() {
        val s = snapshot(*(1L..50L).map { it to "invoice number $it" }.toTypedArray())
        assertEquals(10, s.search(listOf("invoice"), max = 10).size)
        val even = s.search(listOf("invoice"), allowed = { it % 2 == 0L })
        assertEquals(25, even.size)
        assertTrue(even.all { it.id % 2 == 0L })
        // A photo the filter refuses never takes a place in the cap.
        assertEquals(5, s.search(listOf("invoice"), allowed = { it % 2 == 0L }, max = 5).size)
    }

    @Test
    fun anEmptySnapshotIsFine() {
        assertTrue(TextSnapshot(LongArray(0), emptyArray()).search(listOf("a1")).isEmpty())
        assertEquals(0, TextSnapshot(LongArray(0), emptyArray()).size)
    }

    /** A 50,000-photo library where a third of the photos have about 150 characters of text: a search stays far inside a frame budget of a few. */
    @Test
    fun fiftyThousandPhotosSearchQuickly() {
        val words = listOf(
            "invoice", "total", "amount", "password", "flight", "boarding", "gate", "meeting", "agenda", "receipt", "order", "delivery", "address",
            "street", "phone", "number", "ticket", "seat", "date", "name", "account", "balance", "payment", "card", "bank", "menu", "price", "tax",
            "你好", "密码", "订单", "地址", "电话", "发票", "金额",
        )
        val rnd = Random(7)
        val ids = LongArray(16_700) { it.toLong() * 3 }
        val norms = Array(ids.size) {
            val sb = StringBuilder()
            while (sb.length < 150) sb.append(words[rnd.nextInt(words.size)]).append(' ')
            TextNorm.fold(sb.toString())
        }
        val s = TextSnapshot(ids, norms)
        repeat(3) { s.search(listOf("pass", "number")) } // warm up the JIT as the second search of a session would
        val t0 = System.nanoTime()
        val hits = s.search(listOf("pass", "number"))
        val ms = (System.nanoTime() - t0) / 1e6
        println("TextSnapshot: 16,700 texts of 150 chars, 'pass number': ${hits.size} hits in $ms ms")
        assertTrue(hits.isNotEmpty() && hits.size <= TextSnapshot.MAX_HITS)
        assertTrue("took $ms ms", ms < 250)
        // A word nothing has: the full scan with no hit.
        val t1 = System.nanoTime()
        assertTrue(s.search(listOf("zzzz")).isEmpty())
        assertTrue("took ${(System.nanoTime() - t1) / 1e6} ms", (System.nanoTime() - t1) / 1e6 < 250)
    }
}
