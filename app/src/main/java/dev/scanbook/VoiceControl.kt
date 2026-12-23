package dev.scanbook

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.File

/** Fully offline command listener. Call from the main thread; commands arrive there too. */
class VoiceControl(
    private val context: Context,
    private val onCommand: (VoiceCommand) -> Unit,
    private val onError: (Exception) -> Unit,
) : RecognitionListener {
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var service: SpeechService? = null

    val loaded get() = model != null

    suspend fun load() {
        if (model == null) model = withContext(Dispatchers.IO) { Model(unpackModel().path) }
    }

    /** Needs RECORD_AUDIO and a finished [load]. */
    @SuppressLint("MissingPermission")
    fun start() {
        val m = model ?: return
        if (service != null) return
        try {
            val r = Recognizer(m, SAMPLE_RATE, VoiceGrammar.json).apply { setWords(true) }
            recognizer = r
            service = SpeechService(r, SAMPLE_RATE).also { it.startListening(this) }
        } catch (e: Exception) {
            stop()
            onError(e)
        }
    }

    fun stop() {
        service?.run { stop(); shutdown() }
        service = null
        recognizer?.close()
        recognizer = null
    }

    fun close() {
        stop()
        model?.close()
        model = null
    }

    /** Stops the app from hearing its own spoken replies. */
    fun setMuted(muted: Boolean) {
        service?.setPause(muted)
        if (!muted) service?.reset()
    }

    override fun onPartialResult(hypothesis: String) {
        if (service == null) return
        VoiceGrammar.matchPartial(JSONObject(hypothesis).optString("partial"))?.let(onCommand)
    }

    override fun onResult(hypothesis: String) {
        if (service == null) return
        val json = JSONObject(hypothesis)
        val words = json.optJSONArray("result") ?: return
        val confidence = (0 until words.length()).map(words::getJSONObject)
            .filterNot { VoiceGrammar.isNoise(it.optString("word")) }
            .minOfOrNull { it.optDouble("conf", 0.0) }
        Log.d("ScanBook", "Heard \"${json.optString("text")}\" ($confidence)")
        VoiceGrammar.match(json.optString("text"), confidence ?: 0.0)?.let(onCommand)
    }

    override fun onFinalResult(hypothesis: String) = Unit
    override fun onTimeout() = Unit
    override fun onError(exception: Exception) {
        stop()
        onError.invoke(exception)
    }

    /** Vosk needs real files, so the model is copied out of the APK on first run. */
    private fun unpackModel(): File {
        val dir = File(context.filesDir, MODEL_DIR)
        val done = File(dir, ".complete")
        if (done.exists()) return dir
        dir.deleteRecursively()
        copyAsset("speech-model", dir)
        done.createNewFile()
        return dir
    }

    private fun copyAsset(path: String, target: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            context.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
        } else {
            target.mkdirs()
            children.forEach { copyAsset("$path/$it", File(target, it)) }
        }
    }

    private companion object {
        const val SAMPLE_RATE = 16000f
        const val MODEL_DIR = "vosk-small-en-us-0.15"
    }
}
