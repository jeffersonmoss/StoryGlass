package com.storyglass.narration.reader

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** Display only: every replacement keeps its original UTF-16 extent. Never feed this to TTS or persistence. */
object ReaderTimeUnits {
    private const val PADDING = '\u2060'
    private val numbers = mapOf("zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
        "eleven" to 11, "twelve" to 12, "thirteen" to 13, "fourteen" to 14, "fifteen" to 15,
        "sixteen" to 16, "seventeen" to 17, "eighteen" to 18, "nineteen" to 19, "twenty" to 20,
        "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60, "seventy" to 70,
        "eighty" to 80, "ninety" to 90)
    private val extraWords = listOf("a", "an", "and", "of", "half", "third", "quarter", "tenth",
        "hundred", "thousand", "million", "few", "several", "couple", "hundreds", "tens", "more", "to")
    private val word = (numbers.keys + extraWords).joinToString("|")
    private val pattern = Regex("(?i)(?<![\\p{L}\\p{N}])(?:(\\d[\\d,]*(?:\\.\\d+)?|(?:$word)(?:[ -]+(?:$word))*)[ ]+)?((?:kilo|mega|giga|tera|peta)sec(?:ond)?s?|seconds)(?![\\p{L}\\p{N}-])")
    private val factors = mapOf("kilo" to BigDecimal("1000"), "mega" to BigDecimal("1000000"),
        "giga" to BigDecimal("1000000000"), "tera" to BigDecimal("1000000000000"), "peta" to BigDecimal("1000000000000000"))

    fun display(original: String): String =
        if (!original.contains("sec", ignoreCase = true)) original else convert(original)

    private fun convert(original: String): String = pattern.replace(original) { match ->
        val before = original.substring((match.range.first - 32).coerceAtLeast(0), match.range.first)
        val afterStart = match.range.last + 1
        val after = original.substring(afterStart, (afterStart + 32).coerceAtMost(original.length))
        // Light-seconds are distances, and per-second constructions are rates, not elapsed durations.
        if (Regex("(?i)(?:light[ -]|per[ -]|/)[ ]*$").containsMatchIn(before) ||
            Regex("(?i)^\\s*(?:per\\s+second\\b|/\\s*s\\b)").containsMatchIn(after)) return@replace match.value
        val unit = match.groupValues[2].lowercase(Locale.ROOT)
        val factor = factors.entries.firstOrNull { unit.startsWith(it.key) }?.value ?: BigDecimal.ONE
        val expression = match.groupValues[1].lowercase(Locale.ROOT)
        val seconds = quantity(expression)?.multiply(factor)
        if (factor == BigDecimal.ONE && (seconds == null || seconds <= BigDecimal("90"))) return@replace match.value
        val replacement = when {
            " to " in expression -> {
                val ends = expression.split(" to ", limit = 2).map { quantity(it)?.multiply(factor) }
                if (ends.any { it == null }) null else range(requireNotNull(ends[0]), requireNotNull(ends[1]))
            }
            seconds != null -> formatted(seconds) + if (expression.endsWith(" more")) " more" else ""
            else -> vague(expression, factor)
        } ?: return@replace match.value
        fit(replacement, match.value.length) ?: match.value
    }

    private fun quantity(input: String): BigDecimal? {
        val text = input.removeSuffix(" more").trim()
        text.replace(",", "").toBigDecimalOrNull()?.let { return it }
        if (text.isEmpty()) return BigDecimal.ONE
        val normalized = text.replace('-', ' ').replace("a couple of", "two").replace("couple of", "two")
        val fraction = mapOf("half" to BigDecimal("0.5"), "third" to BigDecimal.ONE.divide(BigDecimal(3), 12, RoundingMode.HALF_UP),
            "quarter" to BigDecimal("0.25"), "tenth" to BigDecimal("0.1"))
        fraction.forEach { (name, value) ->
            if (normalized in setOf(name, "a $name", "$name a", "$name of a", "a $name of a")) return value
            if (normalized.endsWith(" and a $name"))
                return quantity(normalized.removeSuffix(" and a $name"))?.add(value)
        }
        val tokens = normalized.split(' ').filter { it.isNotBlank() && it != "and" }
        var total = 0L
        var group = 0L
        for (token in tokens) when {
            token in numbers -> group += numbers.getValue(token)
            token == "a" || token == "an" -> group += 1
            token == "hundred" -> group = maxOf(1, group) * 100
            token == "thousand" || token == "million" -> {
                total += maxOf(1, group) * if (token == "thousand") 1000 else 1000000
                group = 0
            }
            else -> return null
        }
        return BigDecimal(total + group)
    }

    private fun conventional(seconds: BigDecimal): Pair<BigDecimal, String> = when {
        seconds < BigDecimal("3600") -> BigDecimal("60") to "min"
        seconds < BigDecimal("86400") -> BigDecimal("3600") to "hr"
        seconds < BigDecimal("31557600") -> BigDecimal("86400") to "days"
        else -> BigDecimal("31557600") to "years"
    }

    private fun decimal(value: BigDecimal): String = value.setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    private fun formatted(seconds: BigDecimal): String {
        val (divisor, unit) = conventional(seconds)
        var exact = seconds.divide(divisor, 12, RoundingMode.HALF_UP)
        var magnitude = ""
        if (unit == "years" && exact >= BigDecimal("1000000")) {
            exact = exact.divide(BigDecimal("1000000"), 12, RoundingMode.HALF_UP)
            magnitude = "M"
        } else if (unit == "years" && exact >= BigDecimal("1000")) {
            exact = exact.divide(BigDecimal("1000"), 12, RoundingMode.HALF_UP)
            magnitude = "k"
        }
        val rounded = exact.setScale(1, RoundingMode.HALF_UP)
        return (if (rounded.compareTo(exact) != 0) "~" else "") + decimal(exact) + magnitude + " " + unit
    }

    private fun range(first: BigDecimal, last: BigDecimal): String {
        val (divisor, unit) = conventional(last)
        return "~${decimal(first.divide(divisor, 12, RoundingMode.HALF_UP))}–${decimal(last.divide(divisor, 12, RoundingMode.HALF_UP))} $unit"
    }

    private fun vague(expression: String, factor: BigDecimal): String? {
        if (expression in setOf("a few", "few", "several")) return when (factor) {
            BigDecimal("1000") -> "tens of minutes"
            BigDecimal("1000000") -> "weeks"
            BigDecimal("1000000000") -> "many decades"
            BigDecimal("1000000000000") -> "many millennia"
            else -> "many millions of years"
        }
        if (expression in setOf("a couple of", "couple of")) return formatted(factor.multiply(BigDecimal(2)))
        if (expression == "hundreds of") return range(factor.multiply(BigDecimal(100)), factor.multiply(BigDecimal(900)))
        if (expression == "several tens of") return "millions of years".takeIf { factor == BigDecimal("1000000000000") }
        return null
    }

    private fun fit(value: String, length: Int): String? {
        val compact = value.replace(" years", "yr").replace(" days", "d").replace(" min", "min").replace(" hr", "hr")
        val coarser = Regex("^~(\\d+\\.\\d+)").find(compact)?.let { match ->
            compact.replaceRange(match.groups[1]!!.range, match.groupValues[1].toBigDecimal().setScale(0, RoundingMode.HALF_UP).toPlainString())
        }
        val variants = listOfNotNull(value, value.replace(" years", " yr").replace(" days", " d"), compact,
            value.replace("minutes", "min"), coarser)
        return variants.firstOrNull { it.length <= length }?.let { it + PADDING.toString().repeat(length - it.length) }
    }
}
