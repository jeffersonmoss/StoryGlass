package com.storyglass.narration.audiobook

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.CodingErrorAction

/** Strict streaming manifest codec. It never materializes an untrusted JSON object tree. */
object AudiobookCueManifestCodec {
    fun encode(manifest: AudiobookCueManifest): ByteArray {
        val output = ByteArrayOutputStream()
        JsonWriter(OutputStreamWriter(output, Charsets.UTF_8)).use { writer ->
            writer.beginObject()
            writer.name("schema").value(manifest.schemaVersion)
            writer.name("editionId").value(manifest.editionId)
            writer.name("canonicalSha256").value(manifest.canonicalSha256)
            writer.name("canonicalLength").value(manifest.canonicalLength.toLong())
            writer.name("tracks").beginArray()
            manifest.tracks.forEach { writeTrack(writer, it) }
            writer.endArray()
            writer.name("cues").beginArray()
            if (AudiobookCueContract.hasWordCues(manifest.schemaVersion)) {
                val indexes = manifest.tracks.mapIndexed { index, track -> track.trackId to index }.toMap()
                manifest.cues.forEach { writeV2Cue(writer, it, requireNotNull(indexes[it.trackId])) }
            } else {
                manifest.cues.forEach { writeV1Cue(writer, it) }
            }
            writer.endArray()
            if (AudiobookCueContract.hasWordCues(manifest.schemaVersion) && manifest.timingGaps.isNotEmpty()) {
                val indexes = manifest.tracks.mapIndexed { index, track -> track.trackId to index }.toMap()
                writer.name("timingGaps").beginArray()
                manifest.timingGaps.forEach { gap ->
                    writer.beginArray()
                    writer.value(requireNotNull(indexes[gap.trackId]).toLong())
                    writer.value(gap.startMs)
                    writer.value(gap.endMs)
                    writer.value(gap.canonicalStart.toLong())
                    writer.value(gap.canonicalEndExclusive.toLong())
                    writer.endArray()
                }
                writer.endArray()
            }
            manifest.generationTiming?.let { timing ->
                val indexes = manifest.tracks.mapIndexed { index, track -> track.trackId to index }.toMap()
                writer.name("generationTiming").beginObject()
                writer.name("schema").value(AudiobookCueContract.GENERATION_TIMING_SCHEMA)
                writer.name("sourceSha256").value(timing.sourceSha256)
                writer.name("bindingSha256").value(timing.bindingSha256)
                writer.name("handoffSha256").value(timing.handoffSha256)
                writer.name("sampleRate").value(timing.sampleRate.toLong())
                writer.name("spans").beginArray()
                timing.spans.forEach { span ->
                    writer.beginArray()
                    writer.value(indexes.getValue(span.trackId).toLong())
                    writer.value(span.startFrame)
                    writer.value(span.endFrameExclusive)
                    writer.value(span.canonicalStart.toLong())
                    writer.value(span.canonicalEndExclusive.toLong())
                    writer.endArray()
                }
                writer.endArray().endObject()
            }
            writer.endObject()
        }
        return output.toByteArray().also {
            require(it.size in 1..AudiobookCueContract.MAX_MANIFEST_BYTES)
        }
    }

    fun decode(
        bytes: ByteArray,
        expectedEditionId: String,
        expectedCanonicalSha256: String,
        expectedCanonicalLength: Int
    ): AudiobookCueManifest? = runCatching {
        require(bytes.size in 1..AudiobookCueContract.MAX_MANIFEST_BYTES)
        val header = readHeader(bytes)
        require(header.editionId == expectedEditionId)
        require(header.canonicalSha256 == expectedCanonicalSha256)
        require(header.canonicalLength == expectedCanonicalLength)
        AudiobookCueManifest(
            expectedEditionId, expectedCanonicalSha256, expectedCanonicalLength,
            header.tracks, readCues(bytes, header.schema, header.tracks), header.schema,
            readTimingGaps(bytes, header.schema, header.tracks),
            readGenerationTiming(bytes, header.schema, header.tracks)
        )
    }.getOrNull()

