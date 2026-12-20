package com.storyglass.narration.importer

import java.text.Normalizer

internal data class ImportedParagraph(
    val text: String,
    val chapterLabel: String? = null
)

/** Shared deterministic boundary used by every non-EPUB format adapter. */
internal object CanonicalEditionBuilder {
    fun build(
        staged: StagedBook,
        title: String?,
        extractionProfile: String,
        input: List<ImportedParagraph>,
        author: String? = null
    ): ParsedEdition {
        val paragraphs = input.mapNotNull { paragraph ->
            normalize(paragraph.text).takeIf(String::isNotBlank)?.let {
                ImportedParagraph(it, paragraph.chapterLabel?.let(::normalize)?.takeIf(String::isNotBlank))
            }
        }
        if (paragraphs.isEmpty()) throw ImportFailure.Unsupported("No readable book text was found.")

        val canonicalText = paragraphs.joinToString("\n\n", transform = ImportedParagraph::text)
        if (canonicalText.length > MAX_CANONICAL_UTF16) throw ImportFailure.TooLarge()

        val chapters = mutableListOf<EditionChapter>()
        var cursor = 0
        paragraphs.forEachIndexed { index, paragraph ->
            if (index > 0) cursor += 2
            paragraph.chapterLabel?.take(200)?.let { label ->
                if (chapters.lastOrNull()?.canonicalStart != cursor) chapters += EditionChapter(cursor, label)
            }
            cursor += paragraph.text.length
        }

        val sourceHash = Digests.sha256(staged.file)
        val canonicalHash = Digests.sha256(canonicalText.toByteArray(Charsets.UTF_8))
        val identityMaterial = listOf(
            sourceHash,
            canonicalHash,
            extractionProfile,
            canonicalText.length.toString(),
            paragraphs.size.toString()
        ).joinToString("\n")
        val identity = EditionIdentity(
            editionId = Digests.sha256(identityMaterial.toByteArray(Charsets.UTF_8)),
            sourceSha256 = sourceHash,
            canonicalSha256 = canonicalHash,
            extractionProfile = extractionProfile,
            canonicalLength = canonicalText.length,
            paragraphCount = paragraphs.size
        )
        return ParsedEdition(
            identity = identity,
            title = normalize(title.orEmpty()).take(200).ifBlank { fallbackTitle(staged.sourceName) },
            author = normalizeMetadata(author),
            canonicalText = canonicalText,
            chapterIndex = ChapterIndex(chapters),
            pageIndex = EstimatedPageIndex.from(canonicalText),
            staged = staged
        )
    }

    fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)
        .replace('\u00a0', ' ')
        .replace(WHITESPACE, " ")
        .trim()

    /** Normalize/bound metadata without inventing an author from filenames. */
    fun normalizeMetadata(value: String?): String? = value?.let(::normalize)
        ?.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
        ?.take(200)
        ?.takeIf(String::isNotBlank)

    fun fallbackTitle(sourceName: String): String {
        val name = sourceName.substringAfterLast('/').ifBlank { "Imported book" }
        val withoutSuffix = when {
            name.endsWith(".fb2.zip", ignoreCase = true) -> name.dropLast(8)
            else -> name.substringBeforeLast('.', name)
        }
        return normalize(withoutSuffix).take(200).ifBlank { "Imported book" }
    }

    private const val MAX_CANONICAL_UTF16 = 8_000_000
    private val WHITESPACE = Regex("[\\p{Z}\\s]+")
}
