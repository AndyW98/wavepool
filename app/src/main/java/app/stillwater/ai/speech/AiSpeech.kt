package app.stillwater.ai.speech

import android.content.Context
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.sandbox.OnDeviceOnly
import app.stillwater.ai.useAiKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.text.BreakIterator
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Audio uses the selected connection's endpoint and encrypted credentials, Android's speech services, or
 * ([SpeechBackend.ON_DEVICE]) Whisper for recognition and the chosen voice model for speech output. Speech output goes through
 * a [TtsProvider] chosen by [SpeechSettings.output].
 */
class AiSpeech internal constructor(
    private val context: Context,
    baseHttp: OkHttpClient,
    private val keys: AiKeyStore,
    private val onDevice: OnDeviceSpeech? = null,
    private val readOnDevice: OnDeviceReadAloud? = null,
    /** Microphone and playback levels for the waveform. On this device, the voice player reports into it too. */
    val levels: SpeechLevels = SpeechLevels(),
    /** More text-to-speech providers (a cloud voice service, or fakes in tests). */
    extraTts: List<TtsProvider> = emptyList(),
) {
    private val http = baseHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()

    /** The text-to-speech providers replies can be read aloud through, independent of the chat model (#73). */
    internal val tts = TtsProviders(
        listOfNotNull(
            AndroidTtsProvider(context, levels),
            ServerTtsProvider(
                synthesize = { connection, model, voice, speed, text -> synthesize(connection, model, voice, text, speed) },
                play = { audio ->
                    val onLevel: ((Float) -> Unit)? = if (context.hasMicrophonePermission()) levels::output else null
                    playSpeech(audio, onLevel)
                },
            ),
            readOnDevice?.let(::OnDeviceTtsProvider),
        ) + extraTts,
    )

    private val finishSignal = AtomicReference<(() -> Unit)?>(null)

    /** Push to talk: ends the [listen] in progress now (its words are still recognised). */
    fun finishListening() {
        finishSignal.get()?.invoke()
    }

    @android.annotation.SuppressLint("MissingPermission")
    suspend fun listen(
        settings: SpeechSettings,
        connection: AiConnectionEntity?,
        /** #24: the chat's sandbox allows only on-device models, so only Whisper on this device may listen. */
        onDeviceOnly: Boolean = false,
        onTranscribing: () -> Unit = {},
    ): String {
        OnDeviceOnly.speechRefusal(onDeviceOnly, settings.input, listening = true)?.let { throw AiProviderException(it) }
        if (settings.input != SpeechBackend.OFF && !context.hasMicrophonePermission()) {
            throw AiProviderException("Allow microphone access to use speech input.")
        }
        val finish = AtomicBoolean(false)
        val signal: () -> Unit = { finish.set(true) }
        finishSignal.set(signal)
        try {
            return listenWith(settings, connection, finish, onTranscribing)
        } finally {
            finishSignal.set(null)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun listenWith(
        settings: SpeechSettings,
        connection: AiConnectionEntity?,
        finish: AtomicBoolean,
        onTranscribing: () -> Unit,
    ): String {
        return when (settings.input) {
            SpeechBackend.OFF -> ""
            SpeechBackend.ANDROID -> recognizeAndroidSpeech(
                context, onStarted = { stop -> finishSignal.set { finish.set(true); stop() } }, onLevel = levels::input,
            )
            SpeechBackend.SERVER -> {
                val target = connection?.takeIf { it.providerType == AiProviderType.OPENAI_COMPATIBLE }
                    ?: throw AiProviderException("Choose an OpenAI-compatible connection for audio in Settings.")
                val model = settings.transcriptionModel.trim()
                if (model.isBlank()) throw AiProviderException("Enter a transcription model in Settings.")
                val audio = recordSpeech(finish, levels::input) ?: return ""
                onTranscribing()
                transcribe(target, model, audio)
            }
            SpeechBackend.ON_DEVICE -> {
                val speech = onDevice ?: throw AiProviderException("Speech to text on this device isn't available.")
                val audio = recordSpeech(finish, levels::input) ?: return ""
                onTranscribing()
                speech.transcribeWav(audio)
            }
            SpeechBackend.ELEVENLABS -> throw AiProviderException("ElevenLabs only reads replies aloud. Choose another speech to text option in Settings.")
        }
    }

    /** Reads a whole [text] aloud (Markdown is not spoken), one synthesis ahead of playback. */
    suspend fun speak(
        text: String, settings: SpeechSettings, connection: AiConnectionEntity?, onDeviceOnly: Boolean = false,
        onPlaying: () -> Unit = {},
    ) = speakStream(flowOf(text), settings, connection, onDeviceOnly, onPlaying)

    /**
     * Reads a reply aloud while it streams: [text] emits the whole reply so far and completes when it is done.
     * Each sentence is spoken as soon as it is complete, with the next one synthesised while it plays. Returns
     * once everything has been heard; cancelling stops playback and pending synthesis immediately.
     */
    suspend fun speakStream(
        text: Flow<String>,
        settings: SpeechSettings,
        connection: AiConnectionEntity?,
        /** #24: the chat's sandbox allows only on-device models, so only the voices on this device may speak. */
        onDeviceOnly: Boolean = false,
        onPlaying: () -> Unit = {},
    ) {
        OnDeviceOnly.speechRefusal(onDeviceOnly, settings.output, listening = false)?.let { throw AiProviderException(it) }
        if (settings.output == SpeechBackend.OFF) return text.collect {}
        val provider = tts[settings.output] ?: throw AiProviderException("Reading aloud with ${settings.output.label} isn't available.")
        // Fail closed for any provider that can't promise on-device speech, including ones added later.
        if (onDeviceOnly && !provider.onDevice) throw AiProviderException(OnDeviceOnly.SPEECH_OUT_REFUSED)
        provider.speak(text.speakableChunks().flowOn(Dispatchers.Default), settings, connection, onPlaying)
    }

    /** The voices Settings offers for [backend]; empty for a provider whose voice is typed in. */
    internal suspend fun voices(backend: SpeechBackend, settings: SpeechSettings, connection: AiConnectionEntity?): List<TtsVoice> =
        tts[backend]?.voices(settings, connection).orEmpty()

    internal suspend fun transcribe(connection: AiConnectionEntity, model: String, wav: ByteArray): String {
        if (model.isBlank()) throw AiProviderException("Enter a transcription model in Settings.")
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        val response = post(connection, "audio/transcriptions", body)
        val json = runCatching { Json.parseToJsonElement(response.decodeToString()) as? JsonObject }.getOrNull()
        return (json?.get("text") as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw AiProviderException("The audio server returned an invalid transcription.")
    }

    internal suspend fun synthesize(
        connection: AiConnectionEntity, model: String, voice: String, text: String, speed: Float = 1f,
    ): ByteArray {
        if (model.isBlank() || voice.isBlank()) throw AiProviderException("Enter a speech model and voice in Settings.")
        val body = buildJsonObject {
            put("model", model)
            put("input", text)
            put("voice", voice)
            // Only sent when changed: not every OpenAI-compatible server accepts it.
            if (speed != 1f) put("speed", speed)
        }.toString().toRequestBody("application/json".toMediaType())
        return post(connection, "audio/speech", body)
    }

    private suspend fun post(connection: AiConnectionEntity, endpoint: String, body: RequestBody): ByteArray {
        val request = withContext(Dispatchers.IO) {
            Request.Builder().url("${connection.baseUrl.trimEnd('/')}/$endpoint").post(body).apply {
                connection.encryptedKey?.let { cipher ->
                    val key = useAiKey { keys.decrypt(cipher, connection.id) }
                    header("Authorization", "Bearer $key")
                }
            }.build()
        }
        return suspendCancellableCoroutine { result ->
            val call = http.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(AiProviderException("Couldn't reach the audio server."))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bytes = response.use {
                            if (!it.isSuccessful) throw AiProviderException("The audio server returned an error (${it.code}).")
                            val source = it.body.source()
                            if (source.request(16L * 1024 * 1024 + 1)) throw AiProviderException("The audio reply was too large.")
                            source.readByteArray()
                        }
                        result.resume(bytes)
                    } catch (e: IOException) {
                        result.resumeWithException(if (e is AiProviderException) e else AiProviderException("Couldn't read the audio reply."))
                    }
                }
            })
        }
    }
}

internal fun speechChunks(text: String, sentenceLimit: Int? = null): List<String> {
    if (sentenceLimit != null) {
        val boundaries = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
        return buildList {
            var start = boundaries.first()
            var end = boundaries.next()
            while (end != BreakIterator.DONE) {
                addAll(splitSpeech(text.substring(start, end), sentenceLimit))
                start = end
                end = boundaries.next()
            }
        }
    }
    return splitSpeech(text, 2_000)
}

private fun splitSpeech(text: String, maxLength: Int): List<String> {
    val pending = text.trim()
    return buildList {
        var start = 0
        while (start < pending.length) {
            val limit = (start + maxLength).coerceAtMost(pending.length)
            val end = if (limit == pending.length) limit else {
                val separator = pending.lastIndexOf(' ', limit)
                if (separator > start) separator else pending.offsetByCodePoints(limit, if (pending[limit].isLowSurrogate()) -1 else 0)
            }
            add(pending.substring(start, end).trim())
            start = end
            while (start < pending.length && pending[start].isWhitespace()) start++
        }
    }
}
