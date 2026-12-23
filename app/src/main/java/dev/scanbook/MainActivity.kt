package dev.scanbook

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()
    private var cameraAllowed by mutableStateOf(false)

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { checkPermissions() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (savedInstanceState == null) {
            askPermissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
        }
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFF7FD8BE), onPrimary = Color(0xFF00382B))) {
                Surface(Modifier.fillMaxSize()) {
                    if (cameraAllowed) ScanScreen(vm) else NoCamera()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        checkPermissions() // also covers coming back from system settings
        vm.onVisible()
    }

    override fun onStop() {
        vm.onHidden()
        super.onStop()
    }

    private fun checkPermissions() {
        cameraAllowed = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        vm.updateListening()
    }

    @Composable
    private fun NoCamera() {
        Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("Scan Book needs the camera to photograph your pages.")
            Spacer(Modifier.height(16.dp))
            Button({
                startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                )
            }) { Text("Open settings") }
        }
    }
}

@Composable
private fun ScanScreen(vm: ScanViewModel) {
    val state by vm.loop.state.collectAsStateWithLifecycle()
    var camera by remember { mutableStateOf<Camera?>(null) }

    Row(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Box(Modifier.weight(1f).fillMaxHeight(), Alignment.Center) {
            Box(Modifier.aspectRatio(4f / 3f)) {
                CameraPreview(vm) { camera = it }
                OutlineEditor(vm, enabled = !vm.exporting)
                (state as? ScanState.Countdown)?.let {
                    Text(
                        "${it.seconds}", Modifier.align(Alignment.Center),
                        color = Color.White.copy(alpha = .75f), fontSize = 120.sp, fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Controls(vm, state, camera, Modifier.width(248.dp).fillMaxHeight())
    }
    val deleting = vm.deleteRequest
    if (deleting != null) {
        ConfirmDelete(
            "${deleting.name} will be deleted" + (if (deleting.withPages) ", with its scanned pages" else "") +
                ". This can't be undone.",
            onCancel = vm::cancelDelete, onDelete = vm::confirmDelete, title = "Delete this PDF?",
        )
    } else {
        vm.saved?.let { SavedDialog(vm, it) }
    }
}

@Composable
private fun CameraPreview(vm: ScanViewModel, onCamera: (Camera?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE // lets the outline draw on top
            scaleType = PreviewView.ScaleType.FIT_CENTER
        }
    }
    LaunchedEffect(owner) {
        try {
            val provider = ProcessCameraProvider.awaitInstance(context)
            val preview = Preview.Builder().setResolutionSelector(ScanViewModel.FOUR_BY_THREE).build()
            preview.surfaceProvider = view.surfaceProvider
            view.display?.let { vm.imageCapture.targetRotation = it.rotation; vm.imageAnalysis.targetRotation = it.rotation; preview.targetRotation = it.rotation }
            provider.unbindAll()
            val back = CameraSelector.DEFAULT_BACK_CAMERA
            onCamera(
                try {
                    provider.bindToLifecycle(owner, back, preview, vm.imageCapture, vm.imageAnalysis)
                        .also { vm.canDetectTurns = true }
                } catch (_: IllegalArgumentException) { // too much at once for this camera
                    vm.canDetectTurns = false
                    provider.bindToLifecycle(owner, back, preview, vm.imageCapture)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onCamera(null)
            vm.message = "Could not open the camera: ${e.message}"
        }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

/** The six draggable points that mark the book's edges and spine. */
@Composable
private fun OutlineEditor(vm: ScanViewModel, enabled: Boolean) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(
        Modifier.fillMaxSize().pointerInput(enabled) {
            if (!enabled) return@pointerInput
            var held = -1
            detectDragGestures(
                onDragStart = { at ->
                    val (index, distance) = vm.outline.points.withIndex()
                        .filter { vm.split || it.index % 3 != 1 }
                        .map { (i, p) -> i to (Offset(p.x * size.width, p.y * size.height) - at).getDistance() }
                        .minBy { it.second }
                    held = if (distance < 56.dp.toPx()) index else -1
                },
                onDragEnd = { vm.saveOutline() },
                onDragCancel = { vm.saveOutline() },
            ) { change, drag ->
                if (held >= 0) {
                    change.consume()
                    val p = vm.outline.points[held]
                    vm.movePoint(held, Pt(p.x + drag.x / size.width, p.y + drag.y / size.height))
                }
            }
        },
    ) {
        fun at(p: Pt) = Offset(p.x * size.width, p.y * size.height)
        vm.outline.quads(vm.split).forEach { quad ->
            quad.indices.forEach { i -> drawLine(color, at(quad[i]), at(quad[(i + 1) % 4]), 2.dp.toPx()) }
        }
        vm.outline.points.forEachIndexed { i, p ->
            if (vm.split || i % 3 != 1) {
                drawCircle(Color.Black.copy(alpha = .4f), 13.dp.toPx(), at(p))
                drawCircle(color, 8.dp.toPx(), at(p))
            }
        }
    }
}

@Composable
private fun Controls(vm: ScanViewModel, state: ScanState, camera: Camera?, modifier: Modifier) {
    val running = state != ScanState.Idle && state != ScanState.Paused
    var torch by remember(camera) { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    Column(
        modifier.background(MaterialTheme.colorScheme.surface).verticalScroll(rememberScrollState()).padding(12.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text(
            when {
                vm.exporting -> if (vm.savingPage > 0) "Saving page ${vm.savingPage}…" else "Saving PDF…"
                state is ScanState.Waiting -> if (state.forTurn) "Turn the page" else "Waiting for stillness"
                state is ScanState.Countdown -> if (vm.autoTurn && vm.canDetectTurns) "Hold still" else "Turn the page"
                state == ScanState.Capturing -> "Hold still"
                state == ScanState.Paused -> "Paused"
                else -> "Ready"
            },
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(if (vm.pages.size == 1) "1 page" else "${vm.pages.size} pages", style = MaterialTheme.typography.bodyMedium)
        vm.message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

        Button(
            { if (running) vm.pause() else vm.start() },
            Modifier.fillMaxWidth().height(56.dp), enabled = !vm.exporting,
        ) {
            Text(
                when {
                    running -> "Pause"
                    vm.pages.isNotEmpty() || state == ScanState.Paused -> "Resume"
                    else -> "Start"
                },
                fontSize = 18.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val canEdit = vm.pages.isNotEmpty() && !vm.exporting
            val tight = PaddingValues(horizontal = 4.dp)
            OutlinedButton(
                vm::rescan, Modifier.weight(1f), contentPadding = tight,
                enabled = canEdit && state != ScanState.Capturing,
            ) { Text("Scan again") }
            FilledTonalButton(vm::finish, Modifier.weight(1f), enabled = canEdit, contentPadding = tight) { Text("Finish") }
        }

        if (state is ScanState.Waiting) TextButton({ vm.start() }, Modifier.fillMaxWidth()) { Text("Scan now") }

        LastScan(vm)
        if (vm.pages.isNotEmpty() && !vm.exporting) {
            TextButton({ vm.pause(); confirmDelete = true }, Modifier.fillMaxWidth()) {
                Text("Delete book", color = MaterialTheme.colorScheme.error)
            }
        }
        VoiceHint(vm.voiceStatus)

        HorizontalDivider()
        if (vm.canDetectTurns) Toggle("Detect page turns", vm.autoTurn, vm::changeAutoTurn)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Countdown", Modifier.weight(1f))
            TextButton({ vm.changeInterval(vm.interval - 1) }) { Text("−", fontSize = 20.sp) }
            Text("${vm.interval} s")
            TextButton({ vm.changeInterval(vm.interval + 1) }) { Text("+", fontSize = 20.sp) }
        }
        Text("Page look")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(PageLook.ORIGINAL to "Photo", PageLook.CLEAN to "Clean", PageLook.BLACK_WHITE to "B&W").forEach { (look, name) ->
                FilterChip(vm.look == look, { vm.changeLook(look) }, { Text(name) }, enabled = !vm.exporting)
            }
        }
        Toggle("Split into 2 pages", vm.split, vm::changeSplit)
        if (camera?.cameraInfo?.hasFlashUnit() == true) {
            Toggle("Light", torch) { torch = it; camera.cameraControl.enableTorch(it) }
        }
        TextButton(vm::resetOutline) { Text("Reset outline") }
    }

    if (confirmDelete) {
        ConfirmDelete(
            "All ${vm.pages.size} scanned pages will be deleted. PDFs you have already saved are kept.",
            onCancel = { confirmDelete = false },
        ) { confirmDelete = false; vm.newBook() }
    }
}

@Composable
private fun ConfirmDelete(text: String, onCancel: () -> Unit, title: String = "Delete this book?", onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onDelete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(on, onChange)
    }
}

@Composable
private fun VoiceHint(status: VoiceStatus) {
    Text(
        when (status) {
            VoiceStatus.LISTENING -> "Listening. Say “start”, “pause”, “resume”, “scan again”, “finish” or “delete PDF”."
            VoiceStatus.LOADING -> "Getting voice control ready…"
            VoiceStatus.NO_PERMISSION -> "Allow the microphone in system settings to use voice commands."
            VoiceStatus.FAILED -> "Voice control is unavailable. The buttons still work."
            VoiceStatus.OFF -> ""
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Thumbnails of the latest scan, to spot a blurred page or a hand in the way. */
@Composable
private fun LastScan(vm: ScanViewModel) {
    val last = vm.pages.lastOrNull()?.name?.substringBefore('_') ?: return
    val files = vm.pages.filter { it.name.startsWith("${last}_") }
    // Keyed on the time too: a rescan reuses the file name.
    val images by produceState(emptyList<ImageBitmap>(), files, files.map(File::lastModified), vm.look) {
        value = withContext(Dispatchers.IO) {
            files.mapNotNull { loadPage(it, vm.look, sampleSize = 4)?.first?.asImageBitmap() }
        }
    }
    Row(Modifier.fillMaxWidth().height(96.dp), Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
        images.forEach { Image(it, "Latest scanned page", Modifier.weight(1f, fill = false).fillMaxHeight()) }
    }
}

@Composable
private fun SavedDialog(vm: ScanViewModel, pdf: SavedPdf) {
    val context = LocalContext.current
    fun launch(intent: Intent) = try {
        context.startActivity(intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (_: ActivityNotFoundException) {
        vm.message = "No app on this phone can open PDFs"
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Book saved") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text("${pdf.name}\n${pdf.pages} pages, in Download/ScanBook")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({
                        launch(Intent(Intent.ACTION_VIEW).setDataAndType(pdf.uri, "application/pdf"))
                    }) { Text("Open") }
                    FilledTonalButton({
                        val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, pdf.uri)
                        send.clipData = android.content.ClipData.newRawUri(null, pdf.uri)
                        launch(Intent.createChooser(send, null))
                    }) { Text("Share") }
                    TextButton(vm::requestDeletePdf) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                }
                vm.message?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Start) }
            }
        },
        confirmButton = { TextButton(vm::newBook) { Text("New book") } },
        dismissButton = { TextButton(vm::keepScanning) { Text("Add more pages") } },
    )
}
