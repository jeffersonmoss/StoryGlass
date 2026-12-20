package com.storyglass.narration.voice.cloud

import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

object GeminiNarrationCodec {
    private const val MIME = "audio/L16;rate=24000;channels=1"

    fun encode(chunk: GeneratedNarrationChunk, preset: GeminiVoicePreset): ByteArray = JSONObject()
        .put("model", GeminiNarrationContract.MODEL)
        .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray()
            .put(JSONObject().put("text", preset.instruction))
            .put(JSONObject().put("text", chunk.text)))))
        .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO")))
        .toString().toByteArray()

    fun decode(body: ByteArray): Result<ValidatedCloudAudio> = runCatching {
        require(body.isNotEmpty() && body.size <= GeminiNarrationContract.MAX_AUDIO_BYTES * 2)
        val root = JSONObject(body.toString(Charsets.UTF_8))
        require(root.keysSet() == setOf("candidates", "usageMetadata"))
        val candidates = root.getJSONArray("candidates"); require(candidates.length() == 1)
        val candidate = candidates.getJSONObject(0); require(candidate.getString("finishReason") == "STOP")
        require(candidate.keysSet() == setOf("finishReason", "content"))
        val parts = candidate.getJSONObject("content").getJSONArray("parts"); require(parts.length() == 1)
        val part = parts.getJSONObject(0); require(part.keysSet() == setOf("inlineData"))
        val inline = part.getJSONObject("inlineData"); require(inline.keysSet() == setOf("mimeType", "data"))
        require(inline.getString("mimeType") == MIME)
        val usage = root.getJSONObject("usageMetadata")
        require(usage.keysSet() == setOf("promptTokenCount", "candidatesTokenCount"))
        val input = usage.getLong("promptTokenCount"); val output = usage.getLong("candidatesTokenCount")
        require(input >= 0 && output >= 0)
        ValidatedCloudAudio(Base64.getDecoder().decode(inline.getString("data")), ProviderReportedUsage(input, output))
    }

    private fun JSONObject.keysSet(): Set<String> = keys().asSequence().toSet()
}