    private fun readHeader(bytes: ByteArray): Header = newReader(bytes).use { reader ->
        val seen = HashSet<String>(ROOT_KEYS.size)
        var schema: String? = null
        var editionId: String? = null
        var canonicalSha256: String? = null
        var canonicalLength: Int? = null
        var tracks: List<AudiobookTrack>? = null
        var timingGapsPresent = false
        var generationTimingPresent = false
        reader.beginObject()
        while (reader.hasNext()) {
            when (val name = uniqueName(reader, ROOT_KEYS, seen)) {
                "schema" -> schema = strictString(reader)
                "editionId" -> editionId = strictString(reader)
                "canonicalSha256" -> canonicalSha256 = strictString(reader)
                "canonicalLength" -> canonicalLength = strictInt(reader)
                "tracks" -> tracks = readTracks(reader)
                "timingGaps" -> { timingGapsPresent = true; reader.skipValue() }
                "generationTiming" -> { generationTimingPresent = true; reader.skipValue() }
                "cues" -> reader.skipValue()
                else -> error("Unexpected root key: $name")
            }
        }
        reader.endObject()
        require(REQUIRED_ROOT_KEYS.all(seen::contains) && reader.peek() == JsonToken.END_DOCUMENT)
        val actualSchema = requireNotNull(schema)
        require(AudiobookCueContract.isSupportedSchema(actualSchema))
        require(AudiobookCueContract.hasWordCues(actualSchema) || !timingGapsPresent)
        require((actualSchema == AudiobookCueContract.SCHEMA_V3) == generationTimingPresent)
        Header(actualSchema, requireNotNull(editionId), requireNotNull(canonicalSha256),
            requireNotNull(canonicalLength), requireNotNull(tracks))
    }

