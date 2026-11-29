package com.secondbrain.app.parser

import java.text.SimpleDateFormat
import java.util.Locale

data class KakaoParsedBatchItem(
    val text: String,
    val url: String? = null,
    val timestampMillis: Long = System.currentTimeMillis()
)

object KakaoTxtParser {
    private val dateDividerRegex = Regex("""^-*\s*(\d{4})년\s*(\d{1,2})월\s*(\d{1,2})일.*-*$""")
    private val pcLineRegex = Regex("""^\[(.+?)]\s*\[(오전|오후)\s*(\d{1,2}):(\d{2})]\s*(.+)$""")
    private val mobileLineRegex = Regex("""^(\d{4})\.\s*(\d{1,2})\.\s*(\d{1,2})\.\s*(오전|오후)\s*(\d{1,2}):(\d{2}),\s*(.+?)\s*:\s*(.+)$""")
    private val urlRegex = Regex("""https?://\S+""")
    private val systemNoise = listOf("사진을 보냈습니다.", "삭제된 메시지입니다.", "동영상을 보냈습니다.", "이모티콘을 보냈습니다.")

    fun parseAndMerge(rawInput: String): List<KakaoParsedBatchItem> {
        val rawTxt = extractTextFromEmlIfNeeded(rawInput)
        val rawItems = mutableListOf<KakaoParsedBatchItem>()
        var currentDateStr = "2026-01-01"

        for (line in rawTxt.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val dateMatch = dateDividerRegex.matchEntire(trimmed)
            if (dateMatch != null) {
                currentDateStr = "%s-%02d-%02d".format(dateMatch.groupValues[1], dateMatch.groupValues[2].toInt(), dateMatch.groupValues[3].toInt())
                continue
            }

            var msgText: String? = null
            var tsMillis = System.currentTimeMillis()

            pcLineRegex.matchEntire(trimmed)?.let { m ->
                msgText = m.groupValues[5]
                tsMillis = parseTime(currentDateStr, m.groupValues[2], m.groupValues[3].toInt(), m.groupValues[4].toInt())
            } ?: mobileLineRegex.matchEntire(trimmed)?.let { m ->
                val d = "%s-%02d-%02d".format(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt())
                tsMillis = parseTime(d, m.groupValues[4], m.groupValues[5].toInt(), m.groupValues[6].toInt())
                msgText = m.groupValues[8]
            }

            val body = msgText ?: trimmed
            if (systemNoise.any { body.contains(it) }) continue

            val foundUrl = urlRegex.find(body)?.value
            rawItems.add(KakaoParsedBatchItem(text = body, url = foundUrl, timestampMillis = tsMillis))
        }

        // Merge consecutive messages within 2 minutes, but cap each chunk at ~1200 chars / 25 lines
        if (rawItems.isEmpty()) return emptyList()
        val merged = mutableListOf<KakaoParsedBatchItem>()
        var acc = rawItems.first()
        var lineCount = 1
        for (i in 1 until rawItems.size) {
            val next = rawItems[i]
            val withinTime = kotlin.math.abs(next.timestampMillis - acc.timestampMillis) <= 120_000L
            val underSize = acc.text.length + next.text.length <= 1200 && lineCount < 25
            if (withinTime && underSize) {
                acc = acc.copy(
                    text = "${acc.text}\n${next.text}",
                    url = acc.url ?: next.url
                )
                lineCount++
            } else {
                merged.add(acc)
                acc = next
                lineCount = 1
            }
        }
        merged.add(acc)
        return merged
    }

    private fun extractTextFromEmlIfNeeded(raw: String): String {
        if (!raw.contains("Content-Transfer-Encoding:", ignoreCase = true) && !raw.contains("MIME-Version:", ignoreCase = true)) {
            return raw
        }
        // Extract base64 or plain text parts from .eml
        val sb = StringBuilder()
        val lines = raw.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.startsWith("Content-Transfer-Encoding:", ignoreCase = true)) {
                val enc = line.substringAfter(":").trim().lowercase()
                while (i < lines.size && lines[i].isNotBlank()) i++
                i++ // skip blank line
                val chunk = StringBuilder()
                while (i < lines.size && !lines[i].startsWith("--")) {
                    chunk.append(lines[i]).append("\n")
                    i++
                }
                val decoded = when (enc) {
                    "base64" -> runCatching {
                        String(android.util.Base64.decode(chunk.toString().replace("\n", "").trim(), android.util.Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrDefault("")
                    else -> chunk.toString()
                }
                if (decoded.isNotBlank()) sb.append(decoded).append("\n")
                continue
            }
            i++
        }
        return sb.toString().ifBlank { raw }
    }

    private fun parseTime(dateYmd: String, amPm: String, hour12: Int, min: Int): Long {
        val hour24 = when {
            amPm == "오후" && hour12 < 12 -> hour12 + 12
            amPm == "오전" && hour12 == 12 -> 0
            else -> hour12
        }
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA)
            fmt.parse("$dateYmd %02d:%02d".format(hour24, min))?.time ?: System.currentTimeMillis()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
    }
}
