package com.keywordguard.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsSplitterTest {

    @Test fun shortTextIsOnePart() {
        assertEquals(listOf("hello"), SmsSplitter.split("hello"))
        assertEquals(1, SmsSplitter.split("a".repeat(160)).size)
        assertEquals(1, SmsSplitter.split("⚠️" + "a".repeat(60)).size)
    }

    @Test fun detectsAlphabet() {
        assertTrue(SmsSplitter.isGsm("Keyword: casino (typed) 12:30"))
        assertFalse(SmsSplitter.isGsm("⚠️ alert"))
        assertFalse(SmsSplitter.isGsm("“quoted”"))
    }

    @Test fun partsFitAndRejoin() {
        val gsm = "word ".repeat(100).trim()
        val gsmParts = SmsSplitter.split(gsm)
        assertTrue(gsmParts.all { it.length <= 153 })
        assertEquals(gsm, gsmParts.joinToString(""))

        val ucs = "⚠️ Keyword Guard: " + "палата ".repeat(40)
        val ucsParts = SmsSplitter.split(ucs)
        assertTrue(ucsParts.size > 1)
        assertTrue(ucsParts.all { it.length <= 67 })
        assertEquals(ucs, ucsParts.joinToString(""))
    }

    @Test fun neverSplitsAnEmoji() {
        val text = "x".repeat(66) + "😀" + "y".repeat(100)
        val parts = SmsSplitter.split(text)
        assertEquals(text, parts.joinToString(""))
        parts.forEach { assertFalse(Character.isHighSurrogate(it.last())) }
    }
}
