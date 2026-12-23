package dev.scanbook

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.camera.core.AspectRatio
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private class Photo(val jpeg: ByteArray, val rotation: Int)

data class DeleteRequest(val uri: Uri, val name: String, val withPages: Boolean)

enum class VoiceStatus { NO_PERMISSION, LOADING, LISTENING, OFF, FAILED }

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val store = PageStore(File(app.filesDir, "pages"))
    private val fileWork = Dispatchers.IO.limitedParallelism(1) // PageStore is single threaded

    var pages by mutableStateOf<List<File>>(emptyList()); private set
    var outline by mutableStateOf(BookOutline.decode(prefs.getString("outline", null))); private set
    var interval by mutableStateOf(prefs.getInt("interval", 3)); private set
    var split by mutableStateOf(prefs.getBoolean("split", true)); private set
    var autoTurn by mutableStateOf(prefs.getBoolean("autoTurn", true)); private set
    var look by mutableStateOf(
        PageLook.entries.find { it.name == prefs.getString("look", null) } ?: PageLook.CLEAN,
    ); private set
    var savingPage by mutableStateOf(0); private set
    var exporting by mutableStateOf(false); private set
    var saved by mutableStateOf<SavedPdf?>(null); private set
    var deleteRequest by mutableStateOf<DeleteRequest?>(null); private set
    var message by mutableStateOf<String?>(null)
    var voiceStatus by mutableStateOf(VoiceStatus.LOADING); private set

    val imageCapture: ImageCapture = ImageCapture.Builder()
        .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
        .setResolutionSelector(FOUR_BY_THREE)
        .build()

    private val detector = PageTurnDetector()
    private val analysisThread = Executors.newSingleThreadExecutor()

    /** Small frames for page-turn detection. */
    val imageAnalysis: ImageAnalysis = ImageAnalysis.Builder().setResolutionSelector(FOUR_BY_THREE).build()
        .apply { setAnalyzer(analysisThread, ::analyse) }

    /** False if this camera can't run analysis beside the preview and photos; timing is used instead. */
    var canDetectTurns by mutableStateOf(true)

    val loop = ScanLoop(
        viewModelScope, { interval }, { detector.takeIf { autoTurn && canDetectTurns } }, ::tick, ::captureScan,
    )

    private var processing: Deferred<Unit>? = null
    private var visible = false

    private val shutter = MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    private val tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 45) }.getOrNull()

    private val voice = VoiceControl(app, ::onVoiceCommand) { e ->
        Log.w(TAG, "Voice control stopped", e)
        voiceStatus = VoiceStatus.FAILED
    }
    private var ttsReady = false
    private var unmute: Job? = null
    private val tts: TextToSpeech = TextToSpeech(app) { status -> ttsReady = status == TextToSpeech.SUCCESS }

    init {
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (id != COUNT) unmuteIn(150) }
            override fun onStop(id: String?, interrupted: Boolean) { if (id != COUNT) unmuteIn(150) }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { if (id != COUNT) unmuteIn(0) }
        })
        viewModelScope.launch { refreshPages() }
        viewModelScope.launch {
            try {
                voice.load()
                updateListening()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not load the speech model", e)
                voiceStatus = VoiceStatus.FAILED
            }
        }
    }

    // --- Scanning ---

    fun start(): Boolean {
        if (exporting || saved != null || deleteRequest != null) return false
        message = null
        return loop.start()
    }

    fun pause(): Boolean = loop.pause()

    /** Throws away the latest scan and takes it again. */
    fun rescan() {
        if (exporting || saved != null || loop.state.value == ScanState.Capturing) return
        loop.restartCountdown()
        viewModelScope.launch {
            awaitProcessing()
            withContext(fileWork) { store.removeLastScan() }
            refreshPages()
        }
    }

    fun finish() {
        if (exporting || saved != null) return
        exporting = true
        savingPage = 0
        viewModelScope.launch {
            var reply = "Nothing scanned yet"
            try {
                loop.pauseAndJoin()
                awaitProcessing()
                refreshPages()
                if (pages.isEmpty()) {
                    message = "Nothing scanned yet"
                    return@launch
                }
                val pdf = withContext(Dispatchers.IO) { exportPdf(getApplication(), pages, look) { savingPage = it } }
                saved = pdf
                reply = "Book saved. ${pdf.pages} pages."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // includes OutOfMemoryError while cleaning very large pages
                Log.e(TAG, "Export failed", e)
                message = "Could not save the PDF: ${e.message}. Your pages are safe, try again."
                reply = "Could not save the book"
            } finally {
                exporting = false
                updateListening()
                say(reply) // after listening restarts, so that the reply itself is muted
            }
        }
    }

    fun keepScanning() {
        saved = null
        updateListening()
    }

    fun newBook() {
        viewModelScope.launch {
            loop.reset()
            awaitProcessing()
            withContext(fileWork) { store.clear() }
            refreshPages()
            saved = null
            message = null
            updateListening()
        }
    }

    /** Asks before deleting the newest PDF. If it was only just saved, its scanned pages go too. */
    fun requestDeletePdf() {
        if (exporting || deleteRequest != null) return
        loop.pause()
        viewModelScope.launch {
            val justSaved = saved
            val target = justSaved?.let { it.uri to it.name }
                ?: withContext(Dispatchers.IO) { runCatching { lastPdf(getApplication()) }.getOrNull() }
            if (target == null) {
                message = "There is no saved PDF to delete"
                say("There is no saved PDF")
            } else {
                deleteRequest = DeleteRequest(target.first, target.second, withPages = justSaved != null)
                say("Delete the last PDF? Say confirm, or cancel.")
            }
        }
    }

    fun cancelDelete() { deleteRequest = null }

    fun confirmDelete() {
        val request = deleteRequest ?: return
        deleteRequest = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    getApplication<Application>().contentResolver.delete(request.uri, null, null)
                }
                if (request.withPages) newBook()
                message = null
                say("PDF deleted")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Delete failed", e)
                message = "Could not delete the PDF: ${e.message}"
                say("Could not delete the PDF")
            }
        }
    }

    private suspend fun captureScan(): Boolean = try {
        awaitProcessing() // On a slow phone, wait rather than pile photos up in memory.
        // Android can lose a photo without reporting it, which would otherwise hang the scan for good.
        val photo = withTimeoutOrNull(PHOTO_TIMEOUT_MS) { takePhoto() } ?: throw IOException("Photo timed out")
        shutter.play(MediaActionSound.SHUTTER_CLICK) // The exposure is over: safe to turn the page.
        val quads = outline.quads(split)
        processing = viewModelScope.async {
            try {
                withContext(fileWork) { store.addScan(photo.jpeg, photo.rotation, quads) }
                refreshPages()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // includes OutOfMemoryError from very large photos
                fail("Could not save that scan. Turn back and resume.", e)
            }
        }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fail("The camera missed that photo. Say resume to try again.", e)
        false
    }

    private fun fail(text: String, e: Throwable) {
        Log.e(TAG, text, e)
        loop.pause()
        message = text
        say(text)
    }

    /** Averages the area inside the book outline down to a small brightness grid. */
    private fun analyse(image: ImageProxy) = image.use {
        val plane = it.planes[0]
        val rotation = it.imageInfo.rotationDegrees
        val points = outline.points
        val left = points.minOf(Pt::x); val right = points.maxOf(Pt::x)
        val top = points.minOf(Pt::y); val bottom = points.maxOf(Pt::y)
        val grid = IntArray(PageTurnDetector.COLUMNS * PageTurnDetector.ROWS) { i ->
            val u = (i % PageTurnDetector.COLUMNS + .5f) / PageTurnDetector.COLUMNS
            val v = (i / PageTurnDetector.COLUMNS + .5f) / PageTurnDetector.ROWS
            val at = uprightToRaw(Pt(left + u * (right - left), top + v * (bottom - top)), rotation, it.width, it.height)
            var sum = 0; var n = 0
            for (y in at.y.toInt() - 4 until at.y.toInt() + 4) for (x in at.x.toInt() - 4 until at.x.toInt() + 4) {
                if (x in 0 until it.width && y in 0 until it.height) {
                    sum += plane.buffer.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 255; n++
                }
            }
            if (n == 0) 0 else sum / n
        }
        detector.onFrame(grid, SystemClock.elapsedRealtime())
    }

    private suspend fun takePhoto(): Photo = suspendCancellableCoroutine { cont ->
        imageCapture.takePicture(
            ContextCompat.getMainExecutor(getApplication()),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val photo = image.use {
                        val buffer = it.planes[0].buffer
                        Photo(ByteArray(buffer.remaining()).also(buffer::get), it.imageInfo.rotationDegrees)
                    }
                    if (cont.isActive) cont.resume(photo)
                }

                override fun onError(e: ImageCaptureException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            },
        )
    }

    private suspend fun awaitProcessing() { processing?.await() }

    private suspend fun refreshPages() { pages = withContext(fileWork) { store.pages() } }

    // --- Settings ---

    fun movePoint(index: Int, to: Pt) { outline = outline.move(index, to) }
    fun saveOutline() = prefs.edit { putString("outline", outline.encode()) }
    fun resetOutline() { outline = BookOutline.DEFAULT; saveOutline() }

    fun changeInterval(seconds: Int) {
        interval = seconds.coerceIn(1, 15)
        prefs.edit { putInt("interval", interval) }
    }

    fun changeAutoTurn(on: Boolean) {
        autoTurn = on
        prefs.edit { putBoolean("autoTurn", on) }
    }

    fun changeLook(to: PageLook) {
        look = to
        prefs.edit { putString("look", to.name) }
    }

    fun changeSplit(on: Boolean) {
        split = on
        prefs.edit { putBoolean("split", on) }
    }

    // --- Voice and sound ---

    fun onVisible() { visible = true; updateListening() }

    fun onHidden() {
        visible = false
        loop.pause()
        updateListening()
    }

    /** The microphone is only open while the scanning screen is showing. */
    fun updateListening() {
        if (voiceStatus == VoiceStatus.FAILED) return
        val allowed = ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        when {
            !allowed -> voiceStatus = VoiceStatus.NO_PERMISSION
            !voice.loaded -> voiceStatus = VoiceStatus.LOADING
            visible && !exporting -> {
                voiceStatus = VoiceStatus.LISTENING
                voice.start() // may switch the status to FAILED
            }
            else -> { voice.stop(); voiceStatus = VoiceStatus.OFF }
        }
    }

    private fun onVoiceCommand(command: VoiceCommand) {
        Log.i(TAG, "Voice command: $command")
        if (deleteRequest != null) {
            when (command) {
                VoiceCommand.CONFIRM -> confirmDelete()
                VoiceCommand.CANCEL -> { cancelDelete(); say("Kept") }
                else -> Unit
            }
            return
        }
        when (command) {
            VoiceCommand.PAUSE -> if (pause()) say("Paused")
            VoiceCommand.START -> if (start()) sayIfWaiting("Scanning")
            VoiceCommand.RESCAN -> if (saved == null && loop.state.value != ScanState.Capturing) { rescan(); sayIfWaiting("Scanning again") }
            VoiceCommand.FINISH -> if (saved == null) { finish(); say("Saving") }
            VoiceCommand.DELETE_PDF -> requestDeletePdf()
            VoiceCommand.CONFIRM, VoiceCommand.CANCEL -> Unit
        }
    }

    private fun say(text: String) {
        if (!ttsReady) return
        voice.setMuted(true)
        unmuteIn(5000) // in case the speech engine never reports back
        tts.language = Locale.US
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, text) != TextToSpeech.SUCCESS) unmuteIn(0)
    }

    private fun unmuteIn(millis: Long) {
        viewModelScope.launch {
            unmute?.cancel()
            unmute = launch { delay(millis); voice.setMuted(false) }
        }
    }

    /** With plain timing the countdown starts at once, and is answer enough. */
    private fun sayIfWaiting(text: String) { if (loop.state.value is ScanState.Waiting) say(text) }

    /**
     * Speaks "three, two, one", quietly and with the microphone open so that "pause" still works.
     * Longer countdowns are silent until then. Beeps if the phone has no speech engine.
     */
    private fun tick(secondsLeft: Int) {
        val word = listOf("one", "two", "three").getOrNull(secondsLeft - 1) ?: return
        if (ttsReady) {
            tts.language = Locale.US
            val quiet = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 0.5f) }
            if (tts.speak(word, TextToSpeech.QUEUE_FLUSH, quiet, COUNT) == TextToSpeech.SUCCESS) return
        }
        tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 60)
    }

    override fun onCleared() {
        voice.close()
        tts.shutdown()
        shutter.release()
        tones?.release()
        analysisThread.shutdown()
    }

    companion object {
        private const val TAG = "ScanBook"
        private const val COUNT = "count"
        private const val PHOTO_TIMEOUT_MS = 10_000L

        /** Preview and photo must share a shape, or the outline drawn on one would not fit the other. */
        val FOUR_BY_THREE: ResolutionSelector = ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO))
            .build()
    }
}
