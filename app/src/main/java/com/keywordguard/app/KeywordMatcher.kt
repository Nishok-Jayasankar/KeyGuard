package com.keywordguard.app

import java.text.Normalizer

/**
 * Finds keywords in text. Pure Kotlin (no Android), so it is unit-tested in app/src/test.
 *
 * - Case-insensitive, whole words: "bet" matches "Bet now" but not "better" or "alphabet".
 * - A trailing * matches word starts: "gambl*" matches "gamble", "gambling", "gambler".
 * - Phrases match across spaces/punctuation: "free money" matches "free-money" and "free   money".
 * - Fancy Unicode letters (𝗯𝗲𝘁, ｂｅｔ) and invisible characters are normalized away first.
 */
class KeywordMatcher(keywords: List<String>) {

    data class Hit(val keyword: String, val start: Int, val end: Int)

    private val patterns: List<Pair<String, Regex>> = keywords
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .distinctBy { it.lowercase() }
        .mapNotNull { kw -> buildPattern(kw)?.let { kw to it } }

    val isEmpty: Boolean get() = patterns.isEmpty()

    /** All keywords found in [text], each with the position of its first occurrence in the normalized text. */
    fun find(text: String): List<Hit> {
        if (patterns.isEmpty() || text.isBlank()) return emptyList()
        val normalized = normalize(text)
        return patterns.mapNotNull { (kw, regex) ->
            regex.find(normalized)?.let { Hit(kw, it.range.first, it.range.last + 1) }
        }
    }

    /** Up to [maxLen] characters of [text] centred on the first hit, for the AI check and the alert. */
    fun snippet(text: String, hit: Hit, maxLen: Int = 400): String {
        val normalized = normalize(text)
        if (normalized.length <= maxLen) return normalized.trim()
        val half = (maxLen - (hit.end - hit.start)) / 2
        val from = (hit.start - half).coerceAtLeast(0)
        val to = (from + maxLen).coerceAtMost(normalized.length)
        val prefix = if (from > 0) "…" else ""
        val suffix = if (to < normalized.length) "…" else ""
        return prefix + normalized.substring(from, to).trim() + suffix
    }

    companion object {
        private val INVISIBLE = Regex("[\\u00AD\\u200B-\\u200F\\u2060-\\u2064\\uFEFF]")

        fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFKC).replace(INVISIBLE, "")

        private fun buildPattern(keyword: String): Regex? {
            val prefixMatch = keyword.endsWith("*")
            val core = normalize(keyword.removeSuffix("*")).trim()
            if (core.isEmpty()) return null
            val words = core.split(Regex("\\s+")).joinToString("[\\s\\p{Punct}_]+") { Regex.escape(it) }
            val start = if (core.first().isLetterOrDigit()) "(?<![\\p{L}\\p{N}])" else ""
            val end = if (!prefixMatch && core.last().isLetterOrDigit()) "(?![\\p{L}\\p{N}])" else ""
            return Regex(start + words + end, setOf(RegexOption.IGNORE_CASE))
        }
    }
}
