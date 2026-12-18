package app.stillwater.ai.speech

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import app.stillwater.ai.AiKeyException
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.useAiKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The owner's ElevenLabs API key (#103), encrypted with [AiKeyStore] (bound to [KEY_ID]) and kept only as
 * ciphertext. It is not a chat connection: ElevenLabs only reads replies aloud. Nothing here logs the key.
 */
internal class ElevenLabsKey(private val prefs: SharedPreferences, private val keys: AiKeyStore) {
    constructor(context: Context, keys: AiKeyStore) :
        this(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE), keys)

    private val _saved = MutableStateFlow(prefs.contains(CIPHER))
    /** True while a key is stored (it may still turn out unreadable after "Reset keys"). */
    val saved: StateFlow<Boolean> = _saved.asStateFlow()

    /** Encrypts and stores [plain] (trimmed); it must be one printable line. */
    fun save(plain: String) {
        val key = plain.trim()
        if (key.isEmpty()) throw AiProviderException("Enter your ElevenLabs API key.")
        if (key.any { it !in '!'..'~' }) throw AiProviderException("Enter the API key on one line.")
        val cipher = useAiKey { keys.encrypt(key, KEY_ID) }
        check(prefs.edit().putString(CIPHER, Base64.encodeToString(cipher, Base64.NO_WRAP)).commit()) { "could not save key" }
        _saved.value = true
    }

    /** Forgets the key ("Remove key", "Reset keys" and "Delete all AI data"). */
    fun clear() {
        prefs.edit().remove(CIPHER).commit()
        _saved.value = false
    }

    /** The plain key for one request; throws when none is saved or it can no longer be read. */
    fun read(): String {
        val stored = prefs.getString(CIPHER, null) ?: throw AiProviderException(NO_KEY)
        val cipher = runCatching { Base64.decode(stored, Base64.NO_WRAP) }.getOrNull() ?: throw unreadable()
        return try {
            useAiKey { keys.decrypt(cipher, KEY_ID) }
        } catch (_: AiKeyException) {
            // The key set was reset: this ciphertext is useless now, so ask for the key again.
            clear()
            throw unreadable()
        }
    }

    private fun unreadable() = AiProviderException("The saved ElevenLabs key can't be read any more. Enter it again in Settings.")

    companion object {
        const val KEY_ID = "speech:elevenlabs"
        const val NO_KEY = "Add your ElevenLabs API key in Settings → AI → Speech."
        private const val PREFS = "ai_elevenlabs"
        private const val CIPHER = "key"
    }
}

/** Characters used and allowed in the current ElevenLabs billing period, shown under the voice. */
internal data class ElevenLabsUsage(val used: Long, val limit: Long, val resetsAtUnix: Long?)

/**
 * ElevenLabs cloud voices (#103): each sentence is posted to `POST /v1/text-to-speech/{voice}` and played while the
 * next one is synthesised. The reply's text goes to ElevenLabs and uses the owner's credits, so it is only ever
 * used when chosen in Settings: never as a fallback, never in an on-device-only sandbox ([onDevice] is false), and
 * only while AI is on ([enabled]).
 */
