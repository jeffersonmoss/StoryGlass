package com.storyglass.narration.chat

enum class SpoilerMode { OFF, ON }

// ProviderAssociatedFakeTransport was retired; production chat now uses DisabledChatTransport.

data class EditionBoundary(val canonicalOffset: Int, val revealSequence: Int)

class BoundaryMapper(boundaries: List<EditionBoundary>) {
    private val ordered = boundaries.sortedBy { it.canonicalOffset }.also {
        require(it.isNotEmpty())
        require(it.zipWithNext().all { (a, b) -> a.canonicalOffset < b.canonicalOffset })
        require(it.zipWithNext().all { (a, b) -> a.revealSequence <= b.revealSequence })
    }

    fun revealSequenceAt(canonicalOffset: Int): Int = ordered
        .lastOrNull { canonicalOffset >= it.canonicalOffset }
        ?.revealSequence ?: 0
}

interface SpoilerRoutingContext {
    val boundaryMapper: BoundaryMapper
    val facts: List<SpoilerFact>
}

object SyntheticEdition : SpoilerRoutingContext {
    override val boundaryMapper = BoundaryMapper(listOf(
        EditionBoundary(canonicalOffset = 0, revealSequence = 1),
        EditionBoundary(canonicalOffset = 72, revealSequence = 2),
        EditionBoundary(canonicalOffset = 160, revealSequence = 3)
    ))
    override val facts = listOf(
        SpoilerFact(1, "A cobalt marker is visible in the synthetic foyer."),
        SpoilerFact(2, "A paper kite appears in the synthetic courtyard."),
        SpoilerFact(3, "A brass dial turns in the synthetic observatory.")
    )
}

class SpoilerFact internal constructor(val revealSequence: Int, val safeText: String)
typealias SyntheticFact = SpoilerFact
class NormalizedPrompt internal constructor(val text: String)
class NormalizedAnswer internal constructor(val text: String)
data class NormalizedExchange(val prompt: NormalizedPrompt, val answer: NormalizedAnswer)

class SpoilerSafeRequest private constructor(
    val prompt: NormalizedPrompt,
    val history: List<NormalizedExchange>,
    val safeFacts: List<SpoilerFact>,
    val spoilers: SpoilerMode
) {
    companion object {
        internal fun fromGate(
            prompt: NormalizedPrompt,
            history: List<NormalizedExchange>,
            safeFacts: List<SpoilerFact>,
            spoilers: SpoilerMode
        ) = SpoilerSafeRequest(prompt, history, safeFacts, spoilers)
    }
}

object TextNormalizer {
    private val control = Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]")
    private val hiddenSection = Regex("(?im)^\\s*(evidence|supporting facts?|revelation sequence|diagnostics?|raw metadata)\\s*:.*$")
    private val hiddenLine = Regex("(?im)^\\s*(entry[ _-]?id|flags?|confidence|model[ _-]?id|usage|cost)\\s*[:=].*$")
    private val answerLabel = Regex("(?im)^\\s*(direct answer|answer)\\s*:\\s*")

    fun prompt(value: String): NormalizedPrompt {
        val text = collapse(value).take(1_000).trim()
        require(text.isNotEmpty()) { "Question is empty" }
        return NormalizedPrompt(text)
    }

    fun answer(bufferedFakeOutput: String): NormalizedAnswer {
        val beforeHiddenBlock = bufferedFakeOutput.split(Regex("(?im)^\\s*(evidence|supporting facts?|revelation sequence|diagnostics?|raw metadata)\\s*:\\s*$"), limit = 2)[0]
        val text = collapse(beforeHiddenBlock.replace(hiddenSection, "").replace(hiddenLine, "").replace(answerLabel, ""))
            .take(MAX_ANSWER_UTF16).trim()
        require(text.isNotBlank()) { "Answer is empty" }
        return NormalizedAnswer(text)
    }

    private fun collapse(value: String): String = value.replace(control, "").replace(Regex("\\s+"), " ").trim()

    const val MAX_ANSWER_UTF16 = 16_000
}

class SpoilerGate(private val facts: List<SpoilerFact>) {
    fun build(
        prompt: NormalizedPrompt,
        history: List<NormalizedExchange>,
        spoilers: SpoilerMode,
        boundarySequence: Int
    ): SpoilerSafeRequest {
        val filtered = if (spoilers == SpoilerMode.ON) facts else facts.filter { it.revealSequence <= boundarySequence }
        return SpoilerSafeRequest.fromGate(prompt, history.takeLast(MAX_EXCHANGES), filtered, spoilers)
    }

    companion object { const val MAX_EXCHANGES = 6 }
}

object AnswerPreview {
    const val MAX_CODE_POINTS = 240

    fun from(answer: NormalizedAnswer): String {
        val normalized = answer.text.replace(Regex("\\s+"), " ").trim()
        if (normalized.codePointCount(0, normalized.length) <= MAX_CODE_POINTS) return normalized
        val roomForText = MAX_CODE_POINTS - 1
        val end = normalized.offsetByCodePoints(0, roomForText)
        val prefix = normalized.substring(0, end)
        val wordSafe = prefix.substringBeforeLast(' ', prefix).trimEnd()
        return (wordSafe.ifBlank { prefix } + "…").let {
            if (it.codePointCount(0, it.length) <= MAX_CODE_POINTS) it else prefix.dropLast(1) + "…"
        }
    }
}

object RetryChargeWarning {
    const val TEXT = "Retry sends a new provider request and may incur another charge."
}
