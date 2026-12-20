package com.storyglass.narration.voice.cloud

object CloudAudioValidator {
    fun validate(audio: ValidatedCloudAudio): Result<ValidatedCloudAudio> = runCatching {
        val pcm = audio.pcm
        require(pcm.isNotEmpty() && pcm.size.toLong() <= GeminiNarrationContract.MAX_AUDIO_BYTES && pcm.size % 2 == 0)
        require(!pcm.copyOfRange(0, minOf(4, pcm.size)).contentEquals("RIFF".toByteArray()))
        require(pcm.asList().chunked(2).any { pair -> pair[0].toInt() != 0 || pair[1].toInt() != 0 })
        val frames = pcm.size / 2
        require(frames <= GeminiNarrationContract.SAMPLE_RATE_HZ * GeminiNarrationContract.MAX_DURATION_SECONDS)
        audio
    }
}
