package com.keywordguard.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeywordMatcherTest {

    private fun matches(keywords: List<String>, text: String) =
        KeywordMatcher(keywords).find(text).map { it.keyword }

    @Test fun wholeWordsOnly() {
        assertEquals(listOf("bet"), matches(listOf("bet"), "Place a BET now"))
        assertTrue(matches(listOf("bet"), "better alphabet between").isEmpty())
    }

    @Test fun prefixWildcard() {
        assertEquals(listOf("gambl*"), matches(listOf("gambl*"), "best gambling sites"))
        assertTrue(matches(listOf("gambl*"), "ungamble").isEmpty())
    }

    @Test fun phrasesAcrossSpacesAndPunctuation() {
        val kw = listOf("free money")
        assertEquals(kw, matches(kw, "get free-money today"))
        assertEquals(kw, matches(kw, "get FREE   money"))
        assertTrue(matches(kw, "money for free").isEmpty())
    }

    @Test fun fancyUnicodeAndInvisibleCharacters() {
        assertEquals(listOf("bet"), matches(listOf("bet"), "𝗯𝗲𝘁 365"))     // math bold letters
        assertEquals(listOf("bet"), matches(listOf("bet"), "ｂｅｔ"))         // full-width letters
        assertEquals(listOf("bet"), matches(listOf("bet"), "b\u200Bet"))  // zero-width space
    }

    @Test fun commentsAndBlanksIgnored() {
        val m = KeywordMatcher(listOf("# not a keyword", "  ", "casino"))
        assertEquals(listOf("casino"), m.find("# not a keyword casino").map { it.keyword })
    }

    @Test fun regexCharactersAreLiteral() {
        assertEquals(listOf("c++"), matches(listOf("c++"), "learning c++ today"))
        assertTrue(matches(listOf("a.b"), "axb").isEmpty())
    }

    @Test fun snippetCentresOnHit() {
        val m = KeywordMatcher(listOf("casino"))
        val text = "x".repeat(1000) + " casino " + "y".repeat(1000)
        val s = m.snippet(text, m.find(text).first(), maxLen = 100)
        assertTrue(s.contains("casino"))
        assertTrue(s.length <= 102)
    }
}
