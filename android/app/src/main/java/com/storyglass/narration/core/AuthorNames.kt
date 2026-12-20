package com.storyglass.narration.core

import java.text.Normalizer
import java.util.Locale

/** Presentation metadata only: never rewrites source bytes or canonical edition identity. */
data class AuthorName(
    val displayName: String,
    val groupKey: String,
    val firstNameKey: String,
    val lastNameKey: String,
    val explicitSurname: Boolean,
    val missing: Boolean = false
)

object AuthorNames {
    private val whitespace = Regex("[\\s\\p{Z}]+")
    private val suffixes = setOf("jr", "sr", "ii", "iii", "iv", "v")
    private val particles = setOf("de", "del", "della", "di", "da", "dos", "du", "van", "von", "le", "la", "st")
    private val organization = Regex("(?i)(?:&|;|\\band\\b|\\b(?:inc|ltd|llc|company|corporation|press|committee|association)\\b)")
    // The same explicit aliases already organize Book Factory's existing complete-book library.
    private val knownAliases = mapOf("octavia butler" to "Octavia E. Butler", "iain banks" to "Iain M. Banks")
    private fun preferred(value: String) = knownAliases[sortKey(value)] ?: value

    fun sortKey(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    private fun tidy(value: String) = value.trim().replace(whitespace, " ")
    private fun token(value: String) = sortKey(value).trimEnd('.')

    fun parse(raw: String?): AuthorName {
        val text = tidy(raw.orEmpty())
        if (text.isEmpty()) return AuthorName("Unknown author", "missing-author", "", "", false, true)
        val parts = text.split(',')
        if (parts.size == 2 && parts.all { it.isNotBlank() } && !organization.containsMatchIn(text)) {
            val left = tidy(parts[0]); val right = tidy(parts[1])
            val leftWords = left.split(' '); val rightWords = right.split(' ')
            if (leftWords.size > 1 && rightWords.size > 1 && token(leftWords.first()) !in particles &&
                leftWords.last().length > 2 && rightWords.last().length > 2) {
                return natural(text, collective = true) // Ambiguous legacy comma-joined coauthors.
            }
            if (token(right) !in suffixes) {
                val display = preferred("$right $left")
                return AuthorName(display, "author:${sortKey(display)}", sortKey(right), sortKey(left), true)
            }
            return natural("$left $right")
        }
        // Multi-credit and organization commas are ambiguous, so preserve rather than corrupt them.
        return natural(text, organization.containsMatchIn(text) || parts.size > 1)
    }

    private fun natural(value: String, collective: Boolean = false): AuthorName {
        val display = preferred(value)
        val words = display.split(' ')
        var end = words.lastIndex
        if (end > 0 && token(words[end]) in suffixes) end--
        var surname = end
        while (surname > 0 && token(words[surname - 1]) in particles) surname--
        val first = if (collective || surname == 0) display else words.take(surname).joinToString(" ")
        val last = if (collective) display else words.subList(surname, end + 1).joinToString(" ")
        return AuthorName(display, "author:${sortKey(display)}", sortKey(first), sortKey(last), false)
    }
}
