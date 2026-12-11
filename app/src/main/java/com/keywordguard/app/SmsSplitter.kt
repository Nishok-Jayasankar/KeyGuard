package com.keywordguard.app

/**
 * Splits a message into SMS-sized parts. Used when Android's own SmsManager.divideMessage
 * is blocked (newer Android versions need a phone-state permission for it). Pure Kotlin, unit-tested.
 *
 * Plain text uses the 7-bit SMS alphabet: 160 characters in one SMS, 153 per part when split.
 * Anything else (emoji, curly quotes, most non-English letters) uses UCS-2: 70 in one SMS, 67 per part.
 */
object SmsSplitter {

    private const val GSM_BASIC =
        "@£\$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?" +
            "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà"

    fun isGsm(text: String) = text.all { it in GSM_BASIC }

    fun split(text: String): List<String> {
        if (text.isEmpty()) return listOf("")
        val gsm = isGsm(text)
        val single = if (gsm) 160 else 70
        if (text.length <= single) return listOf(text)
        val size = if (gsm) 153 else 67

        val parts = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + size, text.length)
            if (end < text.length) {
                // Never cut an emoji (surrogate pair) in half.
                if (Character.isHighSurrogate(text[end - 1])) end--
                // Prefer to break after a space or newline in the last third of the part.
                val breakAt = text.lastIndexOfAny(charArrayOf(' ', '\n'), end - 1)
                if (breakAt >= start + size * 2 / 3) end = breakAt + 1
            }
            parts += text.substring(start, end)
            start = end
        }
        return parts
    }
}
