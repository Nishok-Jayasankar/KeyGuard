package com.keywordguard.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Sends alerts to approved contacts by Telegram and SMS. Call off the main thread. */
object AlertSender {

    private const val TAG = "KeywordGuard.Alert"

    data class Result(val sent: Int, val failed: List<String>) {
        fun summary(): String = when {
            sent == 0 && failed.isEmpty() -> "not sent: no contacts set up"
            failed.isEmpty() -> "sent to ${people(sent)}"
            else -> "sent to ${people(sent)}, failed: ${failed.joinToString("; ")}"
        }
    }

    private fun people(n: Int) = if (n == 1) "1 person" else "$n people"

    /**
     * Sends [message] to every approved contact, plus [alsoTelegram] / [alsoSms]
     * (used to tell a contact that they are being removed).
     */
    fun sendAll(
        context: Context,
        prefs: Prefs,
        message: String,
        alsoTelegram: List<String> = emptyList(),
        alsoSms: List<String> = emptyList(),
    ): Result {
        var sent = 0
        val failed = mutableListOf<String>()

        // SMS first: it is handed to the phone app at once, so it gets out even if this app is removed next.
        val numbers = (prefs.smsNumbers() + alsoSms).distinct()
        if (numbers.isNotEmpty()) {
            if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                failed += "SMS permission not granted"
            } else {
                for (number in numbers) {
                    val error = sendSms(context, number, message)
                    if (error == null) sent++ else failed += "SMS $number: $error"
                }
            }
        }

        val token = prefs.telegramToken
        if (token.isNotBlank()) {
            for (chatId in (prefs.telegramChatIds() + alsoTelegram).distinct()) {
                val error = sendTelegram(token, chatId, message)
                if (error == null) sent++ else failed += "Telegram $chatId: $error"
            }
        }
        return Result(sent, failed)
    }

    /** Returns null on success, otherwise a short error. */
    fun sendTelegram(token: String, chatId: String, text: String): String? = try {
        val body = "chat_id=" + enc(chatId) + "&text=" + enc(text.take(4000))
        val (code, response) = http("https://api.telegram.org/bot$token/sendMessage", body)
        if (code == 200) null else "HTTP $code ${describeTelegramError(response)}".trim()
    } catch (e: Exception) {
        Log.w(TAG, "Telegram send failed", e)
        e.javaClass.simpleName
    }

    fun sendSms(context: Context, number: String, text: String): String? = try {
        val sms: SmsManager = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION") SmsManager.getDefault()
        }
        val parts = try {
            sms.divideMessage(text)
        } catch (e: SecurityException) {
            // Newer Android needs a phone-state permission for divideMessage; split it ourselves instead.
            ArrayList(SmsSplitter.split(text))
        }
        sms.sendMultipartTextMessage(number, null, parts, null, null)
        null
    } catch (e: Exception) {
        Log.w(TAG, "SMS send failed", e)
        e.message ?: e.javaClass.simpleName
    }

    /** People who have sent your bot a message, as (chat id, display name). */
    fun fetchTelegramChats(token: String): List<Pair<String, String>> {
        val (code, response) = http("https://api.telegram.org/bot$token/getUpdates", null)
        if (code != 200) throw IllegalStateException("Telegram said HTTP $code ${describeTelegramError(response)}")
        val results = JSONObject(response).optJSONArray("result") ?: return emptyList()
        val chats = LinkedHashMap<String, String>()
        for (i in 0 until results.length()) {
            val update = results.getJSONObject(i)
            val msg = update.optJSONObject("message") ?: update.optJSONObject("edited_message") ?: continue
            val chat = msg.optJSONObject("chat") ?: continue
            val id = chat.opt("id")?.toString() ?: continue
            val name = listOf(chat.optString("first_name"), chat.optString("last_name"))
                .filter { it.isNotBlank() }.joinToString(" ")
                .ifBlank { chat.optString("title") }
                .ifBlank { chat.optString("username") }
                .ifBlank { "Chat $id" }
            val username = chat.optString("username").takeIf { it.isNotBlank() }?.let { " (@$it)" } ?: ""
            chats[id] = name + username
        }
        return chats.map { it.key to it.value }
    }

    private fun http(url: String, formBody: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            if (formBody != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    private fun describeTelegramError(response: String): String =
        runCatching { JSONObject(response).optString("description") }.getOrDefault("")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
