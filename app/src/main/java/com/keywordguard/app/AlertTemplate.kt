package com.keywordguard.app

/**
 * Fills in the alert message the owner wrote. Pure Kotlin, unit-tested.
 *
 * Placeholders: {name} {keyword} {app} {how} {time} {reason} {text}.
 * A line is dropped when every placeholder on it is empty, so "AI: {reason}" disappears
 * when the AI check is off, and "Text: “{text}”" disappears when typed text is not shared.
 * Unknown placeholders are left as they are.
 */
object AlertTemplate {

    const val DEFAULT = "⚠️ Keyword alert from {name}'s phone\n" +
        "Keyword: {keyword}\n" +
        "App: {app} ({how})\n" +
        "Time: {time}\n" +
        "AI: {reason}\n" +
        "Text: “{text}”"

    /** Placeholder, and the label shown on its insert button. */
    val PLACEHOLDERS = listOf(
        "name" to "Your name",
        "keyword" to "Keyword",
        "app" to "App",
        "how" to "How",
        "time" to "Time",
        "reason" to "AI reason",
        "text" to "Typed text",
    )

    private val TOKEN = Regex("\\{([a-z]+)\\}")

    fun render(template: String, values: Map<String, String>): String {
        val source = template.ifBlank { DEFAULT }
        return source.lines().mapNotNull { line ->
            val keys = TOKEN.findAll(line).map { it.groupValues[1] }.filter { it in values }.toList()
            if (keys.isNotEmpty() && keys.all { values[it].isNullOrBlank() }) return@mapNotNull null
            TOKEN.replace(line) { m -> values[m.groupValues[1]] ?: m.value }
        }.joinToString("\n").trim()
    }
}
