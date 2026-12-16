package io.github.jeromekai.latent.video

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import android.util.Range
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jeromekai.latent.AppContainer
import io.github.jeromekai.latent.camera.FramingGrid
import io.github.jeromekai.latent.camera.displayAspect
import io.github.jeromekai.latent.camera.cameraProvider
import io.github.jeromekai.latent.core.gallery.Gallery
import io.github.jeromekai.latent.core.queue.GenerationJob
import io.github.jeromekai.latent.data.PhoneGallery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime

private fun finishRecording(
    container: AppContainer,
    context: Context,
    partial: File,
    file: File,
    job: GenerationJob?,
    event: VideoRecordEvent.Finalize,
): String {
    // CameraX may report an error even after writing a playable MP4.
    if (partial.length() == 0L || (event.hasError() && !hasVideoSample(partial))) {
        partial.delete()
        return "Recording failed (${event.error})"
    }
    if (!partial.renameTo(file)) return "Could not publish video. Recording kept in app storage."
    container.onGalleryChanged()

    // Rotation can deactivate the source during a normal stop. Other interruptions
    // should preserve the original without starting a new billable edit.
    if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
        return "Recording interrupted. Recovered clip saved in Videos."
    }
    if (job != null) {
        return try {
            container.jobs.save(job)
            container.refreshQueue()
            container.scheduler.schedule(job.id)
            "Original saved. AI video queued."
        } catch (e: Exception) {
            "Original saved. Could not queue AI video."
        }
    }
    if (container.settings.value.saveToPhoneGallery && PhoneGallery.saveToVideos(context, file) == null) {
        return "Saved in Videos. Could not copy to phone gallery."
    }
    return "Video saved"
}

@Composable
internal fun VideoScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val directory = remember { File(container.root, "videos") }
    val recorder = remember {
        Recorder.Builder().setQualitySelector(QualitySelector.from(Quality.SD)).build()
    }
    var fps by rememberSaveable { mutableIntStateOf(30) }
    var ai by rememberSaveable { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var progress by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    var previewAspect by remember(fps) { mutableStateOf<Float?>(null) }
    var ready by remember(fps) { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var showClips by remember { mutableStateOf(false) }
    val version by container.galleryVersion.collectAsStateWithLifecycle()
    val session by container.session.state.collectAsStateWithLifecycle()
    val capture = remember(fps) {
        VideoCapture.Builder(recorder).setTargetFrameRate(Range(fps, fps)).build()
    }
    LaunchedEffect(capture, owner) {
        try {
            val provider = cameraProvider(context)
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            provider.unbindAll()
            val camera = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
            previewAspect = preview.displayAspect()
            val ranges = camera.cameraInfo.supportedFrameRateRanges
            ready = ranges.isEmpty() || ranges.any { it.contains(fps) }
            message = if (ready) "" else "$fps FPS unavailable on this camera"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "Camera unavailable: ${e.localizedMessage}"
        }
    }
    DisposableEffect(Unit) { onDispose { recording?.stop() } }
    BackHandler { if (recording != null) recording?.stop() else onBack() }

    fun record() {
        if (recording != null) {
            recording?.stop()
            return
        }
        if (ai) {
            container.session.refusal()?.let { message = it; return }
            if (session.magicActive && (session.magicPending || session.magic == null)) {
                message = "Wait for the Magic prompt"
                return
            }
        }
        try {
            directory.mkdirs()
            val id = Gallery.mediaId(LocalDateTime.now())
            val file = File(directory, "$id.mp4")
            val partial = File(directory, "$id.part")
            val job = if (ai) videoJob(container, file) else null
            capture.targetRotation = previewView.display.rotation
            val options = FileOutputOptions.Builder(partial).build()
            var lastSecond = -1L
            message = ""
            progress = ""
            recording = recorder.prepareRecording(context, options)
                .start(ContextCompat.getMainExecutor(context)) { event ->
                    if (event is VideoRecordEvent.Status) {
                        val stats = event.recordingStats
                        val seconds = stats.recordedDurationNanos / 1_000_000_000L
                        if (seconds != lastSecond) {
                            lastSecond = seconds
                            val size = Formatter.formatShortFileSize(context, stats.numBytesRecorded)
                            progress = "REC  %02d:%02d  ·  %s".format(seconds / 60, seconds % 60, size)
                        }
                    }
                    if (event is VideoRecordEvent.Finalize) {
                        // Finalization may outlive this screen after rotation or navigation.
                        saving = true
                        recording = null
                        CoroutineScope(Dispatchers.Main.immediate).launch {
                            try {
                                message = withContext(Dispatchers.IO) {
                                    finishRecording(container, context.applicationContext, partial, file, job, event)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                message = if (file.isFile) "Video saved in Videos." else "Could not save video."
                            } finally {
                                saving = false
                            }
                        }
                    }
                }
        } catch (e: Exception) {
            message = "Could not record: ${e.localizedMessage}"
        }
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        if (settings.framingGrid) previewAspect?.let { FramingGrid(it) }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Button(onClick = onBack, enabled = recording == null) { Text("Photo") }
            Button(onClick = { showClips = true }, enabled = recording == null && !saving) { Text("Videos") }
        }
        Surface(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(), color = Color.Black.copy(alpha = 0.8f)) {
            Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (ai) {
                    val title = session.magic?.title.takeIf { session.magicActive } ?: container.selectedPrompt().title
                    Text("$title · ${container.selectedModel().label}\nOne billable image edit per frame", color = Color.White)
                }
                if (recording != null) Text(progress, color = Color.White)
                else if (message.isNotEmpty()) Text(message, color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { ai = !ai; message = "" }, enabled = recording == null) {
                        Text(if (ai) "AI video" else "Direct video")
                    }
                    Button(onClick = {
                        val rates = listOf(24, 25, 30, 50, 60)
                        fps = rates[(rates.indexOf(fps) + 1) % rates.size]
                    }, enabled = recording == null) { Text("$fps FPS") }
                    Button(onClick = { record() }, enabled = ready && !saving) {
                        Text(if (saving) "Saving…" else if (recording == null) "Record" else "Stop")
                    }
                }
            }
        }
    }
    if (showClips) {
        val clips by produceState(emptyList<File>(), version) {
            value = kotlinx.coroutines.withContext(Dispatchers.IO) {
                directory.listFiles { f -> f.isFile && f.extension == "mp4" }.orEmpty().sortedByDescending { it.name }
            }
        }
        AlertDialog(onDismissRequest = { showClips = false }, title = { Text("Videos") }, text = {
            if (clips.isEmpty()) Text("No videos yet.")
            else LazyColumn { items(clips) { file ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(file.name, style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Formatter.formatShortFileSize(context, file.length()), Modifier.weight(1f))
                        TextButton(onClick = {
                            try {
                                context.startActivity(PhoneGallery.playVideoIntent(context, file))
                            } catch (_: ActivityNotFoundException) {
                                Toast.makeText(context, "No video player available", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("Play") }
                        TextButton(onClick = {
                            PhoneGallery.shareIntent(context, listOf(file))?.let(context::startActivity)
                        }) { Text("Share") }
                    }
                }
            } }
        }, confirmButton = { TextButton(onClick = { showClips = false }) { Text("Done") } })
    }
}