    private fun readTracks(reader: JsonReader): List<AudiobookTrack> {
        val tracks = ArrayList<AudiobookTrack>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(tracks.size < AudiobookCueContract.MAX_TRACKS)
            val seen = HashSet<String>(TRACK_KEYS.size)
            var trackId: String? = null
            var relativePath: String? = null
            var mediaType: String? = null
            var sha256: String? = null
            var byteLength: Long? = null
            var durationMs: Long? = null
            var canonicalStart: Int? = null
            var canonicalEnd: Int? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (val name = uniqueName(reader, TRACK_KEYS, seen)) {
                    "trackId" -> trackId = strictString(reader)
                    "relativePath" -> relativePath = strictString(reader)
                    "mediaType" -> mediaType = strictString(reader)
                    "sha256" -> sha256 = strictString(reader)
                    "byteLength" -> byteLength = strictLong(reader)
                    "durationMs" -> durationMs = strictLong(reader)
                    "canonicalStart" -> canonicalStart = strictInt(reader)
                    "canonicalEndExclusive" -> canonicalEnd = strictInt(reader)
                    else -> error("Unexpected track key: $name")
                }
            }
            reader.endObject()
            require(seen == TRACK_KEYS)
            tracks += AudiobookTrack(
                requireNotNull(trackId), requireNotNull(relativePath), requireNotNull(mediaType),
                requireNotNull(sha256), requireNotNull(byteLength), requireNotNull(durationMs),
                requireNotNull(canonicalStart), requireNotNull(canonicalEnd)
            )
        }
        reader.endArray()
        require(tracks.isNotEmpty())
        return tracks
    }

    private fun readTimingGaps(bytes: ByteArray, schema: String, tracks: List<AudiobookTrack>): List<AudiobookTimingGap> =
        if (!AudiobookCueContract.hasWordCues(schema)) emptyList() else newReader(bytes).use { r ->
            val gaps = ArrayList<AudiobookTimingGap>()
            val seen = HashSet<String>(ROOT_KEYS.size)
            r.beginObject()
            while (r.hasNext()) {
                when (uniqueName(r, ROOT_KEYS, seen)) {
                    "timingGaps" -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            require(gaps.size < AudiobookCueContract.MAX_CUES_V2)
                            r.beginArray()
                            val trackIndex = strictInt(r); val startMs = strictLong(r); val endMs = strictLong(r)
                            val canonicalStart = strictInt(r); val canonicalEnd = strictInt(r)
                            require(!r.hasNext()); r.endArray(); require(trackIndex in tracks.indices)
                            gaps += AudiobookTimingGap(tracks[trackIndex].trackId, startMs, endMs, canonicalStart, canonicalEnd)
                        }
                        r.endArray()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            gaps
        }

    private fun readGenerationTiming(bytes: ByteArray, schema: String,
                                     tracks: List<AudiobookTrack>): AudiobookGenerationTiming? {
        if (schema != AudiobookCueContract.SCHEMA_V3) return null
        return newReader(bytes).use { r ->
            var timing: AudiobookGenerationTiming? = null
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() != "generationTiming") { r.skipValue(); continue }
                val seen = HashSet<String>()
                var version: String? = null
                var source: String? = null
                var binding: String? = null
                var handoff: String? = null
                var rate: Int? = null
                var spans: List<AudiobookGenerationSpan>? = null
                r.beginObject()
                while (r.hasNext()) when (uniqueName(r, GENERATION_KEYS, seen)) {
                    "schema" -> version = strictString(r)
                    "sourceSha256" -> source = strictString(r)
                    "bindingSha256" -> binding = strictString(r)
                    "handoffSha256" -> handoff = strictString(r)
                    "sampleRate" -> rate = strictInt(r)
                    "spans" -> {
                        val values = ArrayList<AudiobookGenerationSpan>()
                        r.beginArray()
                        while (r.hasNext()) {
                            require(values.size < AudiobookCueContract.MAX_GENERATION_SPANS)
                            r.beginArray()
                            val index = strictInt(r)
                            val start = strictLong(r); val end = strictLong(r)
                            val canonicalStart = strictInt(r); val canonicalEnd = strictInt(r)
                            require(!r.hasNext()); r.endArray()
                            require(index in tracks.indices)
                            values += AudiobookGenerationSpan(tracks[index].trackId, start, end,
                                canonicalStart, canonicalEnd)
                        }
                        r.endArray()
                        spans = values
                    }
                }
                r.endObject()
                require(seen == GENERATION_KEYS && version == AudiobookCueContract.GENERATION_TIMING_SCHEMA)
                timing = AudiobookGenerationTiming(requireNotNull(source), requireNotNull(binding),
                    requireNotNull(handoff), requireNotNull(rate), requireNotNull(spans))
            }
            r.endObject()
            requireNotNull(timing)
        }
    }

    private fun readCues(bytes: ByteArray, schema: String, tracks: List<AudiobookTrack>): List<AudiobookCue> =
        newReader(bytes).use { reader ->
            val seen = HashSet<String>(ROOT_KEYS.size)
            var cues: List<AudiobookCue>? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (uniqueName(reader, ROOT_KEYS, seen)) {
                    "cues" -> cues = if (AudiobookCueContract.hasWordCues(schema)) {
                        readV2Cues(reader, tracks)
                    } else {
                        readV1Cues(reader, tracks)
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(REQUIRED_ROOT_KEYS.all(seen::contains) && reader.peek() == JsonToken.END_DOCUMENT)
            requireNotNull(cues)
        }

    private fun readV1Cues(reader: JsonReader, tracks: List<AudiobookTrack>): List<AudiobookCue> {
        val cues = ArrayList<AudiobookCue>()
        val trackIds = tracks.associateBy(AudiobookTrack::trackId)
        val chapterIds = BoundedStringPool()
        val sentenceIds = BoundedStringPool()
        reader.beginArray()
        while (reader.hasNext()) {
            require(cues.size < AudiobookCueContract.MAX_CUES_V1)
            val seen = HashSet<String>(V1_CUE_KEYS.size)
            var trackId: String? = null
            var startMs: Long? = null
            var endMs: Long? = null
            var canonicalStart: Int? = null
            var canonicalEnd: Int? = null
            var chapterId: String? = null
            var sentenceId: String? = null
            var source: String? = null
            var score: Int? = null
            reader.beginObject()
            while (reader.hasNext()) {
                when (val name = uniqueName(reader, V1_CUE_KEYS, seen)) {
                    "trackId" -> trackId = strictString(reader)
                    "startMs" -> startMs = strictLong(reader)
                    "endMs" -> endMs = strictLong(reader)
                    "canonicalStart" -> canonicalStart = strictInt(reader)
                    "canonicalEndExclusive" -> canonicalEnd = strictInt(reader)
                    "chapterId" -> chapterId = chapterIds.intern(strictString(reader))
                    "sentenceId" -> sentenceId = sentenceIds.intern(strictString(reader))
                    "source" -> source = strictString(reader)
                    "confidencePermille" -> score = strictInt(reader)
                    else -> error("Unexpected cue key: $name")
                }
            }
            reader.endObject()
            require(seen == V1_CUE_KEYS)
            val canonicalTrackId = requireNotNull(trackIds[requireNotNull(trackId)]).trackId
            cues += AudiobookCue(
                canonicalTrackId, requireNotNull(startMs), requireNotNull(endMs),
                requireNotNull(canonicalStart), requireNotNull(canonicalEnd),
                requireNotNull(chapterId), requireNotNull(sentenceId), requireNotNull(source), requireNotNull(score)
            )
        }
        reader.endArray()
        require(cues.isNotEmpty())
        return cues
    }

    private fun readV2Cues(reader: JsonReader, tracks: List<AudiobookTrack>): List<AudiobookCue> {
        val cues = ArrayList<AudiobookCue>()
        val chapterIds = BoundedNumericStringPool { "chapter@$it" }
        val sentenceIds = BoundedNumericStringPool { packed ->
            "sentence@${packed ushr 32}:${packed and UINT_MASK}"
        }
        reader.beginArray()
        while (reader.hasNext()) {
            require(cues.size < AudiobookCueContract.MAX_CUES_V2)
            reader.beginArray()
            val trackIndex = strictInt(reader)
            val startMs = strictInt(reader)
            val endMs = strictInt(reader)
            val canonicalStart = strictInt(reader)
            val canonicalEnd = strictInt(reader)
            val chapterStart = strictInt(reader)
            val sentenceStart = strictInt(reader)
            val sentenceEnd = strictInt(reader)
            val score = strictInt(reader)
            require(!reader.hasNext())
            reader.endArray()
            require(trackIndex in tracks.indices)
            val sentenceKey = (sentenceStart.toLong() shl 32) or (sentenceEnd.toLong() and UINT_MASK)
            cues += AudiobookCue(
                tracks[trackIndex].trackId, startMs.toLong(), endMs.toLong(), canonicalStart, canonicalEnd,
                chapterIds.value(chapterStart), sentenceIds.value(sentenceKey),
                AudiobookCueContract.SOURCE_ASR_CTC_WORD, score
            )
        }
        reader.endArray()
        require(cues.isNotEmpty())
        return cues
    }

    private fun writeTrack(writer: JsonWriter, track: AudiobookTrack) {
        writer.beginObject()
        writer.name("trackId").value(track.trackId)
        writer.name("relativePath").value(track.relativePath)
        writer.name("mediaType").value(track.mediaType)
        writer.name("sha256").value(track.sha256)
        writer.name("byteLength").value(track.byteLength)
        writer.name("durationMs").value(track.durationMs)
        writer.name("canonicalStart").value(track.canonicalStart.toLong())
        writer.name("canonicalEndExclusive").value(track.canonicalEndExclusive.toLong())
        writer.endObject()
    }

    private fun writeV1Cue(writer: JsonWriter, cue: AudiobookCue) {
        writer.beginObject()
        writer.name("trackId").value(cue.trackId)
        writer.name("startMs").value(cue.startMs)
        writer.name("endMs").value(cue.endMs)
        writer.name("canonicalStart").value(cue.canonicalStart.toLong())
        writer.name("canonicalEndExclusive").value(cue.canonicalEndExclusive.toLong())
        writer.name("chapterId").value(cue.chapterId)
        writer.name("sentenceId").value(cue.sentenceId)
        writer.name("source").value(cue.source)
        writer.name("confidencePermille").value(cue.confidencePermille.toLong())
        writer.endObject()
    }

    private fun writeV2Cue(writer: JsonWriter, cue: AudiobookCue, trackIndex: Int) {
        require(cue.startMs <= Int.MAX_VALUE && cue.endMs <= Int.MAX_VALUE)
        writer.beginArray()
        writer.value(trackIndex.toLong())
        writer.value(cue.startMs)
        writer.value(cue.endMs)
        writer.value(cue.canonicalStart.toLong())
        writer.value(cue.canonicalEndExclusive.toLong())
        writer.value(cue.chapterStart.toLong())
        writer.value(cue.sentenceStart.toLong())
        writer.value(cue.sentenceEndExclusive.toLong())
        writer.value(requireNotNull(cue.acousticScorePermille).toLong())
        writer.endArray()
    }

    private fun uniqueName(reader: JsonReader, allowed: Set<String>, seen: MutableSet<String>): String {
        val name = reader.nextName()
        require(name in allowed && seen.add(name))
        return name
    }

    private fun strictString(reader: JsonReader): String {
        require(reader.peek() == JsonToken.STRING)
        return reader.nextString()
    }

    private fun strictInt(reader: JsonReader): Int {
        val value = strictLong(reader)
        require(value in Int.MIN_VALUE..Int.MAX_VALUE)
        return value.toInt()
    }

    private fun strictLong(reader: JsonReader): Long {
        require(reader.peek() == JsonToken.NUMBER)
        val value = reader.nextString()
        require(INTEGER.matches(value))
        return value.toLong()
    }

    private fun newReader(bytes: ByteArray): JsonReader {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return JsonReader(InputStreamReader(ByteArrayInputStream(bytes), decoder)).apply { isLenient = false }
    }

    private data class Header(
        val schema: String,
        val editionId: String,
        val canonicalSha256: String,
        val canonicalLength: Int,
        val tracks: List<AudiobookTrack>
    )

    private class BoundedStringPool : LinkedHashMap<String, String>(STRING_POOL_LIMIT, 0.75f, true) {
        fun intern(value: String): String = get(value) ?: value.also { put(it, it) }
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > STRING_POOL_LIMIT
    }

    private class BoundedNumericStringPool(private val create: (Long) -> String) :
        LinkedHashMap<Long, String>(STRING_POOL_LIMIT, 0.75f, true) {
        fun value(key: Int): String = value(key.toLong())
        fun value(key: Long): String = get(key) ?: create(key).also { put(key, it) }
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, String>?): Boolean =
            size > STRING_POOL_LIMIT
    }

    private val ROOT_KEYS = setOf("schema", "editionId", "canonicalSha256", "canonicalLength", "tracks", "cues", "timingGaps", "generationTiming")
    private val REQUIRED_ROOT_KEYS = ROOT_KEYS - setOf("timingGaps", "generationTiming")
    private val GENERATION_KEYS = setOf("schema", "sourceSha256", "bindingSha256", "handoffSha256", "sampleRate", "spans")
    private val TRACK_KEYS = setOf(
        "trackId", "relativePath", "mediaType", "sha256", "byteLength", "durationMs",
        "canonicalStart", "canonicalEndExclusive"
    )
    private val V1_CUE_KEYS = setOf(
        "trackId", "startMs", "endMs", "canonicalStart", "canonicalEndExclusive",
        "chapterId", "sentenceId", "source", "confidencePermille"
    )
    private val INTEGER = Regex("-?(0|[1-9][0-9]*)")
    private const val STRING_POOL_LIMIT = 8_192
    private const val UINT_MASK = 0xffff_ffffL
}
