package com.example.kws

import kotlin.math.max
import kotlin.math.min

data class WakeWordMatchResult(
    val matched: Boolean,
    val matchedPhrase: String = "",
    val confidence: Float = 0f,
    val trailingCommand: String? = null
)

/**
 * Normalizes ASR hypotheses and spots the wake phrase "Hey Mona" (plus common phonetic variants)
 * while extracting any trailing voice command spoken in the same utterance.
 */
object WakeWordMatcher {

    private val exactPhrases = listOf(
        "hey mona",
        "hey moana",
        "hey monah",
        "hey mauna",
        "hay mona",
        "a mona",
        "hey morna",
        "hey monica",
        "hey muna",
        "hey nona",
        "he mona",
        "hi mona"
    )

    private val monaPhoneticVariants = setOf(
        "mona", "moana", "monah", "mauna", "morna", "muna", "monna", "monas", "moanas", "monica"
    )

    private val heyPrefixes = setOf(
        "hey", "hay", "he", "hi", "a", "eh", "aye", "hey,"
    )

    fun match(rawTranscript: String): WakeWordMatchResult {
        val cleaned = normalizeText(rawTranscript)
        if (cleaned.isBlank()) return WakeWordMatchResult(matched = false)

        // 1. Direct phrase match (highest confidence)
        for (phrase in exactPhrases) {
            val idx = findPhraseIndex(cleaned, phrase)
            if (idx >= 0) {
                val trailing = cleaned.substring(idx + phrase.length).trim().ifBlank { null }
                val confidence = if (phrase == "hey mona") 1.0f else 0.90f
                return WakeWordMatchResult(
                    matched = true,
                    matchedPhrase = phrase,
                    confidence = confidence,
                    trailingCommand = trailing
                )
            }
        }

        // 2. Token-window phonetic & Levenshtein matching
        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        for (i in 0 until tokens.size - 1) {
            val first = tokens[i]
            val second = tokens[i + 1]
            val pair = "$first $second"

            val firstMatchesHey = first in heyPrefixes || levenshtein(first, "hey") <= 1
            val secondDistance = levenshtein(second, "mona")
            val secondMatchesMona = second in monaPhoneticVariants || secondDistance <= 1

            if (firstMatchesHey && secondMatchesMona) {
                val trailing = tokens.drop(i + 2).joinToString(" ").trim().ifBlank { null }
                val score = 1.0f - (secondDistance * 0.12f)
                return WakeWordMatchResult(
                    matched = true,
                    matchedPhrase = pair,
                    confidence = score.coerceIn(0.75f, 0.95f),
                    trailingCommand = trailing
                )
            }

            // Combined edit distance on the two-word window "hey mona"
            val pairDist = levenshtein(pair, "hey mona")
            if (pairDist <= 2 && pair.length >= 6) {
                val trailing = tokens.drop(i + 2).joinToString(" ").trim().ifBlank { null }
                val score = 1.0f - (pairDist / max(pair.length, 8).toFloat())
                return WakeWordMatchResult(
                    matched = true,
                    matchedPhrase = pair,
                    confidence = score.coerceIn(0.70f, 0.90f),
                    trailingCommand = trailing
                )
            }
        }

        return WakeWordMatchResult(matched = false)
    }

    internal fun normalizeText(raw: String): String {
        return raw.lowercase()
            .replace("'", "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun findPhraseIndex(haystack: String, needle: String): Int {
        var start = 0
        while (start <= haystack.length - needle.length) {
            val idx = haystack.indexOf(needle, start)
            if (idx < 0) return -1
            val leftOk = idx == 0 || haystack[idx - 1] == ' '
            val end = idx + needle.length
            val rightOk = end == haystack.length || haystack[end] == ' '
            if (leftOk && rightOk) return idx
            start = idx + 1
        }
        return -1
    }

    internal fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
