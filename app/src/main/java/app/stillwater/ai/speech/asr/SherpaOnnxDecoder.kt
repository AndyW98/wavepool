package app.stillwater.ai.speech.asr

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.io.IOException

/**
 * sherpa-onnx 2.0.4 (the release AAR, with its own ONNX Runtime) running a streaming Zipformer transducer from
 * [dir]: `encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx` and `tokens.txt`, as the live-speech model
 * set-up writes them ([SHERPA_MODEL_FILES]).
 *
 * Never run in the build container (the JVM tests can't load `libsherpa-onnx-jni.so`): library and model loading,
 * speed, accuracy and memory use need checking on a real device.
 */
class SherpaOnnxDecoder private constructor(
    private val recognizer: OnlineRecognizer,
    private val stream: OnlineStream,
) : StreamingDecoder {

    override fun accept(samples: FloatArray) = stream.acceptWaveform(samples, ASR_SAMPLE_RATE)

    override fun inputFinished() = stream.inputFinished()

    override fun decode() {
        while (recognizer.isReady(stream)) recognizer.decode(stream)
    }

    override fun text(): String = recognizer.getResult(stream).text

    override fun isEndpoint(): Boolean = recognizer.isEndpoint(stream)

    override fun reset() = recognizer.reset(stream)

    override fun close() {
        stream.release()
        recognizer.release()
    }

    companion object {
        /** Loads the library (on first use of its classes) and the model in [dir]; blocking. */
        @Throws(IOException::class)
        fun open(dir: File, threads: Int = minOf(2, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)): SherpaOnnxDecoder {
            val files = SHERPA_MODEL_FILES.map { File(dir, it) }
            files.firstOrNull { !it.isFile }?.let { throw IOException("The live speech model is missing ${it.name}") }
            val (encoder, decoder, joiner, tokens) = files.map { it.path }
            val config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = ASR_SAMPLE_RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(encoder = encoder, decoder = decoder, joiner = joiner),
                    tokens = tokens,
                    numThreads = threads,
                    modelType = "zipformer",
                ),
                endpointConfig = EndpointConfig(),
                enableEndpoint = true,
            )
            val recognizer = try {
                OnlineRecognizer(config = config)
            } catch (e: UnsatisfiedLinkError) {
                throw IOException("Live speech recognition isn't supported on this device", e)
            } catch (e: RuntimeException) {
                throw IOException("Could not load the live speech model", e)
            }
            return SherpaOnnxDecoder(recognizer, recognizer.createStream())
        }
    }
}

/** The files of an installed streaming transducer, in the order encoder, decoder, joiner, tokens. */
val SHERPA_MODEL_FILES = listOf("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")
