package com.keywordguard.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AlertTemplateTest {

    private val values = mapOf(
        "name" to "Alex", "keyword" to "casino", "app" to "Chrome", "how" to "typed",
        "time" to "11:02 AM", "reason" to "Looks like gambling.", "text" to "best casino bonus",
    )

    @Test fun fillsPlaceholders() {
        assertEquals("Alex typed casino in Chrome", AlertTemplate.render("{name} typed {keyword} in {app}", values))
    }

    @Test fun defaultTemplateKeepsEveryLineWhenAllValuesPresent() {
        val out = AlertTemplate.render(AlertTemplate.DEFAULT, values)
        assertEquals(6, out.lines().size)
        assertEquals("⚠️ Keyword alert from Alex's phone", out.lines().first())
        assertEquals("Text: “best casino bonus”", out.lines().last())
    }

    @Test fun dropsLinesWhosePlaceholdersAreEmpty() {
        val out = AlertTemplate.render(AlertTemplate.DEFAULT, values + mapOf("reason" to "", "text" to ""))
        assertEquals(4, out.lines().size)
        assert(out.lines().none { it.startsWith("AI:") || it.startsWith("Text:") })
    }

    @Test fun keepsLinesWithoutPlaceholdersAndUnknownTokens() {
        val out = AlertTemplate.render("Hi!\nCall me {soon}\n{text}", values + ("text" to ""))
        assertEquals("Hi!\nCall me {soon}", out)
    }

    @Test fun blankTemplateFallsBackToDefault() {
        assertEquals(AlertTemplate.render(AlertTemplate.DEFAULT, values), AlertTemplate.render("  ", values))
    }
}