internal class ElevenLabsTtsProvider(
    baseHttp: OkHttpClient,
    private val key: ElevenLabsKey,
    private val enabled: () -> Boolean,
    private val play: suspend (ByteArray) -> Unit,
    private val baseUrl: HttpUrl = DEFAULT_BASE_URL.toHttpUrl(),
) : TtsProvider {
    override val backend = SpeechBackend.ELEVENLABS
    override val onDevice = false

    private val http = baseHttp.newBuilder().followRedirects(false).followSslRedirects(false).build()

    override fun selectedVoice(settings: SpeechSettings) = settings.elevenLabsVoice

    override fun withVoice(settings: SpeechSettings, voice: String?) = settings.copy(elevenLabsVoice = voice)

    /** The account's voices (premade, cloned and saved ones), by name. */
    override suspend fun voices(settings: SpeechSettings, connection: AiConnectionEntity?): List<TtsVoice> {
        val voices = mutableListOf<TtsVoice>()
        var token: String? = null
        repeat(MAX_VOICE_PAGES) {
            val url = baseUrl.newBuilder().addPathSegments("v2/voices").addQueryParameter("page_size", "100")
                .apply { token?.let { addQueryParameter("next_page_token", it) } }.build()
            val json = getJson(url)
            (json["voices"] as? JsonArray).orEmpty().forEach { element ->
                val voice = element as? JsonObject ?: return@forEach
                val id = voice.string("voice_id") ?: return@forEach
                voices += TtsVoice(id, voice.string("name") ?: id, offline = false)
            }
            token = json.string("next_page_token")
            val more = (json["has_more"] as? JsonPrimitive)?.booleanOrNull ?: false
            if (!more || token == null) return voices.distinctBy { it.id }.sortedBy { it.label.lowercase() }
        }
        return voices.distinctBy { it.id }.sortedBy { it.label.lowercase() }
    }

    /** This billing period's character use, for cost visibility. Needs a key allowed to read the user. */
    suspend fun usage(): ElevenLabsUsage {
        val json = getJson(baseUrl.newBuilder().addPathSegments("v1/user/subscription").build())
        val used = json.long("character_count")
        val limit = json.long("character_limit")
        if (used == null || limit == null) throw AiProviderException("ElevenLabs returned an invalid reply.")
        return ElevenLabsUsage(used, limit, json.long("next_character_count_reset_unix"))
    }

    override suspend fun speak(
        chunks: Flow<String>, settings: SpeechSettings, connection: AiConnectionEntity?, onPlaying: () -> Unit,
    ) {
        val voice = settings.elevenLabsVoice?.trim().orEmpty()
        if (voice.isEmpty()) throw AiProviderException("Choose an ElevenLabs voice in Settings → AI → Speech.")
        val model = settings.elevenLabsModel.trim().ifEmpty { DEFAULT_ELEVENLABS_MODEL }
        val speed = elevenLabsSpeed(settings.speechRate)
        checkReady()
        speakPipelined(chunks, synthesize = { synthesize(voice, model, speed, it) }, play = play, onPlaying = onPlaying)
    }

    internal suspend fun synthesize(voice: String, model: String, speed: Float, text: String): ByteArray {
        val url = baseUrl.newBuilder().addPathSegments("v1/text-to-speech").addPathSegment(voice)
            .addQueryParameter("output_format", OUTPUT_FORMAT).build()
        val body = buildJsonObject {
            put("text", text)
            put("model_id", model)
            if (speed != 1f) putJsonObject("voice_settings") { put("speed", speed) }
        }.toString().toRequestBody("application/json".toMediaType())
        return call(url) { post(body).header("Accept", "audio/mpeg") }
    }

    private fun checkReady() {
        if (!enabled()) throw AiProviderException("AI is off.")
    }

    private suspend fun getJson(url: HttpUrl): JsonObject {
        val bytes = call(url) { get().header("Accept", "application/json") }
        return runCatching { Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            ?: throw AiProviderException("ElevenLabs returned an invalid reply.")
    }

    private suspend fun call(url: HttpUrl, configure: Request.Builder.() -> Request.Builder): ByteArray {
        checkReady()
        val request = withContext(Dispatchers.IO) {
            Request.Builder().url(url).header("xi-api-key", key.read()).configure().build()
        }
        return suspendCancellableCoroutine { result ->
            val call = http.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    result.resumeWithException(AiProviderException("Couldn't reach ElevenLabs."))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bytes = response.use {
                            if (!it.isSuccessful) throw AiProviderException(elevenLabsError(it.code, it.peekBody(64L * 1024).string()))
                            val source = it.body.source()
                            if (source.request(MAX_REPLY_BYTES + 1)) throw AiProviderException("The ElevenLabs reply was too large.")
                            source.readByteArray()
                        }
                        result.resume(bytes)
                    } catch (e: IOException) {
                        result.resumeWithException(if (e is AiProviderException) e else AiProviderException("Couldn't read the ElevenLabs reply."))
                    }
                }
            })
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.elevenlabs.io/"
        /** MP3 at 44.1 kHz, 128 kbps: ElevenLabs' default and available on every plan. */
        const val OUTPUT_FORMAT = "mp3_44100_128"
        private const val MAX_VOICE_PAGES = 5
        private const val MAX_REPLY_BYTES = 16L * 1024 * 1024
    }
}

/** ElevenLabs' low-latency model, at a lower price per character than its multilingual model. */
const val DEFAULT_ELEVENLABS_MODEL = "eleven_flash_v2_5"

/** ElevenLabs accepts speeds from 0.7 to 1.2, so the shared speaking speed is kept within that. */
internal fun elevenLabsSpeed(rate: Float): Float = clampSpeechRate(rate).coerceIn(0.7f, 1.2f)

/** A short message for an ElevenLabs error reply. The body is read for its `detail.status` only, never shown. */
internal fun elevenLabsError(code: Int, body: String): String {
    val status = runCatching {
        val detail = (Json.parseToJsonElement(body) as? JsonObject)?.get("detail") as? JsonObject
        (detail?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.content
    }.getOrNull()
    return when {
        status == "quota_exceeded" -> "Your ElevenLabs credits have run out for this billing period."
        status == "invalid_api_key" || code == 401 -> "ElevenLabs didn't accept the API key. Check it in Settings."
        code == 403 -> "This ElevenLabs key isn't allowed to do that. Check its permissions on elevenlabs.io."
        code == 404 -> "ElevenLabs couldn't find that voice. Choose another in Settings."
        code == 422 || code == 400 -> "ElevenLabs couldn't use the voice or model. Check them in Settings."
        code == 429 -> "ElevenLabs is rate limiting requests. Try again in a moment."
        else -> "ElevenLabs returned an error ($code)."
    }
}

private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.long(name: String) = (this[name] as? JsonPrimitive)?.longOrNull
